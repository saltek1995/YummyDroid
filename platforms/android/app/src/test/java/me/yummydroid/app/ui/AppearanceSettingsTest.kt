package me.yummydroid.app.ui

import android.content.res.Configuration
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
class AppearanceSettingsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun systemThemeUpdatesInPlaceAndOnlyLightOverridesTheOuterTextColor() {
        val selected = mutableStateOf(AppAppearance.System)
        val night = mutableIntStateOf(Configuration.UI_MODE_NIGHT_NO)
        var light = false
        var text = Color.Unspecified
        var onBackground = Color.Unspecified
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night.intValue
            }
            YummyDroidTheme {
                CompositionLocalProvider(LocalConfiguration provides configuration, LocalContentColor provides Color.White) {
                    AppAppearanceTheme(selected.value) {
                        val isLight = isLightAppearance()
                        val content = LocalContentColor.current
                        val scheme = MaterialTheme.colorScheme
                        SideEffect {
                            light = isLight
                            text = content
                            onBackground = scheme.onBackground
                        }
                    }
                }
            }
        }
        compose.runOnIdle {
            assertTrue(light)
            assertEquals(onBackground, text)
            night.intValue = Configuration.UI_MODE_NIGHT_YES
        }
        compose.runOnIdle {
            assertFalse(light)
            assertEquals(Color.White, text)
            selected.value = AppAppearance.Light
        }
        compose.runOnIdle {
            assertTrue(light)
            assertEquals(onBackground, text)
            selected.value = AppAppearance.Classic
            night.intValue = Configuration.UI_MODE_NIGHT_NO
        }
        compose.runOnIdle {
            assertFalse(light)
            assertEquals(Color.White, text)
        }
    }
}
