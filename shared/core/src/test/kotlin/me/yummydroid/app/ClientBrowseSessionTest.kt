package me.yummydroid.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.ClientSearchPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ClientBrowseSessionTest {
    private class Fixture(scope: CoroutineScope) {
        val storage = object : ClientSearchPreferences() {
            private val data = mutableMapOf<String, String?>()
            override fun readString(key: String) = data[key]
            override fun writeString(key: String, value: String?) { data[key] = value }
        }
        var state = ClientBrowseState()
        var owner = SearchOwner(null, 1)
        var home = true
        var offline = false
        var notices = 0
        var recents = RecentQueries()
        val requests = mutableListOf<String>()
        val actions = ClientBrowseSession(
            scope, storage, { BrowseLocation(state, home, owner, offline) },
            showHistory = { fields, _ -> state = state.copy(history = fields) },
            showCatalog = { fields, _ ->
                state = state.copy(section = BrowseSection.Catalog, catalog = fields)
                home = true
            },
            requestCatalog = { requests += it },
            cancelCatalogSearch = {},
            showOffline = { notices++ },
            updateRecents = { source, edit -> if (owner == source) recents = edit(recents) },
        )

        fun select(section: BrowseSection) {
            actions.select(section) { state = state.copy(section = it) }
        }
    }

    @Test
    fun criteriaStayWithTheirSectionAndDetailsStartANewCatalogSearch() = runBlocking {
        val fixture = Fixture(this)
        with(fixture) {
            actions.search("Лес", submit = true)
            select(BrowseSection.History)
            actions.search("я", submit = true)
            actions.filters(BrowseFilters(unfinishedOnly = true))
            assertEquals("Лес", state.catalog.query)
            assertEquals("я", state.history.query)
            assertTrue(storage.readFilters(null, catalog = false).unfinishedOnly)
            home = false
            actions.filters(BrowseFilters(fromYear = 2025))
            assertEquals(BrowseSection.Catalog, state.section)
            assertEquals("", state.catalog.query)
            assertEquals(2025, state.catalog.filters.fromYear)
            assertEquals("я", state.history.query)
            assertEquals(listOf("Лес", ""), requests)
        }
    }

    @Test
    fun rejectedSearchCannotEnterRecentsAndOfflineSelectsDownloads() = runBlocking {
        with(Fixture(this)) {
            actions.search("X", submit = true)
            offline = true
            actions.search("Лес", submit = true)
            select(BrowseSection.Schedule)
            assertEquals(BrowseSection.Downloads, state.section)
            assertEquals(1, notices)
            assertEquals(RecentQueries(), recents)
            assertTrue(requests.isEmpty())
        }
    }

    @Test
    fun changingSessionDuringAnEditDoesNotPublishToTheNewOwner() {
        lateinit var fixture: Fixture
        runBlocking {
            fixture = Fixture(this)
            with(fixture) {
                actions.search("Лес", submit = true)
                actions.editRecent("Океан", catalog = false, restoreAt = 0)
                owner = SearchOwner(7, 2)
                actions.restoreRecents(owner)
                actions.search("Ветер", submit = true)
            }
        }
        assertEquals(RecentQueries(listOf("Ветер")), fixture.recents)
        assertEquals(listOf("Лес"), fixture.storage.read())
        assertEquals(listOf("Океан"), fixture.storage.read(null, catalog = false))
    }
}
