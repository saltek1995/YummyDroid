package me.yummydroid.app.ui

import me.yummydroid.app.data.SiteHistoryMode
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopHistoryBrowseTest {
    @get:Rule val temporary = TemporaryFolder()
    private val shelf by lazy { DesktopShelf(temporary.newFolder()) }
    private val requests = CopyOnWriteArrayList<Request>()

    @Test
    fun guestSearchAndFiltersStayInHistoryAndLeaveTheCatalogIntact() = runBlocking {
        shelf.save(0, progress(1, "Свежий ветер"))
        shelf.save(0, progress(2, "Снег"))
        val state = runActions {
            val catalogFilters = BrowseFilters(genres = setOf("drama"))
            applySearch("Лес")
            awaitResults()
            applyFilters(catalogFilters)
            awaitResults()
            val catalogGrid = grid
            val catalogItems = items
            assertEquals(listOf(99L), items.map { it.id })
            requests.clear()

            select(BrowseSection.History)
            panel = DesktopPanel.Search
            applySearch("ВЕТЕР")
            awaitResults()
            assertNull(panel)
            assertEquals(BrowseSection.History, section)
            assertEquals("ВЕТЕР", historyQuery)
            assertEquals(listOf(1L), items.map { it.id })
            openFilters()
            assertEquals(BrowseFilters(), initialFilters)
            applyFilters(BrowseFilters(unfinishedOnly = true))
            awaitResults()
            assertNull(panel)
            assertEquals(BrowseSection.History, section)
            assertTrue(historyFilters.unfinishedOnly)
            assertEquals(listOf(1L), items.map { it.id })
            assertTrue(requests.isEmpty())

            val historyGrid = grid
            open(1)
            awaitResults()
            assertEquals(1L, details?.info?.id)
            back()
            assertSame(historyGrid, grid)
            assertEquals(BrowseSection.History, section)
            assertEquals("ВЕТЕР", historyQuery)
            assertEquals(listOf(1L), items.map { it.id })
            select(BrowseSection.Catalog)
            assertSame(catalogGrid, grid)
            assertSame(catalogItems, items)
            assertEquals(catalogFilters, filters)
        }
        assertEquals("Лес", state.query)
    }

    @Test
    fun unfinishedOnlyTracksChangesToLocalProgressWithoutRequests() = runBlocking {
        shelf.save(0, progress(1, "First"))
        shelf.save(0, progress(2, "Not started", position = 0))
        shelf.save(0, progress(3, "Finished", position = 60_000))
        val state = runActions {
            select(BrowseSection.History)
            assertEquals(listOf(3L, 2L, 1L), items.map { it.id })
            openFilters()
            applyFilters(BrowseFilters(unfinishedOnly = true))
            awaitResults()
            assertEquals(listOf(1L), items.map { it.id })

            shelf.save(0, progress(1, "First", position = 60_000).copy(updatedAt = 4))
            shelf.save(0, progress(2, "Started").copy(updatedAt = 5))
            refreshHistoryNow()
            awaitResults()
            assertEquals(listOf(2L), items.map { it.id })
            openFilters()
            assertTrue(initialFilters.unfinishedOnly)
            applyFilters(BrowseFilters())
            awaitResults()
        }
        assertEquals(listOf(2L, 1L, 3L), state.items.map { it.id })
        assertTrue(requests.isEmpty())
    }

    @Test
    fun completionRuleReappliesToTheFilteredHistoryWithoutAnotherRequest() = runBlocking {
        shelf.save(0, progress(1, "Finale", position = 48_000))
        val state = runActions(scoped = {
            """[{"anime_id":1,"title":"Finale","episodes":{"count":1},"anime_status":{"title":"released"}}]"""
        }) {
            select(BrowseSection.History)
            applyFilters(BrowseFilters(unfinishedOnly = true, fromYear = 2020))
            awaitResults()
            assertEquals(listOf(1L), items.map { it.id })
            val count = requests.size
            saveSettings(preferences.current.copy(watchedThresholdPercent = 75))
            assertTrue(items.isEmpty())
            saveSettings(preferences.current.copy(watchedThresholdPercent = 95))
            assertEquals(listOf(1L), items.map { it.id })
            assertEquals(count, requests.size)
        }
        assertNull(state.historyFilterError)
    }

    @Test
    fun metadataInFlightUsesTheNewestCompletionRuleWithoutStartingAnotherLookup() = runBlocking {
        shelf.save(0, progress(1, "Finale", position = 48_000))
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        runActions(scoped = {
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            """[{"anime_id":1,"title":"Finale","episodes":{"count":1},"anime_status":{"title":"released"}}]"""
        }) {
            select(BrowseSection.History)
            applyFilters(BrowseFilters(unfinishedOnly = true, fromYear = 2020))
            try {
                withTimeout(5_000) { started.await() }
                saveSettings(preferences.current.copy(watchedThresholdPercent = 75))
            } finally {
                release.countDown()
            }
            awaitResults()
            assertNull(historyFilterError)
            assertTrue(items.isEmpty())
            assertEquals(1, requests.size)
        }
        Unit
    }

    @Test
    fun metadataFiltersKeepOnlyHistoryIdsAndUseChronologyUntilAnExplicitSort() = runBlocking {
        for (id in 1L..3L) shelf.save(0, progress(id, "Title $id"))
        val state = runActions(scoped = {
            """[{"anime_id":1,"title":"Title 1"},{"anime_id":9,"title":"Foreign"},
                {"anime_id":3,"title":"Title 3"},{"anime_id":1,"title":"Title 1"}]"""
        }) {
            select(BrowseSection.History)
            val years = BrowseFilters(fromYear = 2020)
            openFilters()
            applyFilters(years)
            awaitResults()
            val request = requests.single()
            assertEquals(setOf("1", "2", "3"), request.url.queryParameterValues("ids").toSet())
            assertEquals("2020", request.url.queryParameter("from_year"))
            assertNull(request.header("Authorization"))
            assertNull(historyFilterError)
            assertEquals(listOf(3L, 1L), items.map { it.id })

            openFilters()
            assertEquals(years, initialFilters)
            applyFilters(years.copy(sortExplicitlySelected = true))
            awaitResults()
            assertEquals(listOf(1L, 3L), items.map { it.id })
            requests.clear()
            clearHistory()
            withTimeout(5_000) { while (history.isNotEmpty()) delay(2) }
            awaitResults()
            assertTrue(items.isEmpty())
            openFilters()
            applyFilters(BrowseFilters(genres = setOf("drama")))
            awaitResults()
        }
        assertTrue(state.items.isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun failedMetadataFilterHidesUnfilteredCardsAndRetryKeepsItsScope() = runBlocking {
        shelf.save(0, progress(1, "First"))
        shelf.save(0, progress(2, "Second"))
        var offline = true
        val state = runActions(scoped = { request ->
            assertEquals(setOf("1", "2"), request.url.queryParameterValues("ids").toSet())
            assertEquals("drama", request.url.queryParameter("genres"))
            if (offline) throw IOException("offline")
            """[{"anime_id":1,"title":"First"}]"""
        }) {
            select(BrowseSection.History)
            openFilters()
            applyFilters(BrowseFilters(genres = setOf("drama")))
            awaitResults()
            assertNotNull(historyFilterError)
            assertNull(historyError)
            assertTrue(items.isEmpty())
            assertEquals(2, history.size)
            offline = false
            requests.clear()
            retry()
            awaitResults()
        }
        assertEquals(1, requests.size)
        assertNull(state.historyFilterError)
        assertEquals(BrowseSection.History, state.section)
        assertEquals(listOf(1L), state.items.map { it.id })
    }

    @Test
    fun lateGuestFilterCannotReplaceAnotherViewersHistory() = runBlocking {
        val member = UserProfile(42, "Member", "")
        shelf.save(0, progress(1, "Guest"))
        shelf.save(member.id, progress(2, "Member"))
        shelf.setSyncEnabled(member.id, false)
        val arrived = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val state = runActions(scoped = {
            arrived.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            """[{"anime_id":1,"title":"Guest"}]"""
        }) {
            select(BrowseSection.History)
            applySearch("Guest")
            openFilters()
            applyFilters(BrowseFilters(fromYear = 2020))
            try {
                withTimeout(5_000) { arrived.await() }
                login(member, "member-session", remember = false)
                select(BrowseSection.History)
                assertEquals(listOf(2L), items.map { it.id })
            } finally {
                release.countDown()
            }
        }
        assertEquals("", state.historyQuery)
        assertEquals(BrowseFilters(), state.historyFilters)
        assertEquals(listOf(2L), state.items.map { it.id })
        assertNull(state.historyFilterError)
    }

    @Test
    fun watchedOnSiteIsExcludedAndChangingProfilesDoesNotReuseThoseMarks() = runBlocking {
        val member = UserProfile(42, "Member", "")
        for (viewer in listOf(0L, member.id)) {
            shelf.save(viewer, progress(1, "Ёлка"))
            shelf.save(viewer, progress(2, "Осенью"))
        }
        shelf.setHistoryMode(member.id, SiteHistoryMode.Disabled)
        val state = runActions(marks = { request ->
            assertEquals("Bearer member-session", request.header("Authorization"))
            """[{"anime_id":1,"user":{"list":{"list":{"id":2}}}}]"""
        }) {
            login(member, "member-session", remember = false)
            select(BrowseSection.History)
            applyFilters(BrowseFilters(unfinishedOnly = true))
            awaitResults()
            assertEquals(listOf(2L), items.map { it.id })
            assertEquals(1L, viewerMarks.keys.single())
            applySearch("еЛкА")
            assertTrue(items.isEmpty())
            assertEquals(1, requests.count { it.url.encodedPath == "/users/42/lists" })
            logout()
            select(BrowseSection.History)
            applySearch("еЛкА")
            applyFilters(BrowseFilters(unfinishedOnly = true))
            awaitResults()
        }
        assertEquals(listOf(1L), state.items.map { it.id })
    }

    @Test
    fun removalInTitleSurvivesOlderHistoryMarksEvenIfTheTitleWasNotYetInTheIndex() = runBlocking<Unit> {
        val member = UserProfile(42, "Member", "")
        shelf.save(member.id, progress(1, "Ёлка"))
        shelf.setHistoryMode(member.id, SiteHistoryMode.Disabled)
        val requested = CompletableDeferred<Unit>()
        val proceed = CountDownLatch(1)
        runActions(marks = {
            requested.complete(Unit)
            check(proceed.await(5, TimeUnit.SECONDS))
            """[{"anime_id":1,"user":{"list":{"list":{"id":2}}}}]"""
        }) {
            login(member, "member-session", remember = false)
            select(BrowseSection.History)
            applyFilters(BrowseFilters(unfinishedOnly = true))
            try {
                withTimeout(5_000) { requested.await() }
                markChanged(sessionRevision, 1, UserAnimeMark())
            } finally {
                proceed.countDown()
            }
            awaitResults()
            assertTrue(viewerMarks.isEmpty())
            assertEquals(listOf(1L), items.map { it.id })
        }
    }

    @Test
    fun unfinishedStillUsesLocalProgressIfSiteMarksAreUnavailable() = runBlocking {
        val member = UserProfile(42, "Member", "")
        shelf.save(member.id, progress(1, "Partial"))
        shelf.save(member.id, progress(2, "Complete", position = 60_000))
        shelf.setHistoryMode(member.id, SiteHistoryMode.Disabled)
        val state = runActions(marks = { throw IOException("offline") }) {
            login(member, "member-session", remember = false)
            select(BrowseSection.History)
            applyFilters(BrowseFilters(unfinishedOnly = true))
            awaitResults()
        }
        assertEquals(listOf(1L), state.items.map { it.id })
        assertNull(state.historyFilterError)
        assertTrue(state.message.orEmpty().contains("прогресс"))
    }

    @Test
    fun switchingViewersRestoresSavedCriteriaAndSuggestionsOnlyForTheirOwner() = runBlocking {
        val member = UserProfile(42, "Member", "")
        shelf.setSyncEnabled(member.id, false)
        val guestFilters = BrowseFilters(fromYear = 2021)
        val memberFilters = BrowseFilters(unfinishedOnly = true)
        runActions {
            applySearch("Лес")
            awaitResults()
            applyFilters(guestFilters)
            awaitResults()
            adopt(member, "member-session")
            awaitResults()
            assertEquals(BrowseFilters(), filters)
            assertTrue(searchHistory.isEmpty())
            select(BrowseSection.History)
            awaitResults()
            applyFilters(memberFilters)
            awaitResults()
            adopt(null, null)
            awaitResults()
            assertEquals(BrowseFilters(), historyFilters)
            select(BrowseSection.Catalog)
            awaitResults()
            assertEquals(guestFilters, filters)
            withTimeout(5_000) { while (searchHistory.isEmpty()) delay(2) }
            assertEquals(listOf("Лес"), searchHistory)
            adopt(member, "new-session")
            awaitResults()
            assertEquals(memberFilters, historyFilters)
            assertTrue(searchHistory.isEmpty())
        }
        Unit
    }

    private suspend fun DesktopState.awaitResults() = withTimeout(5_000) {
        while (loading || historyLoading || historyFiltering) delay(2)
    }

    private suspend fun runActions(
        marks: (Request) -> String = { throw AssertionError("Unexpected marks request") },
        scoped: (Request) -> String = { throw AssertionError("Unexpected history request ${it.url}") },
        actions: suspend DesktopState.() -> Unit,
    ): DesktopState = coroutineScope {
        val api = offlineCommunityApi { request ->
            requests += request
            when (val path = request.url.encodedPath) {
                "/users/42/lists" -> marks(request)
                "/anime" -> if (request.url.queryParameter("ids") != null) scoped(request)
                    else """[{"anime_id":99,"title":"Лес"}]"""
                "/anime/1" -> """{"anime_id":1,"title":"Свежий ветер"}"""
                else -> throw AssertionError("Unexpected request $path")
            }
        }
        val state = DesktopState(
            this, DesktopCatalog(api), shelf, DesktopPlayback(),
            DesktopDownloads(this, temporary.newFolder()),
        )
        state.start()
        state.awaitResults()
        requests.clear()
        state.actions()
        state
    }

    private fun progress(id: Long, title: String, position: Long = 15_000) = DesktopProgress(
        Anime(
            id = id, title = title, description = "", posterUrl = "", animeUrl = "", year = null, rating = null,
            views = 0, status = "released", type = "", genres = emptyList(), blockedIn = emptyList(), episodeCount = 1,
        ),
        videoId = 100 + id, episode = "1", voice = "Voice", positionMs = position, durationMs = 60_000, updatedAt = id,
    )
}
