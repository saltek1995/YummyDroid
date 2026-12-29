package me.yummydroid.app.ui

import android.graphics.Color
import androidx.annotation.OptIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.SubtitleAppearance
import me.yummydroid.app.data.SubtitleBackground
import me.yummydroid.app.data.SubtitleEdge
import me.yummydroid.app.data.SubtitleForeground
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class SubtitleAppearanceTest {
    @get:Rule val compose = createComposeRule()

    @OptIn(UnstableApi::class)
    @Test
    fun defaultsMatchOriginalPlayerStyleAndCustomColorsReachMedia3() {
        val defaults = SubtitleAppearance()
        assertEquals(SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION, defaults.bottomPaddingPercent / 100f)
        val original = defaults.captionStyle()
        assertEquals(Color.WHITE, original.foregroundColor)
        assertEquals(Color.TRANSPARENT, original.backgroundColor)
        assertEquals(CaptionStyleCompat.EDGE_TYPE_OUTLINE, original.edgeType)
        val custom = defaults.copy(
            foreground = SubtitleForeground.Yellow,
            background = SubtitleBackground.Translucent,
            edge = SubtitleEdge.Shadow,
        ).captionStyle()
        assertEquals(Color.YELLOW, custom.foregroundColor)
        assertEquals(0x99000000.toInt(), custom.backgroundColor)
        assertEquals(CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, custom.edgeType)
    }

    @Test
    fun previewEditsAndResetRemainLocalUntilApply() {
        var saved: SubtitleAppearance? = null
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
            ) {
                YummyDroidTheme {
                    SubtitleAppearanceDialog(
                        appearance = SubtitleAppearance(sizePercent = 140, bottomPaddingPercent = 20),
                        onApply = { saved = it },
                        onDismiss = { error("Unexpected dismissal") },
                    )
                }
            }
        }
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Cyan").performScrollTo().performClick()
        compose.onNodeWithText("Black").performScrollTo().performClick()
        compose.onNodeWithText("None").performScrollTo().performClick()
        compose.runOnIdle { assertNull(saved) }
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle {
            assertEquals(
                SubtitleAppearance(
                    foreground = SubtitleForeground.Cyan,
                    background = SubtitleBackground.Black,
                    edge = SubtitleEdge.None,
                ),
                saved,
            )
        }
    }
}
