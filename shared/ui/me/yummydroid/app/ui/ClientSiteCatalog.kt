package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import me.yummydroid.app.CatalogLoad
import me.yummydroid.app.LatestStateOperationCoordinator
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime

/** A shelf belongs to a mounted visit, not to the surface currently covering it. */
internal class SiteSelectionSession(val target: CatalogTarget) {
    init { require(target.selection != null) }

    var page by mutableStateOf<SiteTitlesPage?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var failedOffset: Int? = null
    private val request = LatestStateOperationCoordinator(serializeExecution = false) { loading = it }

    val refreshFocus = FocusRequester()
    var focusFirstTitle by mutableStateOf(true)
    var returningTitle by mutableStateOf<Long?>(null)

    fun toolbarTools(requestPage: (CatalogLoad) -> Unit): ShelfPageTools? = page?.let { result ->
        ShelfPageTools(
            action = ShelfPageAction(
                onClick = {
                    focusFirstTitle = false
                    returningTitle = null
                    requestPage(CatalogLoad.Refresh)
                },
                label = if (error != null) R.string.ui_retry else R.string.ui_refresh,
                focus = refreshFocus, busy = loading,
            ),
            focusOnEntry = result.titles.isEmpty(),
            count = result.titles.size.takeIf { result.nextOffset == null && it != target.selection?.maximum },
        )
    }

    fun cancel() = request.cancel()

    fun rate(id: Long, rating: Int?, average: Double?) {
        val current = page ?: return
        page = current.copy(titles = current.titles.map {
            if (it.id == id) it.copy(userRating = rating, rating = average) else it
        })
    }

    private fun requestOffset(action: CatalogLoad): Int? = when (action) {
        CatalogLoad.Enter -> if (page == null && error == null) 0 else null
        CatalogLoad.More -> page?.nextOffset?.takeIf { error == null }
        CatalogLoad.Refresh -> failedOffset ?: 0
    }

    fun load(
        scope: CoroutineScope,
        action: CatalogLoad,
        fetch: suspend (SiteMenuQuery) -> List<Anime>,
    ): Job? {
        if (request.isActive) return null
        val offset = requestOffset(action) ?: return null
        error = null
        return request.launchLatest(scope) { lease ->
            try {
                val result = target.loadSelectionPage(page?.titles.orEmpty(), offset, fetch)
                currentCoroutineContext().ensureActive()
                if (!lease.isCurrent) return@launchLatest
                page = result
                failedOffset = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (cause: Exception) {
                currentCoroutineContext().ensureActive()
                if (!lease.isCurrent) return@launchLatest
                error = cause.message?.takeIf { it.isNotBlank() } ?: "Не удалось загрузить данные."
                failedOffset = offset
            }
        }
    }
}

@Composable
internal fun ClientSiteCatalog(
    session: SiteSelectionSession,
    pageWidth: Dp,
    grid: LazyGridState,
    active: Boolean,
    request: (CatalogLoad) -> Unit,
    open: (Long) -> Unit,
) {
    val action = session.target
    val items = session.page?.titles
    val failed = session.error != null
    val onRefresh = { request(CatalogLoad.Refresh) }
    val error = uiText(when (action) {
        CatalogTarget.Announcements -> R.string.home_upcoming_failed
        else -> R.string.site_menu_load_failed
    })
    val empty = uiText(
        if (action == CatalogTarget.Announcements) R.string.ui_no_upcoming_releases_yet else R.string.ui_nothing_found,
    )
    session.SitePagingEffect(grid, active, items, request)
    ShelfOverlay(header = {
        if (failed && items != null) {
            InlineErrorMessage(
                error,
                Modifier.background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = shelfHorizontalPadding(pageWidth)),
            )
        }
    }) {
        val viewport = Modifier.fillMaxSize()
        when {
            items == null && failed -> BrowsePlaceholder(
                BrowsePlaceholderKind.Failure, error, uiText(R.string.ui_retry), onRefresh, viewport,
                actionModifier = Modifier.navigationEntryFocus(true),
            )
            items == null -> Box(viewport, contentAlignment = Alignment.Center) { LoadingIndicator() }
            items.isEmpty() -> BrowsePlaceholderContent(BrowsePlaceholderKind.Catalog, empty, viewport) {}
            else -> ShelfAnimeGrid(
                animes = items,
                grid = grid,
                modifier = viewport,
                onOpenAnime = { id ->
                    session.returningTitle = id
                    open(id)
                },
                focusId = session.returningTitle ?: items.first().id.takeIf { session.focusFirstTitle },
                onFocused = {
                    session.focusFirstTitle = false
                    session.returningTitle = null
                },
                onExitUp = { session.refreshFocus.requestFocusSafely() },
            )
        }
    }
}

@Composable
private fun SiteSelectionSession.SitePagingEffect(
    grid: LazyGridState, active: Boolean, items: List<Anime>?, request: (CatalogLoad) -> Unit,
) {
    val loadNext by rememberUpdatedState(request)
    if (!active || loading || error != null) return
    if (page?.nextOffset == null || items.isNullOrEmpty()) return
    LaunchedEffect(grid, items.size) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { it >= items.lastIndex - 2 }
        loadNext(CatalogLoad.More)
    }
}
