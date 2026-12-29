package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.data.Anime
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor

@Composable
internal fun NewEpisodesHeading(title: String) {
    Text(
        title, modifier = Modifier.padding(top = YummySpacing.sm).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
internal fun NewEpisodeRow(anime: Anime, meta: String, onOpenAnime: (Long) -> Unit) {
    EpisodeListRow(anime.title, anime.posterUrl, meta, Modifier.fillMaxWidth()) { onOpenAnime(anime.id) }
}

@Composable
internal fun EpisodeListRow(title: String, poster: String, meta: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier = modifier.fillMaxWidth().background(yummySurfaceColor(YummySurfaceRole.Row), YummyRadii.actionShape)
            .dpadClickable(YummyRadii.actionShape, onClick)
            .semantics { role = Role.Button }
            .padding(horizontal = YummySpacing.sm, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val thumbnail = Modifier.size(44.dp, 66.dp)
        val fallback = title.hashCode().toLong()
        if (poster.isBlank()) {
            PosterLandscape(fallback, thumbnail.clip(RoundedCornerShape(YummyRadii.small)))
        } else {
            PosterImage(poster, null, thumbnail, cornerRadius = YummyRadii.small, fallbackId = fallback)
        }
        Column(
            Modifier.weight(1f).heightIn(min = YummySizes.actionSize),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs, Alignment.CenterVertically),
        ) {
            Text(
                title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (meta.isNotBlank()) Text(
                meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
