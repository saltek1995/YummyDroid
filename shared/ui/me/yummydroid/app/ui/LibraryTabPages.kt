package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.ContentContext
import me.yummydroid.app.data.Anime
import me.yummydroid.app.LibraryIndexUpdate
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.LibraryPage
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.LibraryTitles
import me.yummydroid.app.LoadState
import me.yummydroid.app.readyListOrEmpty

// Budget across all tabs, including paginated lists. Evict whole pages so a restored
// scroll position is never clamped to a partial list with the wrong next offset.
internal class LibraryTabPages(
    private val maxCards: Int = 1_000,
    private val context: ContentContext = ContentContext(),
    private val onIndex: LibraryIndexUpdate? = null,
) {
    private val pages = LinkedHashMap<LibrarySection, LibraryPage>(LibrarySection.entries.size, 0.75f, true)

    operator fun get(section: LibrarySection): LibraryPage? = pages[section]
    fun cached(selection: LibrarySelection): LibraryPage? =
        pages[selection.section] ?: snapshot?.page(selection)

    var snapshot: LibraryTitles? = null
        private set

    var cachedSections by mutableStateOf(emptySet<LibrarySection>())
        private set

    fun touch(section: LibrarySection) { pages[section] }

    suspend fun load(
        selection: LibrarySelection,
        previous: LibraryPage,
        replace: Boolean,
        fetch: suspend (BrowseFilters, Int, Int) -> RepositoryContent<List<Anime>>,
        offlineMessage: String,
        restoreThrough: Int,
        isCurrent: () -> Boolean = { true },
    ): LibraryPage {
        val section = selection.section
        val filters = checkNotNull(selection.settings.filters(section))
        // With an incomplete index the missing titles may belong to any tab.
        // Refresh the index first, then use a filtered request if it outgrew one page.
        val retryIndex = replace && snapshot?.partial == true
        val source = if (retryIndex) LibrarySelection() else selection
        val request = if (replace) LibraryPage() else previous
        val applyIndex = context.profileId?.takeUnless { context.offline }?.let {
            onIndex?.invoke(it, context.sessionRevision)
        }
        val next = request.loadNext(
            if (retryIndex) checkNotNull(LibrarySection.All.filters) else filters,
            fetch, offlineMessage, restoreThrough,
        )
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return previous
        if (!acceptPage(source, selection, next, replace, applyIndex)) return next
        if (selection == source) return next
        return cached(selection) ?: load(selection, LibraryPage(), false, fetch, offlineMessage, restoreThrough, isCurrent)
    }

    private fun acceptPage(
        source: LibrarySelection, selection: LibrarySelection, next: LibraryPage,
        replace: Boolean, applyIndex: ((Map<Long, UserAnimeMark>) -> Unit)?,
    ): Boolean {
        if (next.items is LoadState.Error || next.paging.error != null || next.offlineFallback) return false
        // The API includes the full index even when only one page of posters is requested.
        // Never reconstruct marks from visible cards or replay them on a cache hit.
        next.marks?.let { applyIndex?.invoke(it) }
        if (replace) clear()
        store(source.section, next)
        // Discard the default-order page before restoring a different sort.
        if (source != selection && source.settings.gridKey(selection.section) != selection.settings.gridKey(selection.section)) {
            clear(keepIndex = true)
        }
        return true
    }

    fun store(section: LibrarySection, page: LibraryPage) {
        pages.remove(section)
        if (page.offlineFallback || page.paging.error != null || page.items !is LoadState.Ready ||
            page.items.readyListOrEmpty().size > maxCards
        ) {
            cachedSections = pages.keys.toSet()
            return
        }
        if (page.snapshot != null) {
            clear()
            snapshot = page.snapshot
        }
        pages[section] = page
        while (pages.values.sumOf { it.items.readyListOrEmpty().size } > maxCards) {
            pages.remove(pages.keys.first())
        }
        cachedSections = pages.keys.toSet()
    }

    fun remove(section: LibrarySection) {
        snapshot = null
        pages.remove(section)
        cachedSections = pages.keys.toSet()
    }

    fun clear(keepIndex: Boolean = false) {
        if (!keepIndex) snapshot = null
        pages.clear()
        cachedSections = emptySet()
    }
}
