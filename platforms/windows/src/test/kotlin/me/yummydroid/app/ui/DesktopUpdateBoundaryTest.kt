package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.Density
import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.util.Collections
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopUpdateBoundaryTest {
    private val release = AppUpdateInfo(
        version = "v2.0", title = "YummyDroid 2.0", body = "", pageUrl = "", publishedAt = "",
        apkUrl = "https://fixture.invalid/YummyDroid-Windows-x64.zip",
    )

    @Test
    fun defaultVersionRequiresBothLauncherProperties() = runBlocking {
        var requests = 0
        fun client(version: String, path: String) = withProperty("jpackage.app-version", version) {
            withProperty("jpackage.app-path", path) {
                DesktopUpdates(this, online = { true }) { requests++; release }
            }
        }
        for (updates in listOf(client(" ", "YummyDroid.exe"), client("1.0", " "))) {
            assertNull(updates.checkOnStartup(true))
            updates.checkManually()
            assertEquals<UpdateCheck>(UpdateCheck.Failure.Unpackaged, updates.state)
        }
        assertEquals(0, requests)
        val packaged = client("1.0", "YummyDroid.exe")
        checkNotNull(packaged.checkOnStartup(true)).join()
        assertEquals(release, packaged.prompt)
        assertEquals(1, requests)
    }

    @Test
    fun interfaceFallbackRejectsMissingAdaptersAndLoopback() {
        assertFalse(WindowsConnectivity.interfaceAvailable { null })
        assertFalse(WindowsConnectivity.interfaceAvailable { Collections.emptyEnumeration() })
        assertFalse(WindowsConnectivity.interfaceAvailable { throw SocketException("adapter removed") })
        val loopback = NetworkInterface.getByInetAddress(InetAddress.getLoopbackAddress())
        assertFalse(WindowsConnectivity.interfaceAvailable { Collections.enumeration(listOfNotNull(loopback)) })
    }

    @Test
    fun reconnectResumesInterruptedBackoffOnceAndKeepsTheRetryBudget() = runBlocking {
        var hint: Int? = null
        var requests = 0
        val pauses = mutableListOf<Long>()
        val updates = DesktopUpdates(
            this, version = "1.0",
            online = { WindowsConnectivity.hasInternet(hint) { WindowsConnectivity.interfaceAvailable { null } } },
            waitForRetry = { pause ->
                pauses += pause
                if (pauses.size == 1) awaitCancellation()
            },
        ) {
            if (++requests < 3) throw IOException("temporary failure")
            release
        }
        assertNull(updates.checkOnStartup(true))
        assertEquals(0, requests)
        hint = 3
        val first = checkNotNull(updates.onReconnect())
        yield()
        assertEquals(listOf(5_000L), pauses)
        hint = 1
        updates.offline()
        first.join()
        assertTrue(first.isCancelled)
        assertNull(updates.onReconnect())
        hint = 3
        val resumed = checkNotNull(updates.onReconnect())
        assertNull(updates.onReconnect())
        resumed.join()
        assertEquals(listOf(5_000L, 30_000L), pauses)
        assertEquals(3, requests)
        assertEquals(release, updates.prompt)
        updates.dismissPrompt()
        updates.offline()
        assertNull(updates.onReconnect())
    }

    @Test
    fun progressSurvivesAHiddenOfferAndOnlyConfirmationStartsTheInstaller() = withOffer {
        click("Download and update")
        awaitLabel("Downloading update · 0%")
        report(37)
        awaitLabel("Downloading update · 37%")
        visible.value = false
        frames.settle()
        assertFalse(has("Cancel"))
        report(100)
        frames.settle()
        visible.value = true
        awaitLabel("Verifying and preparing the update…")
        ready.complete(Unit)
        awaitLabel("Restart")
        report(99)
        frames.settle()
        assertTrue(has("Restart"))
        assertEquals(listOf("prepare"), events.toList())
        click("Restart")
        await { "cleanup" in events }
        assertEquals(listOf("prepare", "install", "exit", "cleanup"), events.toList())
    }

    @Test
    fun cancellingAPreparedOfferDisposesItsFilesWithoutInstalling() = withOffer {
        ready.complete(Unit)
        click("Download and update")
        awaitLabel("Restart")
        click("Cancel")
        await { "cleanup" in events }
        assertNull(updates.prompt)
        assertFalse(has("Restart"))
        assertEquals(listOf("prepare", "cleanup"), events.toList())
    }

    @Test
    fun failedInstallerReleasesItsPackageAndRetryPreparesAFreshOne() = withOffer {
        failInstall = true
        ready.complete(Unit)
        click("Download and update")
        awaitLabel("Restart")
        click("Restart")
        awaitLabel("Could not start the update installer. Try again.")
        assertEquals(listOf("prepare", "install", "cleanup"), events.toList())
        failInstall = false
        click("Retry")
        awaitLabel("Restart")
        click("Restart")
        await { events.count { it == "cleanup" } == 2 }
        assertEquals(
            listOf("prepare", "install", "cleanup", "prepare", "install", "exit", "cleanup"),
            events.toList(),
        )
    }

    private fun withOffer(test: suspend Window.() -> Unit) = runBlocking(Dispatchers.Swing) {
        var checks = 0
        val updates = DesktopUpdates(this, version = "1.0", online = { true }) { checks++; release }
        checkNotNull(updates.checkOnStartup(true)).join()
        val window = Window(updates, coroutineContext)
        try {
            window.frames.settle()
            window.test()
            assertEquals(1, checks)
        } finally {
            window.scene.close()
        }
    }

    private inner class Window(val updates: DesktopUpdates, context: CoroutineContext) {
        val events = ConcurrentLinkedQueue<String>()
        val visible = mutableStateOf(true)
        val ready = CompletableDeferred<Unit>()
        var failInstall = false
        lateinit var report: (Int) -> Unit
        val scene = ImageComposeScene(800, 600, Density(1f), coroutineContext = context) {
            YummyDroidTheme {
                CompositionLocalProvider(LocalUiLanguage provides ContentLanguage.English) {
                    if (updates.prompt != null) {
                        DesktopUpdateDialog(
                            updates, close = { events.add("exit") }, onDismiss = updates::dismissPrompt,
                            modeless = true, visible = visible.value, prepare = ::prepare,
                        )
                    }
                }
            }
        }
        val frames = DesktopDialogFrames(scene, frames = 5, intervalNanos = 32_000_000L)

        private suspend fun prepare(info: AppUpdateInfo, progress: (Int) -> Unit): PendingDesktopUpdate {
            assertEquals(release, info)
            events.add("prepare")
            report = progress
            ready.await()
            val fail = failInstall
            return object : PendingDesktopUpdate {
                override fun installOnExit() {
                    events.add("install")
                    if (fail) throw IOException("installer failed")
                }

                override fun close() {
                    events.add("cleanup")
                }
            }
        }

        fun has(label: String) = scene.testNodes().any { it.hasTestLabel(label) }

        fun click(label: String) {
            val button = scene.testNodes().single { it.hasTestLabel(label) && SemanticsActions.OnClick in it.config }
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
        }

        suspend fun awaitLabel(label: String) = await { has(label) }

        suspend fun await(condition: () -> Boolean) = withTimeout(5_000) {
            do {
                delay(5)
                frames.settle()
            } while (!condition())
        }
    }

    private fun <T> withProperty(name: String, value: String, create: () -> T): T {
        val previous = System.setProperty(name, value)
        return try {
            create()
        } finally {
            if (previous == null) System.clearProperty(name) else System.setProperty(name, previous)
        }
    }
}
