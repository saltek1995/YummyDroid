package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.PublicTitleLists
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.ui.theme.YummySpacing

// A public library requires a public marks request and a host able to open its posters.
internal class PeopleLibrary(
    val source: PublicTitleLists,
    val onAnime: (Long) -> Unit,
    val openList: ((Long, PeopleRoute.Titles) -> Unit)? = null,
    val openLibrary: ((ClientCatalogRoute) -> Unit)? = null,
    val scrollbar: @Composable BoxScope.(LazyGridState) -> Unit = {},
)

@Composable
internal fun PeopleLibrary.Lists(
    id: Long, viewer: Long?, navigation: PeopleNavigation, back: (() -> Unit)?,
) {
    PeopleResult({ source.marks(id) }, back) { marks ->
        PeopleRow(back) {
            if (marks.isEmpty()) Text(uiText(R.string.people_anime_lists_empty))
            else CommunityCaption(uiText(R.string.people_anime_total, marks.size))
        }
        if (marks.isNotEmpty()) Column(Modifier.fillMaxWidth().navigationVerticalScroll(rememberScrollState())) {
            for (list in UserAnimeListMark.displayOrder + listOf(null)) {
                val title = list?.localizedTitle() ?: cardFavoritesLabel()
                val ids = remember(marks, list) {
                    marks.titleIds(list)
                }
                DialogMenuRow(
                    list?.visual(isLightAppearance())?.icon ?: Icons.Default.Favorite, title,
                    badge = ids.size.toString(), enabled = ids.isNotEmpty(),
                ) {
                    val page = PeopleRoute.Titles(title, ids, id, list)
                    navigation.openList(viewer, page, checkNotNull(openLibrary), checkNotNull(openList))
                }
            }
        }
    }
}

@Composable
internal fun PeopleLibrary.Titles(page: PeopleRoute.Titles) {
    val grid = page.grid(source)
    val feed = grid.feed
    if (feed.loading) LaunchedEffect(feed) { feed.load() }
    val rows = feed.rows
    val returnId = remember(grid) { grid.lastOpenedAnime }
    val focus = rememberShelfGridFocus(grid.scroll, rows, returnId)
    ShelfOverlay(Modifier.fillMaxSize(), header = {
        val inset = shelfHorizontalPadding(currentWindowSizeDp().width)
        Box(Modifier.fillMaxWidth().padding(horizontal = inset).padding(bottom = YummySpacing.sm)) {
            CommunityCaption(uiText(R.string.people_anime_list_count, page.title, page.ids.size))
        }
    }) {
        Box(Modifier.fillMaxSize()) {
            ShelfGrid(grid.scroll, Modifier.fillMaxSize()) { _, posterWidth ->
                clientPosters(rows, posterWidth, input = { index, _ ->
                    Modifier.focusRequester(focus.requester(index))
                        .onFocusChanged { if (it.isFocused) focus.clearPending() }
                }) { _, anime ->
                    grid.lastOpenedAnime = anime.id
                    onAnime(anime.id)
                }
                if (feed.nextOffset != null || rows.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    when {
                        feed.loading -> LoadingIndicator()
                        feed.failed -> PeopleRetry { feed.loading = true }
                        feed.nextOffset != null -> CenteredListAction(
                            uiText(R.string.people_more), { feed.loading = true },
                        )
                        else -> Text(uiText(R.string.people_anime_unavailable))
                    }
                }
            }
            scrollbar(grid.scroll)
        }
    }
}

internal fun PublicTitleLists.peopleTitles(ids: List<Long>) = CommunityFeed(Anime::id) { offset ->
    val batch = ids.subList(offset, minOf(ids.size, offset + SitePageSize))
    if (batch.isEmpty()) return@CommunityFeed CommunityBatch(emptyList(), null)
    CommunityBatch(titles(batch), (offset + batch.size).takeIf { it < ids.size })
}

private fun Map<Long, UserAnimeMark>.titleIds(list: UserAnimeListMark?): List<Long> =
    filterValues { if (list == null) it.isFavorite else it.list == list }.keys.toList()

@Composable
internal fun PeopleLibrary.RestoreTitles(owner: Long, list: UserAnimeListMark?, title: String) {
    PeopleResult({ source.marks(owner) }) { marks ->
        Titles(remember(owner, list, marks, title) { PeopleRoute.Titles(title, marks.titleIds(list), owner, list) })
    }
}
