package me.yummydroid.app.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class MediaAppearanceThemeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun videoKeepsItsOwnDarkSurfaceAndCompositionWhenTheAppThemeChanges() {
        val appearance = mutableStateOf(AppAppearance.Light)
        var instances = 0
        var checks = 0
        compose.setContent {
            YummyDroidTheme {
                AppAppearanceTheme(appearance.value) {
                    val light = isLightAppearance()
                    val panel = ShelfPanelColor
                    MediaAppearanceTheme {
                        remember { ++instances }
                        val dark = !isLightAppearance()
                        val scheme = MaterialTheme.colorScheme
                        val text = LocalContentColor.current
                        val dialog = ShelfPanelColor
                        SideEffect {
                            assertEquals(appearance.value == AppAppearance.Light, light)
                            assertEquals(light, panel.luminance() > 0.5f)
                            assertTrue(dark && scheme.background.luminance() < 0.1f)
                            assertTrue((text.luminance() + 0.05f) / (dialog.luminance() + 0.05f) > 4.5f)
                            checks++
                        }
                    }
                }
            }
        }
        compose.runOnIdle { appearance.value = AppAppearance.Oled }
        compose.runOnIdle { appearance.value = AppAppearance.Light }
        compose.runOnIdle {
            assertEquals(1, instances)
            assertTrue(checks >= 3)
        }
    }
}
