package me.yummydroid.app

import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.ui.APP_LAYER_STACK_LIMIT

data class AnimeOpenTarget(
    val animeId: Long,
    val animeAlias: String? = null,
    val savedTitle: OfflineTitle? = null,
)

/** A saved selection must still belong to the viewer's inventory and the visible list. */
fun NavigationEntry.canOpenSavedTitle(
    requested: OfflineTitle, current: OfflineTitle?, catalog: ClientCatalogView? = null,
): Boolean = route == AppRoute.Home && current === requested && when (homeSection) {
    BrowseSection.Downloads -> true
    BrowseSection.Catalog -> catalog?.showsSavedTitle(requested.anime.id) == true
    else -> false
}

// A title is reusable only for the viewer, language and mode that loaded it.
// Scroll position and the return destination belong to a visit, not to the cache.
class ClientTitleCache<T : Any>(private val context: () -> ContentContext) {
    private val entries = LinkedHashMap<Long, T>(8, .75f, true)
    private var owner: ContentContext? = null

    fun open(target: AnimeOpenTarget, reload: Boolean = false): T? {
        if (target.savedTitle != null || target.animeAlias != null) return null
        if (reload) {
            remove(target.animeId)
            return null
        }
        return get(target.animeId)
    }

    operator fun get(id: Long): T? = if (owner == context()) entries[id] else null

    fun save(id: Long, source: ContentContext, value: T) {
        if (id <= 0L || source != context()) return
        if (owner != source) clear()
        owner = source
        entries[id] = value
        if (entries.size > APP_LAYER_STACK_LIMIT) entries.remove(entries.keys.first())
    }

    fun remove(id: Long) { entries.remove(id) }

    fun clear() {
        owner = null
        entries.clear()
    }
}
