package me.yummydroid.app.ui

import me.yummydroid.app.data.SimilarTitlesResult
import me.yummydroid.app.data.loadSimilarTitles
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun DesktopSimilarTitles(
    api: YummyAnimeApi,
    info: AnimeDetails,
    token: String?,
    onOpen: (Long) -> Unit,
) = key(api, info.id, token) {
    var result by rememberSaveable { mutableStateOf<SimilarTitlesResult?>(null) }
    if (result == null && LocalUiControlEffectsEnabled.current) LaunchedEffect(Unit) {
        result = withContext(Dispatchers.IO) { loadSimilarTitles(info.id) { api.getAnimeRecommendations(it) } }
    }
    SimilarTitlesSection(result, retry = { result = null }) { titles ->
        SimilarPosters(titles, onOpen)
    }
}

@Composable
private fun SimilarPosters(titles: List<Anime>, onOpen: (Long) -> Unit) {
    val scroll = rememberLazyListState()
    val links = rememberTitleLinks(onOpen)
    val posterWidth = with(LocalDensity.current) { SimilarTitleWidth.roundToPx() }
    SimilarTitlesRow(titles, scroll) { index, anime, modifier ->
        val interaction = remember { MutableInteractionSource() }
        val focused = interaction.collectIsFocusedAsState().value && showsKeyboardFocus()
        val hovered by interaction.collectIsHoveredAsState()
        Box(
            modifier.navigationEntryFocus(links.returning == anime.id).focusProperties {
                if (index == 0) left = FocusRequester.Cancel
                if (index == titles.lastIndex) right = FocusRequester.Cancel
            }.clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                links.open(anime.id)
            },
        ) {
            AdaptiveAnimeCard(
                anime, meta = null, extra = null, focused = focused,
                expanded = focused || hovered, posterWidthPx = posterWidth,
            )
        }
    }
    HorizontalScrollbar(
        adapter = rememberScrollbarAdapter(scroll),
        modifier = Modifier.fillMaxWidth().padding(horizontal = YummySpacing.lg),
        style = LocalScrollbarStyle.current.copy(
            thickness = 6.dp,
            unhoverColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
            hoverColor = MaterialTheme.colorScheme.primary,
        ),
    )
}

internal class TitleLinks(val returning: Long?, val open: (Long) -> Unit)

// Each list remembers its own link, even when both contain the same anime.
@Composable
internal fun rememberTitleLinks(onOpen: (Long) -> Unit): TitleLinks {
    var opened by rememberSaveable { mutableStateOf<Long?>(null) }
    val active = LocalUiControlEffectsEnabled.current
    val returning = remember(active) { opened.takeIf { active } }
    if (returning != null) LaunchedEffect(returning) { opened = null }
    return TitleLinks(returning) { id ->
        if (active) {
            opened = id
            onOpen(id)
        }
    }
}
