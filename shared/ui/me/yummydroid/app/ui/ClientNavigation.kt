package me.yummydroid.app.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.UserAnimeListMark

internal interface CatalogModals {
    val profileDialogOpen: Boolean
    val profileVisit: String
    val profileEntry: ProfileArea?
    fun closeAllDialogs()
    fun showProfile(area: ProfileArea?, visit: String? = null)
}

// Only route metadata is saved. Viewport objects and live repository sessions
// follow the lifetime of their page and are discarded with it.
internal interface CatalogPageSession {
    fun onRevisit(removed: List<CatalogPageSession>)
    fun onLeave()
}

// A child page can replace the composition on the same layer. Keep its parent's
// loaded feed, selection and scroll state until the parent itself leaves the stack.
internal class CatalogCommunitySession {
    private var browser: ReadingBrowserState? = null
    private var videos: BloggerState? = null

    fun reading(restored: ReadingBrowserState? = null): ReadingBrowserState =
        browser ?: (restored ?: ReadingBrowserState()).also { browser = it }

    fun bloggers(create: () -> BloggerState): BloggerState =
        videos ?: create().also { videos = it }
}

@Stable
internal class CatalogNavigation(
    private val modal: CatalogModals? = null,
    entries: List<CatalogEntry> = emptyList(),
    private val titleVisits: () -> Map<Long, List<Int>> = { emptyMap() },
) {
    var stack by mutableStateOf(entries)
        private set
    var owner: AppScreenKey? = AppScreenKey.Home
    var backHandler: (() -> Unit)? = null
    internal val visits get() = titleVisits()
    private fun visit(id: Long?): Int = id?.let { visits[it]?.lastOrNull() } ?: 0

    fun pageFor(layer: AppScreenKey?): CatalogEntry? {
        return layer?.let { stack.currentPage(it, visit(it.ownerId())) }
    }

    // A previous visit to the same title can sit below an unrelated page.
    // Only the top entry is interactive. Inactive layers still render pageFor.
    fun activePageFor(layer: AppScreenKey?): CatalogEntry? =
        pageFor(layer)?.takeIf { it === stack.lastOrNull() }

    // Keep the list payload in memory only. Saved navigation contains just owner and list type.
    private val suspended = mutableMapOf<CatalogEntry, CatalogEntry>()
    private val sessions = mutableMapOf<CatalogEntry, CatalogPageSession>()
    fun session(entry: CatalogEntry?) = entry?.let { sessions[it.copy(showingOwner = false)] }

    private val titlePages = mutableMapOf<CatalogEntry, PeopleRoute.Titles>()
    private val selections = mutableMapOf<CatalogEntry, SiteSelectionSession>()
    fun selection(entry: CatalogEntry): SiteSelectionSession =
        selections.getOrPut(entry) { SiteSelectionSession(entry.target) }

    private val feedPages = mutableMapOf<CatalogEntry, PersonalFeedSession>()

    fun feedSession(entry: CatalogEntry, create: () -> PersonalFeedSession): PersonalFeedSession =
        feedPages.getOrPut(entry, create)

    private val communityPages = mutableMapOf<CatalogEntry, CatalogCommunitySession>()

    fun communitySession(entry: CatalogEntry): CatalogCommunitySession =
        communityPages.getOrPut(entry) { CatalogCommunitySession() }

    fun openUserList(ownerId: Long, titles: PeopleRoute.Titles) {
        open(ClientCatalogRoute.userTitles(ownerId, titles.list), titles = titles)
    }

    fun userList(entry: CatalogEntry) = titlePages[entry]

    private fun replaceStack(entries: List<CatalogEntry>) {
        stack = entries
        suspended.keys.retainAll(entries.toSet())
        sessions.keys.removeAll { page -> entries.none { it.matches(page) } }
        titlePages.keys.removeAll { page -> entries.none { it.matches(page) } }
        selections.entries.removeAll { (page, session) ->
            val expired = entries.none { it.matches(page) }
            if (expired) session.cancel()
            expired
        }
        feedPages.keys.removeAll { page -> entries.none { it.matches(page) } }
        communityPages.keys.removeAll { page -> entries.none { it.matches(page) } }
    }

    fun open(
        target: CatalogTarget, id: Long? = null, origin: CatalogOrigin = CatalogOrigin.Parent,
        userList: UserAnimeListMark? = null,
        session: CatalogPageSession? = null,
    ): Boolean = open(CatalogEntry(owner.ownerId(), target, id, origin, userList = userList), session, null)

    fun open(
        route: ClientCatalogRoute,
        origin: CatalogOrigin = CatalogOrigin.Parent,
        session: CatalogPageSession? = null,
        titles: PeopleRoute.Titles? = null,
    ): Boolean = open(route.entry(owner.ownerId(), origin), session, titles)

    fun open(
        request: CatalogEntry,
        session: CatalogPageSession? = null,
        titles: PeopleRoute.Titles? = null,
    ): Boolean {
        if (owner == AppScreenKey.Player) return false
        val origin = request.origin
        val parent = if (origin == CatalogOrigin.User && modal?.profileDialogOpen == false) CatalogOrigin.Parent else origin
        val page = request.copy(ownerVisit = visit(request.owner))
        val entry = if (modal == null) page else page.copy(
            origin = parent,
            sourceArea = modal.profileEntry.takeIf { parent == CatalogOrigin.User },
            sourceVisit = modal.profileVisit.takeIf { parent == CatalogOrigin.User || parent == CatalogOrigin.Profile },
        )
        modal?.closeAllDialogs()
        // Returning through the menu cannot add another copy of the same destination.
        val next = stack.openClientPage(entry, route = { it }) { resume(it) }
        val existing = stack.getOrNull(next.lastIndex)?.takeIf { it.matches(entry) }
        val removed = if (existing == null) emptyList() else stack.drop(next.size).mapNotNull(::session)
        replaceStack(next)
        if (titles != null) titlePages.putIfAbsent(next.last(), titles)
        if (existing != null) {
            this.session(existing)?.onRevisit(removed)
            return false
        }
        if (session != null) sessions[entry] = session
        return true
    }

    private fun resume(entry: CatalogEntry) = when {
        !entry.showingOwner -> entry
        else -> suspended[entry] ?: entry.copy(showingOwner = false)
    }

    fun isCurrent(entry: CatalogEntry): Boolean =
        entry === stack.lastOrNull() && entry.ownerVisit == visit(entry.owner)

    // A title already owns this layer. Suspend its page until Back instead of
    // pushing a second copy of the title or discarding unrelated parent lists.
    fun showOwner(entry: CatalogEntry?, titleId: Long): Boolean {
        if (entry?.owner != titleId || !isCurrent(entry) || entry.showingOwner) return false
        val hidden = entry.copy(showingOwner = true)
        suspended[hidden] = entry
        replaceStack(stack.dropLast(1) + hidden)
        return true
    }

    fun restoreSource(title: AppScreenKey.Details): Boolean {
        val entry = stack.lastOrNull() ?: return false
        if (!entry.showingOwner || entry.owner != title.animeId || !isCurrent(entry)) return false
        replaceStack(stack.dropLast(1) + resume(entry))
        return true
    }

    fun openMenuItem(item: SiteMenuAction): Boolean {
        val target = item.catalogTarget ?: return false
        open(target, origin = CatalogOrigin.Menu)
        return true
    }

    fun close(entry: CatalogEntry, returnToMenu: (SiteMenuAction) -> Unit) {
        if (!isCurrent(entry)) return
        val leaving = session(entry)
        replaceStack(stack.dropLast(1))
        leaving?.onLeave()
        when (entry.origin) {
            CatalogOrigin.Profile, CatalogOrigin.User ->
                modal?.showProfile(entry.sourceArea, entry.sourceVisit)
            CatalogOrigin.Menu -> entry.menu?.let(returnToMenu)
            CatalogOrigin.Parent -> Unit
        }
    }

    fun leavePrimary(entry: CatalogEntry, back: () -> Unit, select: (BrowseSection) -> Unit) {
        if (entry.primarySection == null || !isCurrent(entry)) return
        close(entry) {}
        // A catalog opened by a title always returns to it, including when a
        // Home-owned page (e.g. the library) is immediately below the catalog.
        if (entry.primarySection == BrowseSection.Catalog || stack.lastOrNull()?.owner != null) back()
        else entry.returnSection?.let(select)
    }

    fun keepLayers(keys: List<AppScreenKey>) {
        // A primary tab may temporarily unmount the title that opened the feed.
        val covered = stack.indexOfLast { it.primarySection != null }
        val owners = keys.filterNot { it == AppScreenKey.Player }.mapTo(mutableSetOf()) { it.ownerId() }
        val retained = visits
        replaceStack(stack.filterIndexed { index, entry ->
            val branch = entry.owner?.let { retained[it] }
            index < covered || entry.owner in owners && (branch == null || entry.ownerVisit in branch)
        })
    }

    fun reset() {
        replaceStack(emptyList())
        modal?.closeAllDialogs()
    }
}

// A revisit also consumes the action, even though open returns false when no page was added.
internal inline fun CatalogNavigation?.openOrDialog(
    route: ClientCatalogRoute?, origin: CatalogOrigin, dialog: () -> Unit,
) {
    if (this != null && route != null) open(route, origin) else dialog()
}

internal val LocalCatalogNavigation = compositionLocalOf<CatalogNavigation?> { null }
