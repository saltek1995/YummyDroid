package me.yummydroid.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.normalized
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ClientSearchPreferences
import me.yummydroid.app.data.editedSearchHistory
import me.yummydroid.app.data.isValidCatalogQuery

fun ClientSearchPreferences.persistCatalogFilters(
    viewer: Long?,
    filters: BrowseFilters,
    settings: AppSettings,
    saveSettings: (AppSettings) -> Unit,
): AppSettings {
    if (viewer != null) {
        saveFilters(viewer, filters)
        return settings
    }
    return settings.copy(savedBrowseFilters = filters).normalized().also(saveSettings)
}

data class SearchOwner(val id: Long?, val revision: Long)

data class BrowseCriteria(val query: String = "", val filters: BrowseFilters = BrowseFilters())

data class ClientBrowseState(
    val section: BrowseSection = BrowseSection.Catalog,
    val catalog: BrowseCriteria = BrowseCriteria(),
    val history: BrowseCriteria = BrowseCriteria(),
) {
    fun inHistory(atHome: Boolean) = atHome && section == BrowseSection.History

    fun controls(atHome: Boolean, recent: RecentQueries): BrowseControls =
        if (inHistory(atHome)) BrowseControls(history, recent.history, history = true)
        else BrowseControls(catalog, recent.catalog, history = false)

    fun select(next: BrowseSection, offline: Boolean = false) =
        copy(section = next.effectiveHomeSection(offline))

    fun restore(
        preferences: ClientSearchPreferences,
        viewer: Long?,
        guestFilters: BrowseFilters,
    ) = ClientBrowseState(
        section = section,
        catalog = BrowseCriteria(filters = preferences.restoreCatalogFilters(viewer, guestFilters)),
        history = BrowseCriteria(filters = preferences.readFilters(viewer, catalog = false)),
    )
}

data class BrowseControls(val criteria: BrowseCriteria, val suggestions: List<String>, val history: Boolean) {
    val searching get() = criteria.query.isNotBlank()
}

data class BrowseLocation(
    val state: ClientBrowseState,
    val atHome: Boolean,
    val owner: SearchOwner?,
    val offline: Boolean = false,
) {
    val inHistory get() = state.inHistory(atHome)
}

data class RecentQueries(val catalog: List<String> = emptyList(), val history: List<String> = emptyList())

/** All entry points (typing, IME, recent queries, filters, Back) use this session. */
class ClientBrowseSession(
    private val scope: CoroutineScope,
    private val storage: ClientSearchPreferences,
    private val location: () -> BrowseLocation,
    private val showHistory: (BrowseCriteria, filtersChanged: Boolean) -> Unit,
    private val showCatalog: (BrowseCriteria, filtersChanged: Boolean) -> Unit,
    private val requestCatalog: (String) -> Unit,
    private val cancelCatalogSearch: () -> Unit,
    private val showOffline: () -> Unit,
    private val updateRecents: (SearchOwner, (RecentQueries) -> RecentQueries) -> Unit,
) {
    private val operations = SerialStateOperationCoordinator()
    private var debounce: Job? = null

    fun select(section: BrowseSection, enter: (BrowseSection) -> Unit) {
        val current = location()
        enter(current.state.select(section, current.offline).section)
    }

    fun search(query: String, submit: Boolean) {
        val current = location()
        if (current.inHistory) {
            showHistory(current.state.history.copy(query = query), false)
        } else {
            if (current.offline) return showOffline()
            if (!isValidCatalogQuery(query)) return
            searchCatalog(current, query, submit)
        }
        if (submit && query.isNotBlank() && current.owner != null && location().owner == current.owner) {
            editRecent(query, catalog = !current.inHistory, restoreAt = 0)
        }
    }

    private fun searchCatalog(current: BrowseLocation, query: String, submit: Boolean) {
        cancelSearch()
        val criteria = current.state.catalog.copy(query = query)
        showCatalog(criteria, false)
        if (submit || query.isEmpty()) {
            requestCatalog(query)
            return
        }
        debounce = scope.launch {
            delay(350)
            val latest = location()
            if (latest.owner == current.owner && latest.state.catalog == criteria && !latest.offline) {
                requestCatalog(query)
            }
        }
    }

    fun filters(filters: BrowseFilters, reset: Boolean = false) {
        val current = location()
        if (current.inHistory) {
            storage.saveFilters(current.owner?.id, filters, catalog = false)
            showHistory(current.state.history.copy(filters = filters), true)
            return
        }
        if (current.offline && !reset) return showOffline()
        cancelSearch()
        val criteria = BrowseCriteria(if (current.atHome) current.state.catalog.query else "", filters)
        showCatalog(criteria, true)
        requestCatalog(criteria.query)
    }

    fun cancelSearch() {
        debounce?.cancel()
        debounce = null
        cancelCatalogSearch()
    }

    fun restoreRecents(owner: SearchOwner) {
        operations.launch(scope) { lease ->
            val saved = withContext(Dispatchers.IO) {
                RecentQueries(storage.read(owner.id), storage.read(owner.id, catalog = false))
            }
            if (lease.isCurrent && location().owner == owner) updateRecents(owner) { saved }
        }
    }

    fun editRecent(query: String, catalog: Boolean, restoreAt: Int?) {
        val owner = location().owner ?: return
        updateRecents(owner) { current ->
            if (catalog) current.copy(catalog = current.catalog.editedSearchHistory(query, true, restoreAt))
            else current.copy(history = current.history.editedSearchHistory(query, false, restoreAt))
        }
        operations.launch(scope) { lease ->
            // A pending initial read can be superseded by this edit. Recover both lists, in order.
            val saved = withContext(Dispatchers.IO) {
                val edited = storage.edit(query, owner.id, catalog, restoreAt)
                if (catalog) RecentQueries(edited, storage.read(owner.id, catalog = false))
                else RecentQueries(storage.read(owner.id), edited)
            }
            if (lease.isCurrent && location().owner == owner) updateRecents(owner) { saved }
        }
    }
}
