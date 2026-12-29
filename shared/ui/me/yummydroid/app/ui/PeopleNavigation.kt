package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import me.yummydroid.app.data.FriendList
import me.yummydroid.app.data.PeoplePage
import me.yummydroid.app.data.PublicTitleLists
import me.yummydroid.app.data.UserAnimeListMark

// The public directory must open search even for a signed-in viewer.
internal fun ProfileArea.initialUser(viewer: Long?): Long? = when (this) {
    ProfileArea.Me -> checkNotNull(viewer)
    ProfileArea.People, ProfileArea.Friends -> null
    else -> error("Expected a people route, got $this")
}

internal sealed interface PeopleRoute {
    sealed class Directory(val scroll: LazyListState) : PeopleRoute {
        var page by mutableStateOf<PeoplePage?>(null)
        var selectedId: Long? = null

        fun reset() {
            page = null
            selectedId = null
            // Do not invalidate the lazy layout unnecessarily as the keyboard changes the dialog height.
            if (scroll.firstVisibleItemIndex != 0 || scroll.firstVisibleItemScrollOffset != 0) {
                scroll.requestScrollToItem(0)
            }
        }
    }

    class Friends(val ownerId: Long, val name: String? = null, scroll: LazyListState = LazyListState()) :
        Directory(scroll) {
        var list by mutableStateOf(FriendList.Friends)
        private var session: Any? = null

        fun bind(sessionKey: Any, viewer: Long?) {
            // A reattached host reloads its contacts but keeps the original scroll anchor.
            if (session != null && session !== sessionKey) page = null
            if (viewer != ownerId && list != FriendList.Friends) {
                reset()
                list = FriendList.Friends
            }
            session = sessionKey
        }
    }

    class Search(scroll: LazyListState = LazyListState()) : Directory(scroll) {
        var nickname by mutableStateOf("")
    }

    class Profile(val id: Long, var preferLists: Boolean = false) : PeopleRoute
    class Stats(val id: Long) : PeopleRoute
    class Lists(val id: Long, var selectedIndex: Int = -1) : PeopleRoute {
        val entries = UserAnimeListMark.displayOrder + listOf(null)
    }

    class Titles(
        val title: String, val ids: List<Long>,
        val owner: Long? = null, val list: UserAnimeListMark? = null,
    ) {
        // Keep loaded pages and the scroll anchor while the title occupies the window.
        private var results: Grid? = null
        fun grid(source: PublicTitleLists) =
            results?.takeIf { it.source.sameSession(source) } ?: Grid(source, ids).also { results = it }

        class Grid(val source: PublicTitleLists, ids: List<Long>) {
            val feed = source.peopleTitles(ids)
            val scroll = LazyGridState()
            var lastOpenedAnime: Long? = null
        }
    }
}

internal class PeopleNavigation private constructor(private val stack: SnapshotStateList<PeopleRoute>) {
    constructor(viewer: Long?, initialUserId: Long?) : this(mutableStateListOf<PeopleRoute>(
        when {
            initialUserId != null -> PeopleRoute.Profile(initialUserId)
            viewer != null -> PeopleRoute.Friends(viewer)
            else -> PeopleRoute.Search()
        },
    ))

    val page get() = stack.last()
    val hasParent get() = stack.size > 1
    val profileBelowStats: PeopleRoute.Profile?
        get() = if (page is PeopleRoute.Stats) stack.getOrNull(stack.lastIndex - 1) as? PeopleRoute.Profile else null

    fun open(route: PeopleRoute) {
        if (route is PeopleRoute.Profile) (page as? PeopleRoute.Directory)?.selectedId = route.id
        (page as? PeopleRoute.Profile)?.preferLists = route is PeopleRoute.Lists
        stack += route
    }

    fun openList(
        viewer: Long?, titles: PeopleRoute.Titles,
        openLibrary: (ClientCatalogRoute) -> Unit, openPublic: (Long, PeopleRoute.Titles) -> Unit,
    ) {
        val picker = page as? PeopleRoute.Lists ?: return
        if (picker.id != titles.owner) return
        picker.selectedIndex = picker.entries.indexOf(titles.list)
        val route = ClientCatalogRoute.profileLibrary(viewer, picker.id, titles.list)
        if (route == null) openPublic(picker.id, titles) else openLibrary(route)
    }

    fun back(onDismiss: () -> Unit) {
        if (hasParent) stack.removeAt(stack.lastIndex) else onDismiss()
    }

    fun invalidateFriends() {
        stack.filterIsInstance<PeopleRoute.Friends>().forEach { it.reset() }
    }

    companion object {
        // Save just the path and scroll anchors. Never persist profile, contact or list payloads.
        val PathSaver = listSaver<PeopleNavigation, Any>(
            save = { navigation ->
                buildList {
                    for (route in navigation.stack) when (route) {
                        is PeopleRoute.Profile -> {
                            add(route.id)
                            add(route.preferLists)
                        }
                        is PeopleRoute.Directory -> {
                            val friends = route as? PeopleRoute.Friends
                            add(0L)
                            add(friends?.ownerId ?: 0L)
                            add(friends?.name.orEmpty())
                            add((route as? PeopleRoute.Search)?.nickname.orEmpty())
                            add((friends?.list ?: FriendList.Friends).name)
                            add(route.selectedId ?: 0L)
                            add(route.scroll.firstVisibleItemIndex)
                            add(route.scroll.firstVisibleItemScrollOffset)
                        }
                        is PeopleRoute.Lists -> {
                            // Positive IDs denote profiles, zero a directory, negative IDs a list picker.
                            add(-route.id)
                            add(route.selectedIndex)
                        }
                        is PeopleRoute.Stats -> break
                    }
                }
            },
            restore = { saved ->
                val stack = mutableStateListOf<PeopleRoute>()
                val path = saved.listIterator()
                while (path.hasNext()) {
                    val id = path.next() as Long
                    if (id < 0) {
                        stack.add(PeopleRoute.Lists(-id, path.next() as Int))
                    } else if (id > 0) {
                        // Older saved paths only had a profile ID.
                        val preferLists = saved.getOrNull(path.nextIndex()) is Boolean && path.next() == true
                        stack.add(PeopleRoute.Profile(id, preferLists))
                    } else {
                        val owner = path.next() as Long
                        val name = (path.next() as String).ifBlank { null }
                        val search = path.next() as String
                        val filter = FriendList.valueOf(path.next() as String)
                        val selected = (path.next() as Long).takeIf { it > 0 }
                        val scroll = LazyListState(path.next() as Int, path.next() as Int)
                        val directory = if (owner > 0) PeopleRoute.Friends(owner, name, scroll).apply { list = filter }
                            else PeopleRoute.Search(scroll).apply { nickname = search }
                        directory.selectedId = selected
                        stack.add(directory)
                    }
                }
                stack.takeIf { it.isNotEmpty() }?.let { PeopleNavigation(it) }
            },
        )
    }
}
