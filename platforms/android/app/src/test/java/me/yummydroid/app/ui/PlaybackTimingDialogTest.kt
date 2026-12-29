package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class PlaybackTimingDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun enablingAutoplayRestoresSavedDelayAndResetOnlyTouchesPlaybackTiming() {
        val original = AppSettings(
            playerSpeed = PlayerSpeed.X15,
            autoplayNextEpisode = false,
            skipCountdownSeconds = 12,
            nextEpisodeDelaySeconds = 3,
            showSkipTimelineMarkers = false,
        )
        var saved: AppSettings? = null
        show { PlaybackTimingDialog(original, onApply = { saved = it }, onDismiss = {}) }
        compose.onNodeWithText("Wait before next episode").assertDoesNotExist()
        compose.onNodeWithText("Autoplay next episode").performScrollTo().performClick()
        compose.onNodeWithText("3 s").assertExists()
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("8 s").assertExists()
        compose.onNodeWithText("Immediately").assertExists()
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle { assertEquals(AppSettings(playerSpeed = PlayerSpeed.X15), saved) }
    }

    @Test
    fun cancellingStopsPendingAdvanceAndPlayNowOnlyRunsOnce() {
        lateinit var countdown: NextEpisodeCountdown
        var advances = 0
        show {
            countdown = rememberEpisodeAdvance(
                Unit, { AppSettings(nextEpisodeDelaySeconds = 30) }, { true },
            ) { advances++ }
        }
        compose.runOnIdle { countdown.start() }
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle {
            countdown.playNow()
            assertEquals(0, advances)
            countdown.start()
        }
        compose.onNodeWithText("Play now").performClick()
        compose.runOnIdle {
            countdown.playNow()
            assertEquals(1, advances)
            assertEquals(0, countdown.remainingSeconds)
        }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme { content() }
            }
        }
    }
}
