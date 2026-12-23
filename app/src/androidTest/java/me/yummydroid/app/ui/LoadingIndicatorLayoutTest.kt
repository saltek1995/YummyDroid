package me.yummydroid.app.ui

import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class LoadingIndicatorLayoutTest {
    @get:Rule val compose = createComposeRule()

    private fun indicatorBounds() = compose.onNode(
        SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate),
        useUnmergedTree = true,
    ).fetchSemanticsNode().boundsInRoot

    @Test
    fun shellAndBufferingStayCenteredWithoutAPlayButtonAndDoNotBlockVideoTaps() {
        val preparing = mutableStateOf(true)
        var taps = 0
        compose.setContent {
            YummyDroidTheme {
                Box(Modifier.fillMaxSize()) {
                    AndroidView(
                        factory = { View(it).apply { setOnClickListener { taps++ } } },
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (preparing.value) {
                        PlayerShellStatus(null, remember { FocusRequester() }, onRetry = {})
                    } else {
                        PlayerLoadingIndicator()
                    }
                }
            }
        }
        val center = compose.onRoot().fetchSemanticsNode().boundsInRoot.center
        val shell = indicatorBounds()
        assertEquals(center.x, shell.center.x, 1f)
        assertEquals(center.y, shell.center.y, 1f)
        assertTrue(shell.width > 0f)
        assertEquals(shell.width, shell.height, 0f)
        compose.runOnIdle { preparing.value = false }
        assertEquals(shell, indicatorBounds())
        compose.onRoot().performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, taps) }
    }

    @Test
    fun pageButtonAndCastDiscoveryUseTheSameDiameter() {
        val inButton = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                YummyDroidTheme {
                    if (inButton.value) {
                        DialogActionButton("OK", {}, compact = true, loading = true)
                    } else {
                        LoadingPane(Modifier.fillMaxSize())
                    }
                }
            }
        }
        val diameter = indicatorBounds().width
        compose.runOnIdle { inButton.value = true }
        assertEquals(diameter, indicatorBounds().width, 0f)
        assertEquals(diameter, indicatorBounds().height, 0f)
        compose.runOnIdle {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val chooser = LayoutInflater.from(context).inflate(R.layout.mr_chooser_dialog, FrameLayout(context), false)
            val indicator = chooser.findViewById<LoadingIndicatorView>(R.id.mr_chooser_search_progress_bar)
            indicator.measure(0, 0)
            assertTrue(indicator.isIndeterminate)
            assertEquals(diameter, indicator.measuredWidth.toFloat(), 1f)
            assertEquals(indicator.measuredWidth, indicator.measuredHeight)
        }
    }
}
