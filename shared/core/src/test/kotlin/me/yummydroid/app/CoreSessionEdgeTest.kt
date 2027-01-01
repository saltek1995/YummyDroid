package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineAccountActionQueue
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.ui.AppScreenKey
import me.yummydroid.app.ui.CatalogEntry
import me.yummydroid.app.ui.CatalogOrigin
import me.yummydroid.app.ui.CatalogTarget
import me.yummydroid.app.ui.currentPage
import me.yummydroid.app.ui.openClientPage

class CoreSessionEdgeTest {
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun silentNetworkRecoveryWaitsForTheNextForegroundProbe() = runTest {
        var available = false
        var offline = false
        val events = mutableListOf<String>()
        val monitor = ClientConnectionMonitor(
            appForeground = MutableStateFlow(true),
            networkChanges = emptyFlow(),
            isNetworkAvailable = { available },
            isOffline = { offline },
            checkReachableSiteBaseUrl = { "https://recovered.invalid" },
            onOffline = {
                offline = true
                events += "offline"
            },
            onReconnect = {
                offline = false
                events += it
            },
            onChecking = { checking, connected ->
                assertTrue(connected)
                events += if (checking) "checking" else "idle"
            },
        )
        val job = monitor.start(this)
        try {
            advanceTimeBy(1_500)
            assertFalse(offline)
            runCurrent()
            assertTrue(offline)
            available = true
            advanceTimeBy(30_000L - 1_500L)
            assertEquals(listOf("offline"), events)
            runCurrent()
            assertFalse(offline)
            assertEquals(listOf("offline", "checking", "https://recovered.invalid", "idle"), events)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun signingOutCancelsThePendingAccountReadBeforeAnyReplay() = runTest {
        var current: AccountEditSession? = AccountEditSession(7, 1, online = true)
        val started = CompletableDeferred<Long>()
        var cancelled = false
        val queue = object : OfflineAccountActionQueue {
            override suspend fun pending(profileId: Long): List<OfflineAccountAction> {
                started.complete(profileId)
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }

            override suspend fun enqueue(profileId: Long, action: OfflineAccountAction): Int =
                error("Unexpected edit")

            override suspend fun flush(
                profileId: Long,
                onApplied: suspend (OfflineAccountAction, UserAnimeMark?) -> Unit,
            ): Int = error("Signed-out account replayed")
        }
        val runtime = ClientAccountEditRuntime(
            scope = this,
            sessions = flow {
                emit(current)
                assertEquals(7L, started.await())
                current = null
                emit(null)
            },
            currentSession = { current },
            edits = { AccountEditState() },
            update = { error("Previous account changed guest state") },
            storage = queue,
            connected = { true },
            applied = { _, _, _ -> error("Previous account edit applied") },
            saveFailed = { error("Logout reported as a save failure") },
            uiDispatcher = StandardTestDispatcher(testScheduler),
        )
        runtime.observe()
        assertTrue(cancelled)
    }

    @Test
    fun aCompletedPositionRestoredFromDiskAllowsExplicitReplayOnly() {
        val saved = """{"positionMs":60000,"durationMs":60000}"""
        val serializer = PlaybackPosition.serializer()
        val restored = Json.decodeFromString(serializer, saved)
        assertFalse(restored.unfinished)
        assertEquals(55_000L, restored.safeResumePositionMs)
        assertEquals(Json.parseToJsonElement(saved), Json.encodeToJsonElement(serializer, restored))
    }

    @Test
    fun reopeningASuspendedCollectionRestoresItsOriginalReturnPath() {
        val feed = CatalogEntry(null, CatalogTarget.Feed)
        val original = CatalogEntry(7, CatalogTarget.TitleCollections, id = 7, origin = CatalogOrigin.Profile)
        val stack = listOf(feed, original.copy(showingOwner = true), CatalogEntry(7, CatalogTarget.Collection, 9))
        val reopened = stack.openClientPage(original.copy(origin = CatalogOrigin.Menu), route = { it }) {
            it.copy(showingOwner = false)
        }
        assertEquals(listOf(feed, original), reopened)
        assertEquals(original, reopened.currentPage(AppScreenKey.Details(7)))
        assertEquals(feed, reopened.dropLast(1).currentPage(AppScreenKey.Home))
    }
}
