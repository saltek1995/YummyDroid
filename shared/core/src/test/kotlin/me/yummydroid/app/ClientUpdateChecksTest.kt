package me.yummydroid.app

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.UpdatePackageUnavailableException

class ClientUpdateChecksTest {
    private val release = AppUpdateInfo(
        version = "v2.0", title = "YummyDroid 2.0", body = "", pageUrl = "", publishedAt = "",
        apkUrl = "https://example.invalid/YummyDroid-2.0.apk",
    )

    @Test
    fun startupIsSilentExceptForANewerStablePackage() = runBlocking {
        val silent = listOf<suspend () -> AppUpdateInfo>(
            { release.copy(version = "1.0.0") },
            { release.copy(version = "0.9") },
            { release.copy(prerelease = true) },
            { release.copy(version = "v2.0-rc1") },
            { release.copy(apkUrl = "") },
            { throw UpdatePackageUnavailableException() },
        )
        for (latest in silent) {
            val events = mutableListOf<UpdateCheck>()
            val checks = ClientUpdateChecks(this, "1.0", latest, waitForRetry = { error("Unexpected retry") }) {
                events += it
            }
            checks.checkOnStartup(true)?.join()
            assertTrue(events.isEmpty())
            assertNull(checks.onReconnect())
            checks.offline()
            assertNull(checks.onReconnect())
        }
        val events = mutableListOf<UpdateCheck>()
        val checks = ClientUpdateChecks(this, "1.0", { release }) { events += it }
        checks.checkOnStartup(true)?.join()
        assertEquals(release, events.single().prompt)
        checks.dismissPrompt()
        assertEquals<UpdateCheck>(UpdateCheck.Idle, events.last())
        assertNull(checks.checkOnStartup(true))
        checks.offline()
        assertNull(checks.onReconnect())
    }

    @Test
    fun startupRetriesOnlyTwiceAndJoinsTheFinalResult() = runBlocking {
        for (recovers in listOf(true, false)) {
            val pauses = mutableListOf<Long>()
            val events = mutableListOf<UpdateCheck>()
            var requests = 0
            val checks = ClientUpdateChecks(this, "1.0", {
                if (++requests < 3 || !recovers) throw IOException()
                release
            }, waitForRetry = { pauses += it }) { events += it }
            checkNotNull(checks.checkOnStartup(true)).join()
            assertEquals(listOf(5_000L, 30_000L), pauses)
            assertEquals(3, requests)
            if (recovers) assertEquals(release, events.single().prompt) else assertTrue(events.isEmpty())
            assertNull(checks.onReconnect())
            if (!recovers) {
                checks.offline()
                assertNull(checks.onReconnect())
            }
        }
    }

    @Test
    fun startupWaitsForNetworkAndRestoresOnlyAnUndismissedOffer() = runBlocking {
        var online = false
        var requests = 0
        val events = mutableListOf<UpdateCheck>()
        val checks = ClientUpdateChecks(this, "1.0", { requests++; release }, { online }) { events += it }
        assertNull(checks.onReconnect())
        assertNull(checks.checkOnStartup(true))
        assertNull(checks.onReconnect())
        assertTrue(events.isEmpty())
        assertEquals(0, requests)
        repeat(2) {
            online = true
            val resumed = checkNotNull(checks.onReconnect())
            assertNull(checks.onReconnect())
            assertNull(checks.checkOnStartup(true))
            resumed.join()
            assertEquals(release, events.last().prompt)
            assertNull(checks.onReconnect())
            if (it == 1) checks.dismissPrompt()
            online = false
            checks.offline()
            assertEquals<UpdateCheck>(UpdateCheck.Idle, events.last())
        }
        online = true
        assertNull(checks.onReconnect())
        assertEquals(2, requests)
    }

    @Test
    fun disconnectDiscardsLateStartupReplyAndResumesOnce() = runBlocking {
        val finish = CompletableDeferred<Unit>()
        val events = mutableListOf<UpdateCheck>()
        var requests = 0
        val checks = ClientUpdateChecks(this, "1.0", {
            if (++requests == 1) {
                withContext(NonCancellable) { finish.await() }
                release
            } else release.copy(version = "1.0")
        }) { events += it }
        val startup = checkNotNull(checks.checkOnStartup(true))
        yield()
        checks.offline()
        val resumed = checkNotNull(checks.onReconnect())
        assertNull(checks.onReconnect())
        finish.complete(Unit)
        startup.join()
        resumed.join()
        assertTrue(startup.isCancelled)
        assertEquals(2, requests)
        assertEquals<UpdateCheck>(UpdateCheck.Idle, events.single())
        assertNull(checks.onReconnect())
    }

    @Test
    fun disablingOrTakingOverDuringBackoffStopsStartupPermanently() = runBlocking {
        for (manual in listOf(false, true)) {
            var requests = 0
            val events = mutableListOf<UpdateCheck>()
            val checks = ClientUpdateChecks(this, "1.0", {
                if (++requests == 1) throw IOException()
                release
            }, waitForRetry = { awaitCancellation() }) { events += it }
            val startup = checkNotNull(checks.checkOnStartup(true))
            yield()
            assertEquals(1, requests)
            assertNull(checks.onReconnect())
            if (manual) checks.checkManually() else checks.dismissPrompt()
            startup.join()
            assertTrue(startup.isCancelled)
            if (manual) {
                yield()
                assertEquals(listOf(UpdateCheck.Checking, UpdateCheck.Available(release, false)), events)
                checks.closeManual()
            } else {
                assertEquals<UpdateCheck>(UpdateCheck.Idle, events.single())
            }
            checks.offline()
            assertNull(checks.onReconnect())
            assertNull(checks.checkOnStartup(true))
            assertEquals(if (manual) 2 else 1, requests)
        }
    }

    @Test
    fun disconnectDuringBackoffKeepsTheRemainingRetryBudget() = runBlocking {
        val pauses = mutableListOf<Long>()
        val events = mutableListOf<UpdateCheck>()
        var requests = 0
        val checks = ClientUpdateChecks(this, "1.0", {
            requests++
            throw IOException()
        }, waitForRetry = {
            pauses += it
            if (pauses.size == 1) awaitCancellation()
        }) { events += it }
        val startup = checkNotNull(checks.checkOnStartup(true))
        yield()
        checks.offline()
        startup.join()
        assertTrue(startup.isCancelled)
        checkNotNull(checks.onReconnect()).join()
        assertEquals(listOf(5_000L, 30_000L), pauses)
        assertEquals(3, requests)
        assertEquals<UpdateCheck>(UpdateCheck.Idle, events.single())
        assertNull(checks.onReconnect())
    }

    @Test
    fun disabledOfflineAndUnpackagedChecksRespectNetworkAccess() = runBlocking {
        var online = false
        var requests = 0
        val latest = suspend { requests++; release }
        var state: UpdateCheck = UpdateCheck.Idle
        val disabled = ClientUpdateChecks(this, "1.0", latest) { state = it }
        val offline = ClientUpdateChecks(this, "1.0", latest, { online }) { state = it }
        val unpackaged = ClientUpdateChecks(this, null, latest) { state = it }
        assertNull(disabled.checkOnStartup(false))
        assertNull(offline.checkOnStartup(true))
        assertNull(unpackaged.checkOnStartup(true))
        assertNull(disabled.onReconnect())
        assertNull(unpackaged.onReconnect())
        assertEquals<UpdateCheck>(UpdateCheck.Idle, state)
        unpackaged.checkManually()
        assertEquals<UpdateCheck>(UpdateCheck.Failure.Unpackaged, state)
        offline.checkManually()
        assertEquals<UpdateCheck>(UpdateCheck.Failure.Offline, state)
        online = true
        assertNull(offline.onReconnect())
        offline.checkManually()
        online = false
        yield()
        assertEquals<UpdateCheck>(UpdateCheck.Failure.Offline, state)
        assertEquals(0, requests)
        disabled.checkManually()
        yield()
        assertEquals(1, requests)
        assertEquals<UpdateCheck>(UpdateCheck.Available(release, automatic = false), state)
        assertNull(state.prompt)
    }

    @Test
    fun manualResultDistinguishesCurrentUnavailableAndRetryableFailure() = runBlocking {
        val events = mutableListOf<UpdateCheck>()
        var attempt = 0
        val checks = ClientUpdateChecks(this, "2.0", {
            when (++attempt) {
                1 -> throw IOException()
                2 -> throw UpdatePackageUnavailableException()
                else -> release
            }
        }) { events += it }
        repeat(3) {
            checks.checkManually()
            yield()
        }
        assertEquals(
            listOf(
                UpdateCheck.Checking, UpdateCheck.Failure.RequestFailed,
                UpdateCheck.Checking, UpdateCheck.Failure.PackageUnavailable,
                UpdateCheck.Checking, UpdateCheck.Current,
            ),
            events,
        )
        assertNull(checks.checkOnStartup(true))
    }

    @Test
    fun manualCheckTakesOverWithoutWaitingForAnUncooperativeStartupRequest() = runBlocking {
        val finish = CompletableDeferred<Unit>()
        val events = mutableListOf<UpdateCheck>()
        var attempts = 0
        val checks = ClientUpdateChecks(this, "1.0", {
            if (++attempts == 1) withContext(NonCancellable) { finish.await() }
            release
        }) { events += it }
        val startup = checkNotNull(checks.checkOnStartup(true))
        yield()
        checks.checkManually()
        checks.dismissPrompt()
        yield()
        val beforeStartupFinished = events.toList()
        finish.complete(Unit)
        startup.join()
        assertTrue(startup.isCancelled)
        assertEquals(listOf(UpdateCheck.Checking, UpdateCheck.Available(release, false)), beforeStartupFinished)
        assertEquals(beforeStartupFinished, events)
    }

    @Test
    fun closeRetryAndOfflineDiscardLateReplies() = runBlocking {
        for (action in listOf("close", "retry", "offline")) {
            val finish = CompletableDeferred<Unit>()
            val events = mutableListOf<UpdateCheck>()
            var requests = 0
            val checks = ClientUpdateChecks(this, "1.0", {
                if (++requests == 1) {
                    withContext(NonCancellable) { finish.await() }
                    release
                } else release.copy(version = "1.0")
            }) { events += it }
            checks.checkManually()
            yield()
            val expected = when (action) {
                "close" -> UpdateCheck.Idle.also { checks.closeManual() }
                "retry" -> UpdateCheck.Current.also { checks.checkManually() }
                else -> UpdateCheck.Failure.Offline.also { checks.offline() }
            }
            finish.complete(Unit)
            yield()
            assertEquals<UpdateCheck>(expected, events.last())
            assertTrue(events.none { it is UpdateCheck.Available })
        }
    }
}
