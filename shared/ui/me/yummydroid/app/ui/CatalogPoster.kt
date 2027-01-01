package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path

@Composable
internal fun CatalogPoster(animeId: Long, url: String, posterWidthPx: Int?) {
    if (url.isNotBlank()) {
        PosterImage(url, null, Modifier.fillMaxSize(), posterWidthPx, fallbackId = animeId)
        return
    }

    PosterLandscape(animeId, Modifier.fillMaxSize())
}

// Keep a title's landscape consistent across shelves, filters and both card layouts.
@Composable
internal fun PosterLandscape(animeId: Long, modifier: Modifier) {
    Spacer(modifier.drawWithCache {
        val variant = animeId.hashCode() and Int.MAX_VALUE
        val palette = posterSkies[variant % posterSkies.size]
        val w = size.width
        val h = size.height
        val sky = Brush.verticalGradient(
            0f to Color(0xFF171B2C), 0.28f to palette.sky, 0.57f to palette.horizon,
            0.73f to palette.sky, 1f to Color(0xFF10131F),
        )
        val sun = Offset(w * (0.28f + (variant % 5) * 0.11f), h * (0.34f + (variant % 3) * 0.02f))
        val terrain = PosterTerrain(w, h, sun, variant)
        onDrawBehind {
            drawRect(sky)
            repeat(7) { i ->
                val x = w * (0.1f + i * 0.13f)
                val y = h * (0.14f + ((variant % 7 + 3 * i) % 7) * 0.024f)
                val radius = w * (if (i % 3 == 1) 0.006f else 0.004f)
                drawCircle(Color(0x9FE8E3E6), radius, Offset(x, y))
            }
            drawCircle(Color(0x25FFDBA6), w * 0.15f, sun)
            drawCircle(Color(0xFFFFDAA8), w * 0.106f, sun)
            drawPath(terrain.ridge, Color(0x95222B49))
            drawPath(terrain.shadow, Color(0x401B2034))
            drawPath(terrain.shore, Color(0xFF1B2034))
            repeat(5) { i ->
                val y = h * (0.61f + i * 0.014f)
                val x = sun.x + if (i % 2 == 0) w * 0.014f else -w * 0.014f
                val length = w * (0.1f - 0.018f * i)
                drawLine(Color(0x91FFE2BB), Offset(x - length, y), Offset(x + length, y), w * 0.008f)
            }
        }
    })
}

private class PosterTerrain(w: Float, h: Float, sun: Offset, variant: Int) {
    private val peakX = w * (if (sun.x < w / 2f) 0.74f else 0.26f)
    private val peakY = h * (0.33f + (variant % 4) * 0.024f)
    val ridge = Path().apply {
        moveTo(0f, h * 0.525f)
        lineTo(peakX - w * 0.22f, h * 0.5f)
        lineTo(peakX, peakY)
        lineTo(peakX + w * 0.21f, h * 0.49f)
        lineTo(w, h * 0.52f)
        lineTo(w, h * 0.58f)
        lineTo(0f, h * 0.58f)
        close()
    }
    val shadow = Path().apply {
        moveTo(peakX, peakY)
        lineTo(peakX + w * 0.21f, h * 0.49f)
        lineTo(w, h * 0.52f)
        lineTo(w, h * 0.58f)
        lineTo(peakX - w * 0.07f, h * 0.58f)
        close()
    }
    private val shift = (variant % 5 - 2) * 0.024f
    val shore = Path().apply {
        moveTo(0f, h * (0.46f + shift))
        lineTo(w * 0.23f, h * (0.505f + shift))
        lineTo(w * (0.39f + shift), h * 0.5f)
        lineTo(w * 0.6f, h * 0.56f)
        lineTo(w * 0.84f, h * (0.51f - shift))
        lineTo(w, h * (0.47f - shift))
        lineTo(w, h * 0.6f)
        lineTo(0f, h * 0.6f)
        close()
    }
}

private class PosterSky(val sky: Color, val horizon: Color)

private val posterSkies = listOf(
    PosterSky(Color(0xFF4E4169), Color(0xFFBE7894)),
    PosterSky(Color(0xFF285472), Color(0xFF78B8BD)),
    PosterSky(Color(0xFF704755), Color(0xFFE99B69)),
    PosterSky(Color(0xFF363E78), Color(0xFF988BCE)),
    PosterSky(Color(0xFF215358), Color(0xFF7FAFA9)),
    PosterSky(Color(0xFF45456A), Color(0xFFDB8C74)),
)
