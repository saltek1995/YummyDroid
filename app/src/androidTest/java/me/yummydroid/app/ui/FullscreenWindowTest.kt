package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import me.yummydroid.app.MainActivityWindowController
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FullscreenWindowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun toolbarOnlySeesWindowCutoutsThatReachTheTopRow() {
        compose.runOnIdle {
            MainActivityWindowController(compose.activity).applyCurrentMode(false, false)
        }
        var actual: TopCutout? = null
        var scale = 1f
        compose.setContent {
            val density = LocalDensity.current
            val cutout = currentTopCutout()
            SideEffect { actual = cutout; scale = density.density }
            Box(Modifier.fillMaxSize())
        }
        compose.runOnIdle {
            val root = compose.activity.window.decorView
            val rect = ViewCompat.getRootWindowInsets(root)?.displayCutout?.boundingRects
                ?.firstOrNull { !it.isEmpty && it.top < 56 * scale && it.bottom > 0 }
            val expected = rect?.let { TopCutout((it.left / scale).dp, (it.right / scale).dp, (it.bottom / scale).dp) }
            assertEquals(expected, actual)
        }
    }

    @Test
    fun appAndPlayerBothRestoreFullscreenAfterTheSystemBarsAreShown() {
        val window = compose.activity.window
        val modes = MainActivityWindowController(compose.activity)
        compose.setContent { Box(Modifier.fillMaxSize()) }
        val bars = WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars()
        for (player in listOf(false, true, false)) {
            compose.runOnIdle {
                WindowCompat.getInsetsController(window, window.decorView).show(bars)
            }
            compose.waitForIdle()
            compose.runOnIdle { modes.applyCurrentMode(isPlayerRoute = player, isInPictureInPictureMode = false) }
            compose.waitUntil(timeoutMillis = 5000) {
                compose.runOnUiThread {
                    val insets = ViewCompat.getRootWindowInsets(window.decorView)
                    insets != null && !insets.isVisible(WindowInsetsCompat.Type.statusBars()) &&
                        !insets.isVisible(WindowInsetsCompat.Type.navigationBars())
                }
            }
        }
    }
}
