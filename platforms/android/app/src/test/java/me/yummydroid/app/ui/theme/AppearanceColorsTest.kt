package me.yummydroid.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.ui.ratingColorForSiteScale

class AppearanceColorsTest {
    @Test fun classicPreservesTheExistingSchemeAndOledUsesTrueBlack() {
        assertSame(YummyDarkColors, YummyDarkColors.withAppearance(AppAppearance.Classic, systemDark = false))
        val oled = YummyDarkColors.withAppearance(AppAppearance.Oled, systemDark = false)
        val midnight = YummyDarkColors.withAppearance(AppAppearance.Midnight, systemDark = false)
        assertEquals(Color.Black, oled.background)
        assertNotEquals(oled.background, midnight.background)
        assertNotEquals(oled.primary, midnight.primary)
    }

    @Test fun onlyTheSystemChoiceDependsOnNightMode() {
        val light = YummyDarkColors.withAppearance(AppAppearance.Light, systemDark = true)
        assertTrue(light.background.luminance() > 0.8f)
        assertSame(light, YummyDarkColors.withAppearance(AppAppearance.System, systemDark = false))
        assertSame(YummyDarkColors, YummyDarkColors.withAppearance(AppAppearance.System, systemDark = true))
        for (appearance in AppAppearance.entries - AppAppearance.System) {
            val day = YummyDarkColors.withAppearance(appearance, systemDark = false)
            val night = YummyDarkColors.withAppearance(appearance, systemDark = true)
            assertEquals(day.background, night.background)
            assertEquals(day.primary, night.primary)
        }
    }

    @Test fun alternativePalettesKeepTextAndSiteRatingsLegible() {
        for (appearance in listOf(AppAppearance.Oled, AppAppearance.Midnight, AppAppearance.Light)) {
            val colors = YummyDarkColors.withAppearance(appearance, systemDark = false)
            val light = appearance == AppAppearance.Light
            fun check(foreground: Color, background: Color) {
                val a = foreground.luminance()
                val b = background.luminance()
                val contrast = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
                assertTrue(contrast >= 4.5f, "$appearance $foreground on $background has contrast $contrast")
            }
            check(colors.onPrimary, colors.primary)
            check(colors.onSecondaryContainer, colors.secondaryContainer)
            check(colors.onSurfaceVariant, colors.secondaryContainer)
            if (light) {
                for (surface in listOf(colors.background, colors.surface, colors.secondaryContainer)) {
                    check(colors.onSurface.copy(alpha = 0.70f).compositeOver(surface), surface)
                    check(colors.onSurfaceVariant.copy(alpha = YummyAlpha.disabledLightContent).compositeOver(surface), surface)
                }
                val row = colors.surfaceVariant.copy(alpha = YummyAlpha.rowSurface).compositeOver(colors.surface)
                fun saving(ink: Color) = ink.copy(alpha = YummyAlpha.disabledLightContent).compositeOver(row)
                check(saving(colors.onSurface), row)
                check(saving(colors.onSurfaceVariant), row)
                check(saving(colors.onPrimary), saving(colors.primary))
                for (score in 0..10) check(saving(ratingColorForSiteScale(score.toDouble(), true)), row)
                for (opacity in listOf(0.11f, 0.15f)) {
                    val selected = colors.primary.copy(alpha = opacity).compositeOver(colors.background)
                    check(colors.primary, selected)
                    check(colors.onSurfaceVariant, selected)
                }
                check(colors.onPrimary, lerp(colors.primary, colors.onPrimary, 0.14f))
                check(colors.onPrimaryContainer, colors.primaryContainer)
                check(colors.onError, colors.error)
                check(colors.onErrorContainer, colors.errorContainer)
                check(colors.onTertiaryContainer, colors.tertiaryContainer)
                check(colors.inverseOnSurface, colors.inverseSurface)
                check(colors.inversePrimary, colors.inverseSurface)
                for (foreground in listOf(colors.primary, colors.onSurface, colors.onSurfaceVariant, colors.error)) {
                    check(foreground, colors.surfaceDim)
                }
            }
            for (background in listOf(colors.background, colors.surface)) {
                check(colors.primary, background)
                check(colors.onSurface, background)
                check(colors.onSurfaceVariant, background)
                for (score in listOf(4.0, 6.0, 8.0)) check(ratingColorForSiteScale(score, light), background)
            }
        }
    }
}
