package me.yummydroid.app.ui

import java.io.File
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.FeedSection
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.R
import me.yummydroid.app.data.UiLanguagePreference
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

internal class DesktopStateEdgesTest : DesktopRenderFixture() {
    private val account = UserProfile(42, "Viewer", "", unreadMessages = 7)
    private val directory by lazy { temporary.newFolder() }
    private val shelf by lazy { DesktopShelf(directory) }

    private suspend fun CoroutineScope.window(
        api: YummyAnimeApi = fixtures.offlineCatalog(library = true, downloadable = true).api,
        user: UserProfile? = account,
        connected: Boolean = true,
    ): DesktopState = startWithCatalog(DesktopCatalog(api, connected = { connected }), shelf, user).also {
        it.awaitIdle()
    }

    private suspend fun DesktopState.awaitIdle() {
        withTimeout(5_000) {
            while (loading || savingLibrary || historyLoading || historyFiltering) delay(2)
        }
        assertNull(error)
    }

    @Test
    fun ratingFollowsTheTitleAcrossTheCatalogAndBothRecommendationPages() = runBlocking<Unit> {
        with(window()) {
            val cards = items.take(2)
            val other = cards.last()
            select(BrowseSection.Catalog, CatalogTarget.Recommendations)
            val tabs = checkNotNull(recommendations).pagesFor(context.language)
            tabs[null] = cards
            tabs[3L] = cards.reversed()
            open(1)
            awaitLoaded()
            val original = details
            ratingChanged(sessionRevision - 1, 1, 1, 4.0)
            ratingChanged(sessionRevision, 2, 1, 4.0)
            assertSame(original, details)

            ratingChanged(sessionRevision, 1, 9, 8.25)
            for (page in tabs.values) {
                assertEquals(9, page.single { it.id == 1L }.userRating)
                assertEquals(8.25, page.single { it.id == 1L }.rating)
                assertEquals(other, page.single { it.id == other.id })
            }
            val updated = checkNotNull(details)
            assertEquals(9, updated.info.userRating)
            back()
            assertEquals(CatalogTarget.Recommendations, list)
            back()
            awaitLoaded()
            assertEquals(CatalogTarget.All, list)
            assertEquals(9, items.single { it.id == 1L }.userRating)
            openGridTitle(1)
            assertSame(updated, details)
            assertFalse(loading)
        }
    }

    @Test
    fun scheduleKeepsTheDayAndGridThroughLanguageChangesRatingsAndMenuVisits() = runBlocking<Unit> {
        fixtures.sameDayBroadcasts = true
        with(window()) {
            select(BrowseSection.Schedule)
            awaitLoaded()
            val originalGrid = grid
            val originalIds = items.map { it.id }
            assertTrue(1L in originalIds)
            saveSettings(preferences.current.copy(uiLanguagePreference = UiLanguagePreference.English))
            assertSame(originalGrid, grid)
            openGridTitle(1)
            awaitLoaded()
            ratingChanged(sessionRevision, 1, 8, 7.5)
            back()
            assertTrue(items.filter { it.id == 1L }.all { it.userRating == 8 && it.rating == 7.5 })
            panel = DesktopPanel.Shortcuts
            val menu = checkNotNull(accountNavigation)
            openSiteList(menu, CatalogTarget.Ongoing)
            awaitLoaded()
            openGridTitle(2)
            awaitLoaded()
            ratingChanged(sessionRevision, 2, 6, 7.0)
            back()
            awaitLoaded()
            assertEquals(6, items.single { it.id == 2L }.userRating)
            back()
            assertSame(menu, accountNavigation)
            back()
            assertEquals(BrowseSection.Schedule, section)
            assertSame(originalGrid, grid)
            assertEquals(originalIds, items.map { it.id })
            assertEquals(8, items.first { it.id == 1L }.userRating)
        }
    }

    @Test
    fun failedLibraryTitleOpensLocalMetadataAndRetryReplacesItInPlace() = runBlocking<Unit> {
        val attempts = AtomicInteger()
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/users/42/lists" -> """[{"anime_id":2,"user":{"list":{"is_fav":true}}}]"""
                "/anime" -> if (request.url.queryParameter("ids") == "2") {
                    """[{"anime_id":2,"title":"Saved card"}]"""
                } else "[]"
                "/anime/2" -> {
                    if (attempts.incrementAndGet() == 1) throw SocketException("offline")
                    """{"anime_id":2,"title":"Fresh details"}"""
                }
                else -> throw AssertionError(path)
            }
        }
        with(window(api)) {
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitIdle()
            val originalGrid = grid
            openGridTitle(2)
            awaitLoaded()
            val local = checkNotNull(details)
            assertTrue(local.offlineMode)
            assertTrue(local.videos.isEmpty())
            assertEquals("Saved card", local.info.title)
            assertTrue(online)
            reload()
            awaitLoaded()
            assertEquals("Fresh details", details?.info?.title)
            assertEquals(false, details?.offlineMode)
            ratingChanged(sessionRevision, 2, 7, 7.2)
            assertEquals(7, items.single().userRating)
            assertTrue(libraryPages.cachedSections.isEmpty())
            back()
            awaitIdle()
            assertSame(originalGrid, grid)
            assertNull(selected)
            assertEquals(CatalogTarget.Library, list)
            assertEquals(2, attempts.get())
        }
    }

    @Test
    fun libraryPreferenceChangesRetainTheGridAndUncachedTabsLoadOnlyTheirOwnRows() = runBlocking<Unit> {
        shelf.saveLibrarySelection(
            account.id, LibrarySelection(LibraryPreferences(reopenLastSection = true), LibrarySection.Favorites),
        )
        with(window()) {
            select(BrowseSection.Catalog, CatalogTarget.Library)
            awaitIdle()
            assertEquals(LibrarySection.Favorites, library.section)
            assertEquals(listOf(2L), items.map { it.id })
            val favorites = grid
            configureLibrary(library.settings.copy(reopenLastSection = false))
            assertSame(favorites, grid)
            assertFalse(library.settings.reopenLastSection)
            selectLibrarySection(LibrarySection.All)
            awaitIdle()
            assertNotSame(favorites, grid)
            assertEquals((1L..5L).toSet(), items.map { it.id }.toSet())
            selectLibrarySection(LibrarySection.Favorites)
            awaitIdle()
            assertSame(favorites, grid)
            assertEquals(listOf(2L), items.map { it.id })
        }
    }

    @Test
    fun rotatingThePasswordDiscardsCoveredFeedDataButRetainsItsGrid() = runBlocking<Unit> {
        with(window()) {
            select(BrowseSection.Catalog, CatalogTarget.Feed)
            val previous = feed
            previous.counts[12L] = 4
            openFeedSection(FeedSection.History)
            awaitIdle()
            passwordChanged(sessionRevision, "new-session")
            back()
            assertEquals(CatalogTarget.Feed, list)
            assertNotSame(previous, feed)
            assertSame(previous.grid, feed.grid)
            assertTrue(feed.counts.isEmpty())
            assertEquals("new-session", token)
        }
    }

    @Test
    fun onlyTheActiveViewerCanRefreshTheUnreadBadgeAndATransientFailureKeepsTheCount() = runBlocking<Unit> {
        val reads = AtomicInteger()
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime", "/video/watch-history" -> "[]"
                "/profile" -> {
                    assertEquals("Bearer offline-session", request.header("Authorization"))
                    when (reads.incrementAndGet()) {
                        1 -> throw SocketException("temporarily offline")
                        2 -> """{"id":99,"nickname":"Other","messages":{"unread_count":1}}"""
                        else -> """{"id":42,"nickname":"Server","messages":{"unread_count":3}}"""
                    }
                }
                else -> throw AssertionError(path)
            }
        }
        for (expected in listOf(7, 7, 3)) {
            val state = coroutineScope {
                val current = window(api)
                current.messagesRead(current.sessionRevision - 1)
                current.messagesRead(current.sessionRevision)
                current
            }
            assertEquals(account.copy(unreadMessages = expected), state.profile)
        }
        assertEquals(3, reads.get())
    }

    @Test
    fun onlyTheLiveGuestOfferMayTransferTheApprovedEpisodes() = runBlocking<Unit> {
        val writes = CopyOnWriteArrayList<String>()
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime" -> """[{"anime_id":1,"title":"First"},{"anime_id":2,"title":"Second"}]"""
                "/video/watch-history" -> "[]"
                "/video/101", "/video/202" -> {
                    assertEquals("PUT", request.method)
                    assertEquals("Bearer viewer-session", request.header("Authorization"))
                    writes += path
                    "true"
                }
                else -> throw AssertionError(path)
            }
        }
        with(window(api, user = null)) {
            shelf.save(0, DesktopProgress(items.first(), 101, "1", "Voice", 32_000, 120_000, 10_000))
            login(account, "viewer-session", remember = false)
            awaitIdle()
            val prompt = checkNotNull(guestOffer)
            assertEquals(1, prompt.entryCount)
            answerGuestHistory(prompt.copy(), accept = true)
            assertSame(prompt, guestOffer)
            assertTrue(writes.isEmpty())
            shelf.save(0, DesktopProgress(items.last(), 202, "2", "Voice", 48_000, 120_000, 20_000))
            answerGuestHistory(prompt, accept = true)
            awaitIdle()
            assertNull(guestOffer)
            assertEquals(listOf(101L), history.map { it.videoId })
            assertEquals(listOf(101L), shelf.history(account.id).map { it.videoId })
            answerGuestHistory(prompt, accept = true)
            assertEquals(listOf("/video/101"), writes)
        }
    }

    @Test
    fun retryAfterAHistoryFailureKeepsAnInterveningLocalWriteInsteadOfTheOldPreview() = runBlocking<Unit> {
        val requests = AtomicInteger()
        val api = offlineCommunityApi { request ->
            when (val path = request.url.encodedPath) {
                "/anime" -> """[{"anime_id":1,"title":"One"}]"""
                "/video/watch-history" -> {
                    if (requests.incrementAndGet() == 1) throw SocketException("offline")
                    if (request.url.queryParameter("offset") == "0") {
                        val local = DesktopShelf(directory)
                        val row = local.history(account.id).single()
                        local.save(account.id, row.copy(positionMs = 62_000, updatedAt = 25_000))
                        """[{"anime_id":2,"video_id":202,"date":10,"title":"Preview","ep_title":"3"}]"""
                    } else "[]"
                }
                else -> throw AssertionError(path)
            }
        }
        with(window(api, user = null)) {
            shelf.save(account.id, DesktopProgress(items.single(), 101, "1", "Voice", 30_000, 120_000, 15_000))
            select(BrowseSection.History)
            login(account, "viewer-session", remember = false)
            awaitIdle()
            assertNotNull(historyError)
            retry()
            awaitIdle()
            assertNull(historyError)
            assertEquals(62_000L, history.single().positionMs)
            assertEquals(1L, items.single().id)
            changeSiteHistory(false)
            refreshHistoryNow()
            awaitIdle()
            assertEquals(desktopText(preferences.uiLanguage, R.string.viewer_local_history_updated_site_disabled), message)
            assertEquals(3, requests.get())
        }
    }

    @Test
    fun guestCanUndoSearchRemovalAndBackClearsTheVisibleQueryOnly() = runBlocking<Unit> {
        with(window(user = null)) {
            applySearch("One")
            applySearch("Two")
            awaitLoaded()
            assertEquals(listOf("Two", "One"), searchHistory)
            editSearchHistory("One", catalog = true, restoreAt = null)
            assertEquals(listOf("Two"), searchHistory)
            editSearchHistory("One", catalog = true, restoreAt = 1)
            select(BrowseSection.History)
            applySearch("Three")
            back()
            assertEquals("", historyQuery)
            assertEquals("Two", query)
            assertEquals(listOf("Three"), searchHistory)
            back()
            awaitLoaded()
            assertEquals(BrowseSection.Catalog, section)
            assertEquals(listOf("Two", "One"), searchHistory)
            back()
            awaitLoaded()
            assertEquals("", query)
        }
    }

    @Test
    fun offlineGuestCanForgetALegacyLoginAndLeaveAnUnavailableRootTitle() = runBlocking<Unit> {
        shelf.saveToken("legacy-token")
        val api = offlineCommunityApi { throw AssertionError("Unexpected offline request") }
        with(window(api, user = null, connected = false)) {
            assertTrue(hasLegacyLogin)
            forgetLegacy(sessionRevision)
            assertNull(shelf.token())
            assertFalse(hasLegacyLogin)
            assertNull(profile)
            open(88, remember = false)
            withTimeout(5_000) { while (loading) delay(2) }
            assertEquals(88L, selected)
            assertEquals(desktopText(preferences.uiLanguage, R.string.ui_offline_mode_unavailable), error)
            back()
            assertNull(selected)
            assertEquals(BrowseSection.Downloads, section)
            assertNull(error)
        }
    }

    @Test
    fun queueResolutionChecksTheViewerBeforeReadingTheCatalog() = runBlocking<Unit> {
        with(window()) {
            open(1)
            awaitLoaded()
            val episode = checkNotNull(details).videos.first()
            val resolve = checkNotNull(downloads.resolveVideos)
            assertTrue(resolve(99, episode).isEmpty())
            val available = resolve(account.id, episode)
            assertTrue(available.any { it.id == episode.id })
            assertTrue(available.all { it.animeId == episode.animeId })
            logout()
            assertTrue(resolve(account.id, episode).isEmpty())
        }
    }

    @Test
    fun profileRenameReportsDamagedLocalStorageWithoutDiscardingTheActiveSession() = runBlocking<Unit> {
        val state = coroutineScope {
            val current = window(user = null)
            current.login(account, "remembered", remember = true)
            current.awaitIdle()
            File(directory, desktopPlatform.accountProtection.vaultFileName).writeBytes(byteArrayOf(21, 12, 4))
            current.profileEdited(current.sessionRevision, account.copy(nickname = "Updated"))
            current
        }
        assertEquals("Updated", state.profile?.nickname)
        assertEquals("remembered", state.token)
        assertEquals(account.nickname, state.savedAccounts.single().nickname)
        assertEquals(desktopText(state.preferences.uiLanguage, R.string.viewer_profile_updated_name_save_failed), state.message)
    }
}
