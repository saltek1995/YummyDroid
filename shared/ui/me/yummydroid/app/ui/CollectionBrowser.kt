package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.data.ViewedCollection
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.CollectionDraft
import me.yummydroid.app.data.CollectionEntry
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.RepositoryContent

internal const val COLLECTION_PAGE_SIZE = 24

internal data class CollectionFeedScope(val ownerId: Long?, val animeId: Long?)

// The personal tab takes precedence over the title filter without losing it on return.
internal suspend fun loadCollectionsPage(
    scope: CollectionFeedScope,
    offset: Int,
    limit: Int,
    byOwner: suspend (Long, Int, Int) -> RepositoryContent<List<AnimeCollectionSummary>>,
    byAnime: suspend (Long, Int, Int) -> List<AnimeCollectionSummary>,
    all: suspend (Int, Int) -> List<AnimeCollectionSummary>,
): RepositoryContent<List<AnimeCollectionSummary>> {
    val (ownerId, animeId) = scope
    if (ownerId != null) return byOwner(ownerId, offset, limit)
    val rows = if (animeId != null) byAnime(animeId, offset, limit) else all(offset, limit)
    // Hidden rows still occupy positions in the server response.
    return RepositoryContent(
        rows.filter { it.isPublic != false },
        page = AnimePageCursor(offset + rows.size, rows.size >= limit),
    )
}

internal fun List<AnimeCollectionSummary>.matchingCollections(query: String): List<AnimeCollectionSummary> {
    val term = query.trim()
    if (term.isEmpty()) return this
    return filter {
        it.title.contains(term, ignoreCase = true) || it.ownerName.contains(term, ignoreCase = true) ||
            it.description.contains(term, ignoreCase = true)
    }
}

internal fun newCollectionDraft(
    language: ContentLanguage, animeId: Long?, adding: CollectionEntry? = null,
): CollectionDraft {
    val draft = CollectionDraft(
        language = language,
        entries = listOfNotNull(animeId?.takeIf { it > 0 }?.let { CollectionEntry(it, "#$it") }),
    )
    return if (adding == null) draft else draft.withEntry(adding)
}

internal data class CollectionPage<T>(
    val items: List<T> = emptyList(),
    val paging: PagingUiState = PagingUiState(isLoadingMore = true),
) {
    fun requestMore(): CollectionPage<T> =
        if (paging.canLoadMore) copy(paging = paging.copy(isLoadingMore = true, error = null)) else this

    suspend fun load(
        errorMessage: String,
        id: (T) -> Long,
        loadPage: suspend (offset: Int, limit: Int) -> RepositoryContent<List<T>>,
    ): CollectionPage<T> {
        val offset = paging.nextOffset ?: 0
        val incoming = try {
            loadPage(offset, COLLECTION_PAGE_SIZE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return copy(paging = paging.copy(isLoadingMore = false, error = errorMessage))
        }
        val merged = (items + incoming.value.filter { id(it) > 0 }).distinctBy(id)
        val next = incoming.page?.nextOffset ?: (offset + incoming.value.size)
        val more = incoming.page?.canLoadMore ?: (incoming.value.size >= COLLECTION_PAGE_SIZE)
        return CollectionPage(
            items = merged,
            paging = PagingUiState(
                // A filtered server page may be empty even when the cursor advanced.
                nextOffset = next,
                canLoadMore = more && next > offset && (incoming.value.isEmpty() || merged.size > items.size),
            ),
        )
    }
}

// A server page can be completely hidden. Its raw cursor still belongs to this list.
internal class ClientCollectionFeed(
    private val request: suspend (Int, Int) -> RepositoryContent<List<AnimeCollectionSummary>>,
) {
    var page by mutableStateOf(CollectionPage<AnimeCollectionSummary>())
        private set
    val rows get() = page.items
    val nextOffset get() = if (page.paging.canLoadMore) page.paging.nextOffset ?: 0 else null
    val loading get() = page.paging.isLoadingMore
    val failed get() = page.paging.error != null

    fun requestMore() {
        page = page.requestMore()
    }

    suspend fun load(error: String = "") {
        if (nextOffset == null) return
        val current = page
        page = withContext(Dispatchers.IO) { current.load(error, AnimeCollectionSummary::id, request) }
    }

    fun voted(summary: AnimeCollectionSummary) {
        page = page.copy(items = rows.map {
            if (it.id == summary.id) it.copy(likes = summary.likes, dislikes = summary.dislikes) else it
        })
    }
}

internal class ClientSelectedCollection(val id: Long, val onCount: (Int) -> Unit = {}) {
    val scroll = LazyGridState()
    var current by mutableStateOf<ViewedCollection?>(null)
        private set
    var lastOpenedAnime: Long? = null

    fun update(viewed: ViewedCollection?) {
        current = viewed
        viewed?.summary?.animeCount?.let(onCount)
    }
}

internal data class CollectionListSnapshot(
    val query: String?,
    val loadedPages: Int,
    val index: Int,
    val offset: Int,
    val lastOpened: Long?,
    val selection: Long?,
)

internal class ClientCollectionListState {
    val scroll = LazyGridState()
    val pickerScroll = LazyListState()
    var selected by mutableStateOf<ClientSelectedCollection?>(null)
    var lastOpened: Long? = null
        private set
    var revision by mutableIntStateOf(0)
        private set
    val searchField = ListSearch {
        lastOpened = null
        scroll.requestScrollToItem(0)
        pickerScroll.requestScrollToItem(0)
    }
    val query get() = searchField.query
    var feed by mutableStateOf<ClientCollectionFeed?>(null)
        private set
    var loadedPages = 0
        private set
    private val detailCounts = mutableStateMapOf<Long, Int>()

    fun open(id: Long) {
        lastOpened = id
        selected = ClientSelectedCollection(id) { count ->
            if (selected?.id == id) detailCounts[id] = count
        }
    }

    fun countFor(item: AnimeCollectionSummary): Int? = detailCounts[item.id] ?: item.animeCount

    fun invalidate() {
        detailCounts.clear()
        feed = null
        revision++
    }

    fun snapshot() = CollectionListSnapshot(
        query.takeIf { searchField.visible }, loadedPages,
        scroll.firstVisibleItemIndex, scroll.firstVisibleItemScrollOffset, lastOpened, selected?.id,
    )

    fun restore(snapshot: CollectionListSnapshot) {
        if (snapshot.query != null) {
            if (snapshot.query.isEmpty()) searchField.toggle() else search(snapshot.query)
        }
        loadedPages = snapshot.loadedPages
        scroll.requestScrollToItem(snapshot.index, snapshot.offset)
        lastOpened = snapshot.lastOpened
        if (snapshot.selection != null) open(snapshot.selection)
    }

    fun toggleFilter() {
        lastOpened = null
        searchField.toggle()
    }

    fun search(value: String) = searchField.search(value)

    suspend fun load(next: ClientCollectionFeed, error: String = "") {
        val refreshing = feed !== next
        // After a write, restore only the pages already requested, including fully filtered pages.
        val count = if (refreshing) loadedPages.coerceAtLeast(1) else 1
        if (refreshing) feed = null
        var loaded = 0
        while (loaded < count && next.nextOffset != null) {
            next.load(error)
            if (next.failed) break
            loaded++
        }
        loadedPages = if (refreshing) loaded else loadedPages + loaded
        feed = next
    }
}

internal class ClientCollectionsState(
    val animeId: Long? = null,
    val ownerId: Long? = null,
    val publicCollections: ClientCollectionListState = ClientCollectionListState(),
) {
    var personalCollections by mutableStateOf<ClientCollectionListState?>(null)
        private set
    private var personalOwner by mutableStateOf<Long?>(null)
    var mine by mutableStateOf(false)
        private set
    val collections get() = if (mine) checkNotNull(personalCollections) else publicCollections

    fun showMine(owner: Long, enabled: Boolean) {
        if (personalOwner != owner) {
            personalOwner = owner
            personalCollections = ClientCollectionListState()
        }
        mine = enabled
    }

    fun hasForeignCollections(viewer: Long?): Boolean = personalOwner != null && personalOwner != viewer

    fun bindCollectionViewer(viewer: Long?) {
        if (hasForeignCollections(viewer)) {
            mine = false
            personalCollections = null
            personalOwner = null
        }
    }

    fun voted(summary: AnimeCollectionSummary) {
        publicCollections.feed?.voted(summary)
        personalCollections?.feed?.voted(summary)
    }

    fun invalidateCollections() {
        publicCollections.invalidate()
        personalCollections?.invalidate()
    }
}
