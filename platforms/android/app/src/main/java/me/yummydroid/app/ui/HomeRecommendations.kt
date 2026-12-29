package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.getHomeRecommendations
import me.yummydroid.app.ui.components.focusRing

@Composable
internal fun homeRecommendationsAction(model: BrowseHomeContentModel, openAnime: (Long) -> Unit): (() -> Unit)? {
    val repository = LocalCommunity.current?.repository ?: return null
    val viewer = LocalViewerId.current
    if (model.forcedOfflineMode) return null
    var open by rememberSaveable(viewer, model.state.contentSessionRevision) { mutableStateOf(false) }
    if (open && model.active) {
        val returnToMenu = LocalSiteMenuReturn.current
        val resume = model.state.shelfResume
        val history = model.state.historyProgress
        val recent = remember(resume, history) {
            (history.values.asSequence() + listOfNotNull(resume)).recentRecommendationSource()
        }
        HomeRecommendationsDialog(
            repository = repository,
            viewer = viewer,
            recent = recent,
            onDismiss = {
                open = false
                returnToMenu?.value = SiteMenuAction.Recommendations
            },
            onOpenAnime = {
                open = false
                openAnime(it)
            },
        )
    }
    return { open = true }
}

@Composable
internal fun HomeRecommendationEntry(
    besideResume: Boolean,
    compact: Boolean,
    iconOnly: Boolean,
    modifier: Modifier,
    onOpen: () -> Unit,
) {
    val shape = RoundedCornerShape(if (compact) 14.dp else 18.dp)
    val size = when {
        !besideResume -> Modifier.fillMaxWidth().height(52.dp)
        iconOnly -> Modifier.width(58.dp).height(if (compact) 64.dp else 96.dp)
        else -> Modifier.width(204.dp).height(if (compact) 64.dp else 104.dp)
    }
    val label = uiText(R.string.home_recommendations)
    ActionHint(label, modifier, enabled = iconOnly) {
        Surface(
            onClick = onOpen,
            modifier = size.focusRing(shape),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = shape,
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.AutoAwesome, if (iconOnly) label else null, modifier = Modifier.size(24.dp))
                if (!iconOnly) {
                    Text(
                        label, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (!besideResume) Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                }
            }
        }
    }
}

@Composable
internal fun HomeRecommendationsDialog(
    repository: YummyAnimeRepository,
    viewer: Long?,
    recent: PlaybackProgress?,
    onDismiss: () -> Unit,
    onOpenAnime: (Long) -> Unit,
) {
    key(repository, viewer) {
        val site = rememberLazyGridState()
        val similar = key(recent?.animeId) { rememberLazyGridState() }
        var showingSimilar by rememberSaveable(recent?.animeId) { mutableStateOf(false) }
        val session = remember(recent?.animeId) { RecommendationSession(recent, site, similar, showingSimilar) }
        SideEffect { showingSimilar = session.similar }
        CatalogPage(title = uiText(R.string.home_recommendations), onBack = onDismiss) { width ->
            RecommendationsScreen(
                session, width,
                load = { source, preview -> repository.getHomeRecommendations(viewer, source, preview) },
                onOpenAnime = onOpenAnime,
            )
        }
    }
}
