package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class DesktopUpdateDownloadTest {
    @Test
    fun invalidPackageCanBeRetriedAndDismissedWithoutRestartingOrCheckingAgain() = runBlocking(Dispatchers.Swing) {
        // A bare filename without size or digest is rejected before the launcher or network is accessed.
        val offer = AppUpdateInfo(
            version = "v2.0", title = "YummyDroid 2.0", body = "", pageUrl = "", publishedAt = "",
            apkUrl = "missing-package.zip",
        )
        var checks = 0
        val updates = DesktopUpdates(this, version = "1.0", online = { true }) {
            checks++
            offer
        }
        checkNotNull(updates.checkOnStartup(true)).join()
        val language = mutableStateOf(ContentLanguage.Russian)
        val scene = ImageComposeScene(800, 600, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                CompositionLocalProvider(LocalUiLanguage provides language.value) {
                    if (updates.prompt != null) {
                        DesktopUpdateDialog(
                            updates, close = { error("Unexpected application exit") },
                            onDismiss = updates::dismissPrompt,
                            onRetry = { error("Expected a package retry") },
                        )
                    }
                }
            }
        }
        val frames = DesktopDialogFrames(scene, frames = 6, intervalNanos = 32_000_000L)
        fun has(label: String) = scene.testNodes().any { it.hasTestLabel(label) }
        fun click(label: String) {
            val button = scene.testNodes().single { it.hasTestLabel(label) && SemanticsActions.OnClick in it.config }
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
        }
        suspend fun awaitError(message: String) {
            withTimeout(5_000) {
                do {
                    delay(5)
                    frames.settle()
                } while (!has(message))
            }
        }
        try {
            frames.settle()
            click("Скачать и обновить")
            awaitError("Не удалось загрузить или проверить обновление. Повторите попытку.")
            assertTrue(has("Повторить"))
            assertFalse(has("Перезапустить"))

            // A new failure should use the current language, even when retrying the same offer.
            language.value = ContentLanguage.English
            frames.settle()
            click("Retry")
            awaitError("Could not download or verify the update. Try again.")
            assertTrue(has("Retry"))
            assertFalse(has("Restart"))
            assertEquals(1, checks)
            click("Close")
            frames.settle()
            assertNull(updates.prompt)
            assertFalse(has(offer.title))
        } finally {
            scene.close()
        }
    }
}
