package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush

@Composable
internal fun MobileDetailsArtwork(url: String, geometry: DetailsHeroLayoutGeometry, modifier: Modifier) {
    val background = MaterialTheme.colorScheme.background
    val titleAlpha = if (isLightAppearance()) LIGHT_DETAILS_TEXT_SCRIM_ALPHA else 0.72f
    // Crop to the header only. Expanding the synopsis must never resize or move the still.
    Box(modifier) {
        PosterImage(
            url = url,
            contentDescription = null,
            modifier = Modifier.fillMaxWidth()
                .height(geometry.topPadding + geometry.posterWidth * 1.5f)
                .drawWithCache {
                    val titleTop = (geometry.topPadding.toPx() / size.height).coerceIn(0.1f, 0.9f)
                    val fade = Brush.verticalGradient(
                        0f to background.copy(alpha = 0.12f),
                        titleTop to background.copy(alpha = titleAlpha),
                        1f to background,
                    )
                    onDrawWithContent {
                        drawContent()
                        drawRect(fade)
                    }
                },
        )
    }
}
