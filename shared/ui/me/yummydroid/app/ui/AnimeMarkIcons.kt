package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark

internal data class AnimeListMarkVisual(
    val icon: ImageVector,
    val color: Color,
)

internal fun UserAnimeListMark.visual(light: Boolean): AnimeListMarkVisual = when (this) {
    UserAnimeListMark.Watching -> AnimeListMarkVisual(Icons.Default.RemoveRedEye, if (light) Color(0xFFB02734) else Color(0xFFFF5E66))
    UserAnimeListMark.Planned -> AnimeListMarkVisual(Icons.Default.Cloud, if (light) Color(0xFF7027AC) else Color(0xFFB66DFF))
    UserAnimeListMark.Watched -> AnimeListMarkVisual(Icons.Default.Flag, if (light) Color(0xFF006845) else Color(0xFF35D47A))
    UserAnimeListMark.Postponed -> AnimeListMarkVisual(Icons.Default.Schedule, if (light) Color(0xFF885200) else Color(0xFFFFB71B))
    UserAnimeListMark.Dropped -> AnimeListMarkVisual(Icons.Default.VisibilityOff, if (light) Color(0xFF555C67) else Color(0xFF9EA3AA))
}

internal val LocalAnimeCardMarks = compositionLocalOf<Map<Long, UserAnimeMark>> { emptyMap() }

@Composable
internal fun AnimeMarkIcons(
    animeId: Long,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
    overPoster: Boolean = false,
) {
    val mark = LocalAnimeCardMarks.current[animeId] ?: return
    if (mark.list == null && !mark.isFavorite) return
    val icons: @Composable () -> Unit = {
        mark.list?.let { list ->
            val visual = list.visual(isLightAppearance() && !overPoster)
            AnimeMarkIcon(visual.icon, list.localizedTitle(), visual.color, vertical)
        }
        if (mark.isFavorite) {
            val color = if (overPoster && isLightAppearance()) Color(0xFFFFBD78) else MaterialTheme.colorScheme.primary
            AnimeMarkIcon(Icons.Default.Favorite, cardFavoritesLabel(), color, vertical)
        }

    }
    if (vertical) {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { icons() }
    } else {
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { icons() }
    }
}

@Composable
private fun AnimeMarkIcon(icon: ImageVector, title: String, color: Color, vertical: Boolean) {
    Box(
        modifier = Modifier.size(if (vertical) AnimeCardBadgeHeight else 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            tint = color,
            modifier = Modifier.size(18.dp),
        )
    }
}
