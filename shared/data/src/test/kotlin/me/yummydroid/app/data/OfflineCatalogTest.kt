package me.yummydroid.app.data

import kotlinx.serialization.json.Json
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlin.test.assertFailsWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfflineCatalogTest {
    @Test
    fun localSearchFiltersAndSortsBeforePagingAndKeepsResponseOrigin() {
        val entries = (1L..5L).map { id ->
            entry(id).let { it.copy(details = it.details.copy(
                otherTitles = if (id == 5L) emptyList() else listOf("Ёжик — в тумане"),
                year = if (id == 4L) 1999 else 2025,
            )) }
        }
        val page = CatalogPageRequest(
            query = "ежик в ТУМАНЕ",
            filters = BrowseFilters(offlineOnly = true, fromYear = 2000, sort = AnimeSort.Rating),
            offset = 0, limit = 2,
        )
        val first = entries.offlineCatalogPage(page, fallback = false)
        assertEquals(listOf(3L, 2L), first.value.map(Anime::id))
        assertTrue(first.value.all { it.userRating == null })
        assertFalse(first.offlineFallback)
        assertEquals(AnimePageCursor(2, true), first.page)
        assertTrue(first.unsupportedOfflineFilters.isEmpty())

        val last = entries.offlineCatalogPage(page.copy(offset = 2), fallback = true)
        assertEquals(listOf(1L), last.value.map(Anime::id))
        assertTrue(last.offlineFallback)
        assertEquals(AnimePageCursor(3, false), last.page)
        assertEquals(9, entries.first().anime.userRating)
    }

    @Test
    fun explicitIdScopeLimitsBothResultsAndTheMetadataUsedToCheckFilters() {
        val entries = listOf(entry(1), entry(2, type = "Movie"), entry(3, type = ""))
        val page = CatalogPageRequest(
            query = null, filters = BrowseFilters(sort = AnimeSort.Id, types = setOf("tv")),
            offset = 0, limit = 1, includedIds = setOf(1L, 2L),
        )
        val scoped = entries.offlineCatalogPage(page, fallback = false)
        assertEquals(listOf(1L), scoped.value.map(Anime::id))
        assertEquals(AnimePageCursor(1, false), scoped.page)
        assertTrue(scoped.unsupportedOfflineFilters.isEmpty())

        val empty = entries.offlineCatalogPage(page.copy(includedIds = emptySet()), fallback = false)
        assertTrue(empty.value.isEmpty())
        assertEquals(AnimePageCursor(0, false), empty.page)

        val unscoped = entries.offlineCatalogPage(page.copy(includedIds = null), fallback = true)
        assertEquals(setOf(OfflineFilterField.Types), unscoped.unsupportedOfflineFilters)
        assertEquals(listOf(3L), unscoped.value.map(Anime::id))
        assertEquals(AnimePageCursor(1, true), unscoped.page)
    }

    @Test
    fun unsupportedFiltersAreReportedWithoutChangingTheRequestedFilters() {
        val filters = BrowseFilters(
            sort = AnimeSort.Random, userMarks = setOf("4"), seasons = setOf("winter"), translates = setOf("duet"),
        )
        val page = CatalogPageRequest(null, filters, 0, 36)
        val entries = listOf(entry(1, rating = 9.0), entry(2, rating = 5.0))
        val result = entries.offlineCatalogPage(page, fallback = true)
        assertEquals(listOf(1L, 2L), result.value.map(Anime::id))
        assertEquals(
            setOf(OfflineFilterField.Sort, OfflineFilterField.UserMarks, OfflineFilterField.Seasons, OfflineFilterField.Translations),
            result.unsupportedOfflineFilters,
        )
        assertEquals(AnimeSort.Random, page.filters.sort)
        assertEquals(setOf("4"), page.filters.userMarks)
    }

    @Test
    fun optionsUseSavedIdentifiersAndCanonicalTypesAndDropInvalidDuplicates() {
        val drama = FilterOption("Drama", "drama")
        val action = FilterOption("Action", "action")
        val studio = FilterOption("Studio", "10")
        val creator = FilterOption("Creator", "1")
        val tv = entry(1).let { it.copy(details = it.details.copy(
            type = "", genreTags = listOf(drama, action, FilterOption("Other", "drama")),
            studios = listOf(studio, studio, FilterOption(" ", "12")),
            creators = listOf(creator, FilterOption("Other", "")),
        )) }
        val entries = listOf(tv, entry(2, type = "ТВ сериал"), entry(3, type = "unknown"))
        val catalog = entries.toOfflineFilterCatalog()
        assertEquals(listOf(action, drama), catalog.genres)
        assertEquals(listOf(FilterOption("TV", "tv")), catalog.types)
        assertEquals(listOf(studio), catalog.studios)
        assertEquals(listOf(creator), catalog.creators)
        val filters = BrowseFilters(
            genres = setOf("/genres/action/?lang=ru", "drama"),
            studios = setOf("10", "20"), creators = setOf("1"),
        )
        assertEquals(listOf(1L), entries.filteredOfflineAnime(filters = filters).map(Anime::id))
        assertTrue(entries.filteredOfflineAnime(filters = filters.copy(excludedGenres = setOf("drama"))).isEmpty())
    }

    @Test
    fun savedIndexRoundTripKeepsShortCommittedVideosAndStripsViewerState() {
        val video = VideoVariant(
            id = 11, animeId = 1, player = "Player", dubbing = "Voice", episode = "1",
            url = "", index = 1, durationSeconds = null, views = 0, subscribed = true,
            localFiles = listOf(
                OfflineVideoFile("file:///unfinished.mp4", bytes = 0),
                OfflineVideoFile("file:///complete.mp4", bytes = 160L * 1024),
            ),
        )
        val saved = entry(1).copy(videos = listOf(video)).withoutAccountPersonalization()
        val serializer = OfflineAnimeEntry.serializer()
        val restored = Json.decodeFromString(serializer, Json.encodeToString(serializer, saved))
        assertEquals(saved, restored)
        assertNull(restored.anime.userRating)
        assertNull(restored.details.userRating)
        assertFalse(restored.videos.single().subscribed)
        assertEquals("file:///complete.mp4", restored.downloadedVideos.single().localPlaybackUrl)
        assertEquals(160L * 1024, restored.totalBytes)
        assertTrue(restored.savedTitle.files.single().canExportOfflineVideo())
        assertFalse(video.localFiles.first().canExportOfflineVideo())
    }

    @Test
    fun onlyAFirstPageMayRecoverFromAnUnavailableSite() = runBlocking {
        val page = CatalogPageRequest(null, BrowseFilters(), 0, 36)
        val local = listOf(entry(5))
        val first = page.loadCatalogPage({ local }) { throw IOException() }
        assertTrue(first.offlineFallback)
        assertEquals(5L, first.value.single().id)
        val explicit = page.copy(filters = BrowseFilters(offlineOnly = true))
        val result = explicit.loadCatalogPage({ local }) { error("Offline request reached the site") }
        assertFalse(result.offlineFallback)
        assertEquals(first.value, result.value)
        assertFailsWith<IOException> {
            page.copy(offset = 36).loadCatalogPage({ error("Unexpected append") }) { throw IOException() }
        }
        assertFailsWith<ApiHttpException> {
            page.loadCatalogPage({ error("Rejected session cannot be masked") }) { throw ApiHttpException(401, "test") }
        }
        Unit
    }

    @Test
    fun offlineHistoryIntersectsSavedTitlesWithTheCurrentViewerBeforeFiltering() = runBlocking {
        val api = YummyAnimeApi(okhttp3.OkHttpClient.Builder().addInterceptor {
            error("Offline history attempted a network request")
        }.build())
        for (explicit in listOf(true, false)) {
            val rows = api.filterViewerHistory(
                ViewerHistoryFilter(setOf(3L, 7L), "", BrowseFilters(offlineOnly = explicit), connected = explicit),
                null, null,
            ) { listOf(entry(3), entry(5)) }
            assertEquals(listOf(3L), rows.map { it.id })
        }
    }

    private fun entry(id: Long, type: String = "TV", rating: Double = 7.0): OfflineAnimeEntry {
        val anime = Anime(
            id = id, title = "Title $id", description = "", posterUrl = "", animeUrl = "", year = null,
            rating = rating, userRating = 9, views = 0, status = "", type = type, genres = emptyList(), blockedIn = emptyList(),
        )
        return OfflineAnimeEntry(anime, anime.offlineDetails().copy(userRating = 9), emptyList(), updatedAtMs = 0)
    }
}
