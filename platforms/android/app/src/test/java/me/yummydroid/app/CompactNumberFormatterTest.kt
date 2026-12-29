package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals

class CompactNumberFormatterTest {
    @Test
    fun cardCountsKeepHalfUpRoundingAndUnitBoundaries() {
        val values = listOf(-1L, 0, 999, 1000, 1049, 1050, 9949, 9950, 99_949, 99_950, 100_000,
            100_499, 100_500, 999_500, 1_000_000, 1_049_999, 1_050_000, 9_999_999, 10_000_000,
            10_499_999, 10_500_000, Int.MAX_VALUE.toLong(), Long.MAX_VALUE)
        for (value in values) {
            val expected = when {
                value >= 10_000_000 -> "%.0f млн".format(java.util.Locale.US, value / 1_000_000.0)
                value >= 1_000_000 -> "%.1f млн".format(java.util.Locale.US, value / 1_000_000.0)
                value >= 100_000 -> "%.0f тыс".format(java.util.Locale.US, value / 1_000.0)
                value >= 1_000 -> "%.1f тыс".format(java.util.Locale.US, value / 1_000.0)
                else -> value.toString()
            }
            assertEquals(expected, formatCompactCount(value, "тыс", "млн"), "count=$value")
        }
    }

    @Test
    fun scoresKeepExactOneDecimalDisplayAcrossTheWholeScale() {
        for (score in (0..1000).map { it / 100.0 } + listOf(-0.0, -0.5, 10.04)) {
            assertEquals("%.1f".format(java.util.Locale.US, score), formatRating(score), "score=$score")
        }
    }

    @Test
    fun viewsUseExpectedThresholdPrecision() {
        assertEquals("999", formatViews(999))
        assertEquals("1.2 K", formatViews(1_234))
        assertEquals("448 K", formatViews(448_000))
        assertEquals("1.3 M", formatViews(1_300_000))
        assertEquals("12 M", formatViews(12_000_000))
    }

    @Test
    fun compactCountAcceptsLocalizedSuffixes() {
        assertEquals("1.2 thousand", formatCompactCount(1_234, "thousand", "million"))
        assertEquals("1.3 million", formatCompactCount(1_300_000, "thousand", "million"))
    }

    @Test
    fun ratingAlwaysUsesOneDecimalWithDotSeparator() {
        assertEquals("9.6", formatRating(9.56))
    }
}
