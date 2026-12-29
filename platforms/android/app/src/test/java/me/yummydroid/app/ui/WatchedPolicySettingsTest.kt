package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import kotlin.test.assertEquals
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.WatchedPolicy
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w960dp-h540dp-land-television-mdpi")
class WatchedPolicySettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun remoteCanToggleTheModeAdjustAllThreeLimitsAndReturnToTheOldPercentage() {
        val settings = mutableStateOf(AppSettings(watchedThresholdPercent = 87))
        compose.setContent {
            val mode = LocalInputModeManager.current
            LaunchedEffect(Unit) { mode.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    Column(Modifier.navigationFocusBoundary()) {
                        WatchedPolicySettings(settings.value) { settings.value = it }
                    }
                }
            }
        }
        val toggle = compose.onNodeWithText("Count episodes as watched by time remaining")
        toggle.assertIsOff().performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("87%").assertIsDisplayed()
        toggle.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        toggle.assertIsOn().assertIsFocused()
        compose.onNodeWithText("87%").assertDoesNotExist()
        compose.onNodeWithText("80%", substring = true).assertIsDisplayed()
        for (limit in listOf("00:35", "01:35", "05:05")) {
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
            compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
            compose.onNodeWithText(limit).assertIsDisplayed()
        }
        compose.runOnIdle { assertEquals(WatchedPolicy.RemainingTime(35, 95, 305), settings.value.watchedPolicy) }
        repeat(3) { compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionUp) } }
        toggle.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        toggle.assertIsOff().assertIsFocused()
        compose.onNodeWithText("87%").assertIsDisplayed()
    }
}
