package me.yummydroid.app

import android.app.Application
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeContentCacheStorage
import me.yummydroid.app.data.CachedAnimeWithVideos
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class OfflineSummaryRecoveryTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val profile = UserProfile(83, "Reader", "")
    private val viewer = YummyDroidUiState(auth = AuthUiState(profile = profile), forcedOfflineMode = true)
    private val watching = LibrarySection.Watching

    @Test fun queuedListAndFavoriteEditsRecoverOneCardFromDetailsOutsideEveryVisitedList() {
        savePage(watching, emptyList())
        saveDetails(11, "Recovered")
        val state = viewer.copy(accountEdits = AccountEditState(listOf(
            OfflineAccountAction.ListMark(11, UserAnimeListMark.Watching),
            OfflineAccountAction.Favorite(11, true),
            OfflineAccountAction.Rating(11, 6),
        ), loading = false))

        val page = state.read(watching)
        val card = page.items.single()
        assertEquals(11L, card.id)
        assertEquals("Recovered", card.title)
        assertEquals(12, card.episodeCount)
        assertNull(card.userRating)
        assertEquals(UserAnimeMark(UserAnimeListMark.Watching, true), page.marks[11L])
        assertFalse(page.partial)
        assertEquals(listOf(card), state.read(LibrarySection.Favorites).items)
    }

    @Test fun wrongTitleViewerLanguageAndUneditedMembersCannotSupplyMissingCards() {
        savePage(watching, emptyList())
        saveDetails(1, "Available")
        // Both 2 and 3 are missing. An entry filed under 2 may not supply stale metadata for 3.
        saveDetails(2, "Stale reference", titleId = 3)
        saveDetails(4, "Other viewer", owner = 84)
        val otherLanguage = ContentLanguage.entries.first { it != viewer.settings.contentLanguage }
        saveDetails(5, "Other language", language = otherLanguage)
        saveDetails(6, "Known mark without a queued change")
        val state = pendingWatching(1, 2, 3, 4, 5).copy(
            cardAnimeMarks = mapOf(6L to UserAnimeMark(UserAnimeListMark.Watching)),
            cardAnimeMarksComplete = true,
        )

        val page = state.read(watching)
        assertEquals(listOf("Available"), page.items.map(Anime::title))
        assertEquals((1L..6L).toSet(), page.marks.keys)
        assertTrue(page.partial)
        assertTrue(state.copy(auth = AuthUiState()).read(watching).items.isEmpty())
    }

    @Test fun historyAndOtherLibrarySectionsKeepPrecedenceOverOlderDetails() {
        savePage(LibrarySection.Favorites, listOf(
            hostAnime(7).copy(title = "Other section"),
            hostAnime(8).copy(title = "Favorite"),
            hostAnime(9).copy(title = "Not watching"),
        ))
        HistoryAnimeCacheStorage(app).save(hostAnime(7).copy(title = "History", userRating = 9))
        saveDetails(7, "Old history title")
        saveDetails(8, "Old favorite title")
        saveDetails(10, "Details")

        val page = pendingWatching(7, 8, 10).read(watching)
        assertEquals(mapOf(7L to "History", 8L to "Favorite", 10L to "Details"), page.items.associate { it.id to it.title })
        assertEquals(3, page.items.size)
        assertTrue(page.items.all { it.userRating == null })
    }

    @Test fun queuedHistoryResetHidesTheOldScreenCopyButKeepsANewerRewatch() {
        val storage = PlaybackProgressStorage(app)
        storage.switchProfile(profile.id)
        check(storage.setHistoryMode(storage.viewer, SiteHistoryMode.Synchronize))
        val old = watchHistoryProgress(21, 210, positionMs = 1_500, updatedAtMs = 10_000)
        storage.save(old)
        storage.clearAnime(old.animeId, videoIds = listOf(old.videoId))
        val state = pendingWatching(21).copy(
            historyAnime = LoadState.Ready(listOf(hostAnime(21).copy(title = "Old card"))),
            historyProgress = mapOf(21L to old),
        )
        saveDetails(21, "Reopened")
        val cleared = state.read(LibrarySection.OfflineHistory)
        assertTrue(cleared.items.isEmpty())
        assertTrue(cleared.progress.isEmpty())

        val rewatch = old.copy(positionMs = 500, updatedAtMs = System.currentTimeMillis() + 2_000)
        storage.save(rewatch)
        val resumed = state.read(LibrarySection.OfflineHistory)
        assertEquals("Reopened", resumed.items.single().title)
        assertEquals(rewatch.videoId, resumed.progress[21L]?.videoId)
        assertEquals(500L, resumed.progress[21L]?.positionMs)
    }

    @Test fun guestAndViewerResumeOnlyTheirOwnLatestStoredEpisodeWithoutAnOpenTitle() {
        val storage = PlaybackProgressStorage(app)
        storage.switchProfile(null)
        storage.save(watchHistoryProgress(31, 310, updatedAtMs = 10_000).copy(animeTitle = "Guest"))
        storage.switchProfile(profile.id)
        storage.save(watchHistoryProgress(32, 320, updatedAtMs = 20_000))
        storage.save(watchHistoryProgress(32, 321, episode = "2", updatedAtMs = 30_000).copy(animeTitle = "Next"))

        val guest = viewer.copy(auth = AuthUiState()).read(LibrarySection.OfflineHistory)
        val signedIn = viewer.read(LibrarySection.OfflineHistory)
        assertEquals("Guest", guest.items.single().title)
        assertEquals(310L, guest.progress.values.single().videoId)
        assertEquals("Next", signedIn.items.single().title)
        assertEquals(321L, signedIn.progress.values.single().videoId)
    }

    private fun pendingWatching(vararg ids: Long) = viewer.copy(
        accountEdits = AccountEditState(ids.map { OfflineAccountAction.ListMark(it, UserAnimeListMark.Watching) }),
    )

    private fun YummyDroidUiState.read(section: LibrarySection) = readOfflineLibrary(app, section, section.filters)

    private fun savePage(section: LibrarySection, cards: List<Anime>) {
        val page = LibraryPage(LoadState.Ready(cards), PagingUiState(canLoadMore = false))
        app.librarySectionCache().save(
            viewer.contentContext().copy(offline = false), section, requireNotNull(section.filters), page, emptyMap(),
        )
    }

    private fun saveDetails(
        key: Long,
        title: String,
        titleId: Long = key,
        owner: Long = profile.id,
        language: ContentLanguage = viewer.settings.contentLanguage,
    ) {
        val details = hostAnimeDetails(titleId).copy(title = title, userRating = 8, episodeCount = 12)
        AnimeContentCacheStorage(app).saveAnimeWithVideos(language, owner, key, CachedAnimeWithVideos(details, emptyList()))
    }
}
