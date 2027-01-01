package me.yummydroid.app.ui

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import kotlin.math.roundToInt
import me.yummydroid.app.InputAction
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.ui.theme.YummyDroidTheme
import me.yummydroid.app.ui.theme.YummySizes
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class PlayerShellStatusLayoutTest {
    @get:Rule val compose = createComposeRule()
    @Test fun shortLandscape() = verifyLayout(DpSize(640.dp, 320.dp))
    @Test fun shortLandscapeWithLargeText() = verifyLayout(DpSize(640.dp, 252.dp), fontScale = 1.5f)
    @Test fun landscapeAt130PercentInterfaceScale() = verifyLayout(DpSize((640f / 1.3f).dp, (320f / 1.3f).dp))
    @Test fun portraitPhone() = verifyLayout(DpSize(360.dp, 640.dp))
    @Test fun portraitTablet() = verifyLayout(DpSize(800.dp, 1280.dp))
    @Test fun televisionDpad() = verifyLayout(DpSize(960.dp, 540.dp), true)

    private fun verifyLayout(size: DpSize, television: Boolean = false, fontScale: Float = 1f) {
        var clicks = 0
        var density = 1f
        val controls = 60.dp
        val error = List(80) { "Источник временно недоступен. Проверьте соединение и повторите попытку." }.joinToString("\n")
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size)) {
                val currentDensity = LocalDensity.current.density
                val context = statusContext(size, currentDensity, fontScale, television)
                val navigation = remember { AppNavigationController() }
                val focus = remember { FocusRequester() }
                SideEffect { density = currentDensity }
                CompositionLocalProvider(
                    LocalContext provides context,
                    LocalDensity provides androidx.compose.ui.unit.Density(currentDensity, fontScale),
                    LocalConfiguration provides context.resources.configuration,
                    LocalUiLanguage provides ContentLanguage.Russian,
                    LocalAppNavigationController provides navigation,
                ) {
                    YummyDroidTheme {
                        Box(Modifier.fillMaxSize().navigationFocusBoundary().testTag("status-root")) {
                            PlayerErrorPanel(error, focus, { clicks++ },
                                Modifier.fillMaxSize().padding(vertical = controls))
                        }
                    }
                }
            }
        }
        val root = compose.onNodeWithTag("status-root").fetchSemanticsNode().boundsInRoot
        val retry = compose.onNodeWithTag(PLAYER_SHELL_ERROR_RETRY_TAG).assertIsDisplayed()
        val before = retry.fetchSemanticsNode().boundsInRoot
        val message = compose.onNodeWithTag(PLAYER_SHELL_ERROR_MESSAGE_TAG)
        val messageBounds = message.fetchSemanticsNode().boundsInRoot
        val bars = controls.value * density to controls.value * density
        assertTrue("Retry minimum height: $before", before.height >= YummySizes.dialogButtonHeight.value * density - 2)
        assertTrue("Top clearance: $messageBounds, bars=$bars", messageBounds.top >= root.top + bars.first + 8 * density - 2)
        assertTrue("One readable line of error text: $messageBounds", messageBounds.height >= 23f * fontScale * density - 2)
        assertTrue("Message and Retry separated", messageBounds.bottom <= before.top + 2 || messageBounds.right <= before.left + 2)
        assertTrue("Bottom clearance: $before, bars=$bars", before.bottom <= root.bottom - bars.second - 8 * density + 2)
        assertTrue(before.left >= root.left - 2 && before.right <= root.right + 2)
        val scroller = compose.onNode(hasScrollAction())
        val range = scroller.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(range.maxValue() > 0)
        if (television) {
            message.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
            message.assertIsFocused().performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
            compose.waitForIdle()
            assertTrue("D-pad scroll", compose.runOnIdle { range.value() > 0 })
            message.assertIsFocused()
        }
        scroller.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1_000_000f) }
        compose.waitForIdle()
        assertTrue("Error end reachable", compose.runOnIdle { abs(range.value() - range.maxValue()) <= 2 })
        assertEquals(before, retry.fetchSemanticsNode().boundsInRoot)
        retry.performClick()
        compose.runOnIdle { assertEquals(1, clicks) }
    }

    @Composable
    private fun statusContext(size: DpSize, currentDensity: Float, fontScale: Float, television: Boolean): Context {
        val base = LocalContext.current
        val config = LocalConfiguration.current
        val configuration = remember(config, size, currentDensity) {
            Configuration(config).apply {
                densityDpi = (currentDensity * 160).roundToInt()
                this.fontScale = fontScale
                screenWidthDp = size.width.value.roundToInt()
                screenHeightDp = size.height.value.roundToInt()
                smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
                orientation = if (screenWidthDp > screenHeightDp) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                uiMode = (uiMode and Configuration.UI_MODE_TYPE_MASK.inv()) or
                    if (television) Configuration.UI_MODE_TYPE_TELEVISION else Configuration.UI_MODE_TYPE_NORMAL
            }
        }
        return remember(base, configuration) { base.createConfigurationContext(configuration) }
    }
}
