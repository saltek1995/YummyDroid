package me.yummydroid.app.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import me.yummydroid.app.baseUiDensityDpi
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w800dp-h1200dp-port-mdpi")
class WindowHintsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun hintsFollowTheWindowEvenWhenTheDisplayConfigurationDoesNotChange() {
        val pixels = mutableStateOf(IntSize.Zero)
        val window = object : WindowInfo {
            override val isWindowFocused = true
            override val containerSize get() = pixels.value
        }
        val density = compose.activity.baseUiDensityDpi()
        var observed = DpSize.Unspecified
        compose.setContent {
            CompositionLocalProvider(LocalWindowInfo provides window) {
                val hints = platformWindowHints()
                SideEffect { observed = hints.size }
            }
        }
        compose.runOnIdle {
            assertEquals(DpSize.Zero, observed)
            pixels.value = IntSize(3 * density, 5 * density)
        }
        compose.runOnIdle {
            assertEquals(DpSize(480.dp, 800.dp), observed)
            pixels.value = IntSize(5 * density, 3 * density)
        }
        compose.runOnIdle { assertEquals(DpSize(800.dp, 480.dp), observed) }
    }
}
