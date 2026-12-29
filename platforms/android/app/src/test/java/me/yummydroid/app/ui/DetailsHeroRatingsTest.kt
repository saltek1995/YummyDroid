package me.yummydroid.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.ui.theme.YummyDarkColors
import me.yummydroid.app.ui.theme.withAppearance

class DetailsHeroRatingsTest {
    @Test
    fun externalRatingPresenceFollowsProviderRatings() {
        assertFalse(RatingDetails().hasExternalRatings())
        assertTrue(RatingDetails(kinopoisk = 7.5).hasExternalRatings())
    }

    @Test
    fun externalRatingDisplaysKeepStableProviderOrder() {
        val displays = detailsHeroExternalRatingDisplays(
            RatingDetails(
                kinopoisk = 7.5,
                worldArt = 8.1,
                aniDub = 6.9,
            ),
        )

        assertEquals(listOf("World Art", "Kinopoisk", "Anilibria"), displays.map { it.title })
        assertEquals(listOf("8.1", "7.5", "6.9"), displays.map { it.value })
    }

    @Test
    fun siteRatingColorUsesExistingThresholds() {
        assertEquals(Color(0xFFFF6666), ratingColorForSiteScale(4.9))
        assertEquals(Color(0xFFF2B800), ratingColorForSiteScale(5.0))
        assertEquals(Color(0xFFF2B800), ratingColorForSiteScale(6.9))
        assertEquals(Color(0xFF3CCE7B), ratingColorForSiteScale(7.0))
    }

    @Test
    fun lightThemeKeepsTextAndRatingsLegibleOverBlackArtwork() {
        val colors = YummyDarkColors.withAppearance(AppAppearance.Light, systemDark = false)
        val backdrop = colors.background.copy(alpha = LIGHT_DETAILS_TEXT_SCRIM_ALPHA).compositeOver(Color.Black)
        val ratings = (1..10).map { ratingScaleColorForValue(it, light = true) }.distinct()
        assertEquals(3, ratings.size)
        for (color in ratings + listOf(colors.primary, colors.onSurface, colors.onSurfaceVariant)) {
            val contrast = (backdrop.luminance() + 0.05f) / (color.luminance() + 0.05f)
            assertTrue(contrast >= 4.5f, "$color on $backdrop has contrast $contrast")
        }
    }

    @Test
    fun wrappedNamesAndTranslationsStayLegibleAtTheFarEdgeOfArtwork() {
        for (appearance in AppAppearance.entries) {
            val colors = YummyDarkColors.withAppearance(appearance, systemDark = true)
            val light = colors.background.luminance() > 0.5f
            val art = if (light) Color.Black else Color.White
            val backdrop = detailsTextScrim(colors.background, light).compositeOver(art).luminance()
            for (text in listOf(colors.onSurface, colors.onSurfaceVariant)) {
                val ink = text.luminance()
                val contrast = (maxOf(backdrop, ink) + 0.05f) / (minOf(backdrop, ink) + 0.05f)
                assertTrue(contrast >= 4.5f, "$appearance title contrast $contrast")
            }
        }
    }
}
