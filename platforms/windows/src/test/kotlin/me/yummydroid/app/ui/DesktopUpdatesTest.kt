package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.UpdatePackageUnavailableException

class DesktopUpdatesTest {
    private val release = AppUpdateInfo(
        version = "v2.0", title = "YummyDroid 2.0", body = "", pageUrl = "", publishedAt = "",
        apkUrl = "https://github.com/saltek1995/YummyDroid/releases/download/v2.0/YummyDroid-Windows-x64.zip",
        apkSize = 512, apkSha256 = "a".repeat(64),
    )

    @Test
    fun devAndOptedOutClientsNeverContactTheReleaseService() = runBlocking {
        var requests = 0
        val dev = DesktopUpdates(this, version = null) { requests++; release }
        val disabled = DesktopUpdates(this, "1.0") { requests++; release }
        dev.checkOnStartup(true)
        disabled.checkOnStartup(false)
        dev.checkManually()
        assertEquals<UpdateCheck>(UpdateCheck.Failure.Unpackaged, dev.state)
        assertEquals(0, requests)
        assertNull(dev.prompt)
        assertNull(disabled.prompt)
    }

    @Test
    fun automaticCheckOnlyOffersUpgradesAndNeverInterruptsPlayback() = runBlocking {
        for (current in listOf("2.0", "2.0.0", "3.0")) {
            val updates = DesktopUpdates(this, current) { release }
            updates.checkOnStartup(true)?.join()
            assertNull(updates.prompt)
        }
        val updates = DesktopUpdates(this, "1.9") { release }
        updates.checkOnStartup(true)?.join()
        assertEquals(release, updates.prompt)
        fun dialogs(playing: Boolean) = ClientDialogs(null, null, playing, update = updates.prompt != null)
        assertNull(dialogs(playing = true).top)
        assertEquals(AppModalBackTarget.Update, dialogs(playing = false).top)
        updates.dismissPrompt()
        assertNull(dialogs(playing = false).top)
    }

    @Test
    fun failedChecksAndApkOnlyReleasesStaySilentAtStartup() = runBlocking {
        for (failure in listOf(IOException(), UpdatePackageUnavailableException())) {
            val updates = DesktopUpdates(this, "1.0", waitForRetry = {}) { throw failure }
            updates.checkOnStartup(true)?.join()
            assertNull(updates.prompt)
            updates.checkManually()
            yield()
            assertEquals<UpdateCheck>(
                if (failure is UpdatePackageUnavailableException) UpdateCheck.Failure.PackageUnavailable
                else UpdateCheck.Failure.RequestFailed,
                updates.state,
            )
        }
    }

    @Test
    fun manualRequestCancelsAnInFlightAutomaticCheck() = runBlocking {
        var requests = 0
        val updates = DesktopUpdates(this, "1.0") {
            if (++requests == 1) awaitCancellation()
            release
        }
        val startup = checkNotNull(updates.checkOnStartup(true))
        yield()
        updates.checkManually()
        startup.join()
        assertTrue(startup.isCancelled)
        assertNull(updates.prompt)
        assertEquals<UpdateCheck>(UpdateCheck.Available(release, automatic = false), updates.state)
        updates.closeManual()
        assertEquals<UpdateCheck>(UpdateCheck.Idle, updates.state)
    }
}
