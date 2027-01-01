package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class PersonalFeedBoundaryTest {
    @get:Rule val folder = TemporaryFolder()
    private val auth = AuthStorage(InMemoryPlaybackPreferences())
    private val latest = BrowseFilters(sort = AnimeSort.Id)
    private val library = BrowseFilters(userMarks = userMarkFilterOptions.mapTo(mutableSetOf()) { it.value })

    @Test
    fun guestAndViewerReadTheirCachedPagesWithOnlyTheAccountIndexRequested() = runBlocking {
        val cache = AnimeContentCacheStorage(folder.newFolder("cache"))
        cache.saveFeatured(ContentLanguage.Russian, null, latest, 0, 6, listOf(cacheAnimeSummary(7)))
        cache.saveFeatured(ContentLanguage.Russian, 42, library, 0, 4, listOf(cacheAnimeSummary(12)), setOf(12L))
        cache.awaitPersistence()
        val paths = mutableListOf<String>()
        val client = interceptedTestClient { request ->
            paths += request.url.encodedPath
            assertEquals("Bearer viewer", request.header("Authorization"))
            request.fixtureResponse("""{"response":[{"anime_id":12,"user":{"list":{"list":{"id":1}}}}]}""")
        }
        val repo = YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = auth, contentCache = cache)

        assertEquals(7L, repo.personalFeedSource(null).titles(latest, 6).single().id)
        auth.saveSession("viewer", UserProfile(42, "Reader", ""))
        assertEquals(12L, repo.personalFeedSource(42).titles(library, 4).single().id)
        assertEquals(listOf("/users/42/lists"), paths)
    }

    @Test
    fun savedDownloadsCannotReplaceTheGuestFeedOrAnAccountFilteredLibrary() = runBlocking<Unit> {
        val downloads = folder.newFolder("downloads")
        val offline = OfflineAnimeStorage(downloads)
        val video = testVideo(5)
        val file = offline.targetFile(video, "mp4", "720p").apply { writeText("saved") }
        OfflineDownloadRegistry(downloads).upsert(video, OfflineVideoFile(file.toURI().toString(), bytes = file.length()))
        offline.saveAnime(cacheAnimeDetails(video.animeId, 1), listOf(video))
        var connected = false
        val repo = YummyAnimeRepository(
            api = YummyAnimeApi(interceptedTestClient { fail("Unexpected request to ${it.url.encodedPath}") }),
            authStorage = auth, offlineStorage = offline, isNetworkAvailable = { connected },
        )

        assertFailsWith<IllegalStateException> { repo.personalFeedSource(null).titles(latest, 6) }

        connected = true
        auth.saveSession("viewer", UserProfile(42, "Reader", ""))
        val localLibrary = library.copy(offlineOnly = true)
        val page = repo.getLibraryPage(42, localLibrary, 0, 4)
        assertEquals(video.animeId, page.value.single().id)
        assertFalse(page.offlineFallback)
        assertTrue(OfflineFilterField.UserMarks in page.unsupportedOfflineFilters)
        assertFailsWith<IllegalStateException> { repo.personalFeedSource(42).titles(localLibrary, 4) }
    }
}
