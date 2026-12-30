package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.RepositoryContent
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.PlaybackSelection
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceKey

class AnimeDetailsLoadCoordinatorTest {
    @Test
    fun detailsLoadDoesNotWaitForDeferredCacheAndCacheFailureKeepsTheResult() = runBlocking {
        var maintenanceStarted = false
        val summaries = mutableListOf<Anime>()
        val coordinator = AnimeDetailsLoadCoordinator(
            fetchAnimeWithVideos = {
                RepositoryContent(details() to emptyList(), cacheAfterLoad = {
                    maintenanceStarted = true
                    throw java.io.IOException("Disk full")
                })
            },
            fetchAnimeWithVideosByAlias = { error("unused") },
            resolveEffectiveRating = { _, rating, _ -> rating },
            saveAnimeSummary = summaries::add,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val loaded = coordinator.load(10) { false }
        assertEquals(10L, loaded.details.id)
        assertFalse(maintenanceStarted)
        assertTrue(summaries.isEmpty())
        coordinator.cache(loaded)
        assertTrue(maintenanceStarted)
        assertEquals(10L, summaries.single().id)
        assertEquals(10L, loaded.details.id)
    }

    @Test
    fun deferredCacheCancellationPropagates() = runBlocking {
        val loaded = LoadedAnimeDetails(
            details(), emptyList(), false, null,
            cacheAfterLoad = { throw CancellationException("cancelled") },
        )
        assertFailsWith<CancellationException> { coordinator().cache(loaded) }
        Unit
    }

    @Test
    fun explicitOfflineLoadNeverFetchesOnlineDetailsAndIgnoresOnlineSelection() = runBlocking {
        val online = video(id = 1, player = "CVH", dubbing = "Online")
        val local = video(id = 2, player = "Kodik", dubbing = "Downloaded", localPlaybackUrl = "file:///one.mp4")
        val coordinator = AnimeDetailsLoadCoordinator(
            fetchAnimeWithVideos = { error("Must not fetch online details") },
            fetchAnimeWithVideosByAlias = { error("Must not resolve aliases online") },
            fetchOfflineAnimeWithVideos = { RepositoryContent(details() to listOf(online, local)) },
            resolveEffectiveRating = { _, rating, trustRemote -> assertFalse(trustRemote); rating },
            saveAnimeSummary = {},
            ioDispatcher = Dispatchers.Unconfined,
        )
        val loaded = coordinator.load(10, animeAlias = "anime", offlineOnly = true) { true }
        assertTrue(loaded.offlineMode)
        assertEquals(local.groupKey, loaded.selectedVideoGroup)
    }

    @Test
    fun concurrentDetailsResponsesKeepTheirOwnOfflineOrigin() = runBlocking {
        val firstRequested = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val coordinator = AnimeDetailsLoadCoordinator(
            fetchAnimeWithVideos = { id ->
                if (id == 10L) {
                    firstRequested.complete(Unit)
                    releaseFirst.await()
                }
                RepositoryContent(details(animeId = id) to emptyList(), offlineFallback = id == 10L)
            },
            fetchAnimeWithVideosByAlias = { error("unused") },
            resolveEffectiveRating = { _, rating, _ -> rating },
            saveAnimeSummary = {},
            ioDispatcher = Dispatchers.Unconfined,
        )
        val offline = async { coordinator.load(10) { true } }
        firstRequested.await()
        val online = coordinator.load(20) { true }
        releaseFirst.complete(Unit)
        assertTrue(offline.await().offlineMode)
        assertFalse(online.offlineMode)
        assertEquals(20L, online.details.id)
    }

    @Test
    fun onlineLoadPublishesContentBeforeIndependentProgressSynchronization() = runBlocking {
        val events = mutableListOf<String>()
        val videos = listOf(
            video(id = 1, player = "Alloha", dubbing = "Voice A"),
            video(id = 2, player = "CVH", dubbing = "Voice B"),
        )
        val coordinator = coordinator(
            fetchAnimeWithVideos = {
                events += "fetch"
                details(userRating = 6) to videos
            },
            resolveEffectiveRating = { animeId, remoteRating, trustRemote ->
                events += "rating:$animeId:$remoteRating:$trustRemote"
                9
            },
        )

        val loaded = coordinator.load(animeId = 10) {
            events += "auth"
            true
        }

        assertEquals(
            listOf("fetch", "auth", "rating:10:6:true"),
            events,
        )
        assertEquals(9, loaded.details.userRating)
        assertEquals("CVH|Voice B", loaded.selectedVideoGroup)
        assertFalse(loaded.offlineMode)
    }

    @Test
    fun offlineLoadIgnoresUnavailableProgressGroupAndUsesFirstDownloadedGroup() = runBlocking {
        var trustedRemote = true
        val online = video(id = 1, player = "Alloha", dubbing = "Online")
        val downloaded = video(
            id = 2,
            player = "CVH",
            dubbing = "Downloaded",
            localPlaybackUrl = "file:///episode.mp4",
        )
        val coordinator = coordinator(
            fetchAnimeWithVideos = { details() to listOf(online, downloaded) },
            offlineFallback = true,
            resolveEffectiveRating = { _, rating, trustRemote ->
                trustedRemote = trustRemote
                rating
            },
        )

        val loaded = coordinator.load(animeId = 10) { true }

        assertTrue(loaded.offlineMode)
        assertEquals(downloaded.groupKey, loaded.selectedVideoGroup)
        assertFalse(trustedRemote)
    }

    @Test
    fun onlineLoadUsesProviderPriorityWithoutSavedSelection() = runBlocking {
        val first = video(id = 1, player = "Alloha", dubbing = "First")
        val second = video(id = 2, player = "CVH", dubbing = "Second")
        val coordinator = coordinator(
            fetchAnimeWithVideos = { details() to listOf(first, second) },
        )

        val loaded = coordinator.load(animeId = 10) { false }

        assertEquals(second.groupKey, loaded.selectedVideoGroup)
    }

    @Test
    fun onlineLoadRestoresPersistedVoiceAndSourceBeforeSiteDefault() = runBlocking {
        val default = video(id = 1, player = "Alloha", dubbing = "Voice A")
        val selected = video(id = 2, player = "Kodik", dubbing = "Voice B")
        val selection = PlaybackSelection(
            animeId = 10,
            groupKey = selected.groupKey,
            voiceKey = selected.matchingVoiceKey,
            sourceKey = selected.sourceSelectionKey,
            updatedAtMs = 100L,
        )
        val coordinator = coordinator(
            fetchAnimeWithVideos = { details() to listOf(default, selected) },
            readPlaybackSelection = { selection },
        )

        val loaded = coordinator.load(animeId = 10) { false }

        assertEquals(selected.groupKey, loaded.selectedVideoGroup)
        assertEquals(selected.groupKey, loaded.restoredVideoGroup)
    }

    @Test
    fun missingPersistedSourceRemainsPinnedUntilAnExplicitChoice() {
        val default = video(id = 1, player = "Alloha", dubbing = "Voice A")
        val sameVoice = video(id = 2, player = "CVH", dubbing = "Voice B")
        val unavailableSelection = PlaybackSelection(
            animeId = 10,
            groupKey = "Kodik|Voice B",
            voiceKey = sameVoice.matchingVoiceKey,
            sourceKey = "kodik.test|iframe",
            updatedAtMs = 100L,
        )

        assertEquals(
            unavailableSelection.groupKey,
            selectInitialVideoGroup(
                videos = listOf(default, sameVoice),
                offlineMode = false,
                playbackSelection = unavailableSelection,
            ),
        )
    }

    @Test
    fun initialSelectionIsEmptyWhenNoPlayableVideosRemain() {
        assertEquals(null, selectInitialVideoGroup(emptyList(), offlineMode = false))
        assertEquals(
            null,
            selectInitialVideoGroup(listOf(video(id = 1, player = "CVH", dubbing = "Voice")), offlineMode = true),
        )
    }

    @Test
    fun offlineLoadKeepsDownloadedDefaultWhenPersistedSourceIsOnlineOnly() {
        val downloaded = video(id = 1, player = "Offline", dubbing = "Voice A").copy(
            localPlaybackUrl = "file:///downloads/episode-1.mp4",
        )
        val onlineSelection = video(id = 2, player = "Kodik", dubbing = "Voice B")
        val selection = PlaybackSelection(
            animeId = 10,
            groupKey = onlineSelection.groupKey,
            voiceKey = onlineSelection.matchingVoiceKey,
            sourceKey = onlineSelection.sourceSelectionKey,
            updatedAtMs = 100L,
        )

        assertEquals(
            downloaded.groupKey,
            selectInitialVideoGroup(
                videos = listOf(downloaded, onlineSelection),
                offlineMode = true,
                playbackSelection = selection,
            ),
        )
    }

    @Test
    fun missingPersistedVoiceDoesNotTransferProviderToAnotherVoice() {
        val default = video(id = 1, player = "CVH", dubbing = "Voice A")
        val sameProviderDifferentVoice = video(id = 2, player = "Kodik", dubbing = "Voice B")
        val unavailableSelection = PlaybackSelection(
            animeId = 10,
            groupKey = "Kodik|Missing voice",
            voiceKey = "missing voice",
            sourceKey = sameProviderDifferentVoice.sourceSelectionKey,
            updatedAtMs = 100L,
        )

        assertEquals(
            unavailableSelection.groupKey,
            selectInitialVideoGroup(
                videos = listOf(default, sameProviderDifferentVoice),
                offlineMode = false,
                playbackSelection = unavailableSelection,
            ),
        )
    }

    @Test
    fun savedManualAllohaOverridesAutomaticCvhPriority() {
        val cvh = video(id = 1, player = "CVH", dubbing = "Voice")
        val alloha = video(id = 2, player = "Alloha", dubbing = "Voice")
        assertEquals(cvh.groupKey, selectInitialVideoGroup(listOf(alloha, cvh), offlineMode = false))
        assertEquals(alloha.groupKey, selectInitialVideoGroup(listOf(alloha, cvh), offlineMode = false,
            playbackSelection = alloha.toPlaybackSelection(100)))
    }

    @Test
    fun historyKeepsItsProviderEvenWhenAnotherOneHasHigherPriority() {
        val history = video(id = 1, player = "Alloha", dubbing = "Previous voice")
        val cvh = video(id = 2, player = "CVH", dubbing = "Previous voice")
        val other = video(id = 3, player = "CVH", dubbing = "Other voice")
        val videos = listOf(other, history, cvh)
        assertEquals(history.groupKey, resolveSelectedPlaybackGroup(videos, null, history.groupKey, other.groupKey))
        assertEquals(history.groupKey, resolveSelectedPlaybackGroup(videos, null, null, history.groupKey))
        assertEquals(history.groupKey, resolveSelectedPlaybackGroup(videos, history.toPlaybackSelection(100),
            history.groupKey, other.groupKey))
        assertEquals(history.groupKey, resolveSelectedPlaybackGroup(
            listOf(cvh, other), null, history.groupKey, other.groupKey,
        ))
        val downloadedHistory = history.copy(localPlaybackUrl = "file:///previous.mp4")
        assertEquals(history.groupKey, resolveSelectedPlaybackGroup(
            listOf(other.copy(localPlaybackUrl = "file:///other.mp4"), downloadedHistory, cvh),
            null, history.groupKey, other.groupKey, offlineMode = true,
        ))
    }

    @Test
    fun persistedSelectionWinsWhenHistoryRefreshReturnsAnOlderGroup() {
        val historyVideo = video(id = 1, player = "Alloha", dubbing = "Voice A")
        val selectedVideo = video(id = 2, player = "Kodik", dubbing = "Voice B")
        val selection = selectedVideo.toPlaybackSelection(updatedAtMs = 100L)

        assertEquals(
            selectedVideo.groupKey,
            resolveSelectedPlaybackGroup(
                videos = listOf(historyVideo, selectedVideo),
                playbackSelection = selection,
                progressGroupKey = historyVideo.groupKey,
                currentGroupKey = historyVideo.groupKey,
            ),
        )
    }

    @Test
    fun userSelectionMadeDuringHistoryRefreshCannotBeOverwritten() {
        val initialVideo = video(id = 1, player = "Alloha", dubbing = "Voice A")
        val staleSelection = video(id = 2, player = "CVH", dubbing = "Voice B")
        val latestSelection = video(id = 3, player = "Kodik", dubbing = "Voice C")

        assertEquals(
            latestSelection.groupKey,
            resolveSelectedPlaybackGroup(
                videos = listOf(initialVideo, staleSelection, latestSelection),
                playbackSelection = staleSelection.toPlaybackSelection(updatedAtMs = 100L),
                progressGroupKey = initialVideo.groupKey,
                currentGroupKey = latestSelection.groupKey,
                groupAtRefreshStart = initialVideo.groupKey,
            ),
        )
    }

    @Test
    fun aliasLoadUsesAliasEndpointAndCanonicalAnimeIdForRating() = runBlocking {
        val events = mutableListOf<String>()
        val coordinator = coordinator(
            fetchAnimeWithVideos = { error("numeric fetch must not run") },
            fetchAnimeWithVideosByAlias = { alias ->
                events += "alias:$alias"
                details(animeId = 42) to emptyList()
            },
            resolveEffectiveRating = { animeId, rating, _ ->
                events += "rating:$animeId"
                rating
            },
        )

        val loaded = coordinator.load(
            animeId = 0,
            animeAlias = "re-zero-4",
            isAuthenticated = { true },
        )

        assertEquals(42, loaded.details.id)
        assertEquals(listOf("alias:re-zero-4", "rating:42"), events)
    }

    @Test
    fun cacheWritesTheRatedAnimeSummary() = runBlocking {
        val saved = mutableListOf<Anime>()
        val coordinator = coordinator(saveAnimeSummary = saved::add)

        coordinator.cache(LoadedAnimeDetails(details(userRating = 8), emptyList(), false, null))

        assertEquals(1, saved.size)
        assertEquals(10L, saved.single().id)
        assertEquals(8, saved.single().userRating)
    }

    @Test
    fun cancellationFromRepositoryPropagates() = runBlocking {
        val coordinator = coordinator(
            fetchAnimeWithVideos = { throw CancellationException("cancelled") },
        )

        assertFailsWith<CancellationException> {
            coordinator.load(animeId = 10) { false }
        }
        Unit
    }

    private fun coordinator(
        fetchAnimeWithVideos: suspend (Long) -> Pair<AnimeDetails, List<VideoVariant>> = {
            details() to emptyList()
        },
        fetchAnimeWithVideosByAlias: suspend (String) -> Pair<AnimeDetails, List<VideoVariant>> = {
            details() to emptyList()
        },
        offlineFallback: Boolean = false,
        resolveEffectiveRating: suspend (Long, Int?, Boolean) -> Int? = { _, rating, _ -> rating },
        saveAnimeSummary: (Anime) -> Unit = {},
        readPlaybackSelection: (Long) -> PlaybackSelection? = { null },
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ): AnimeDetailsLoadCoordinator {
        return AnimeDetailsLoadCoordinator(
            fetchAnimeWithVideos = { RepositoryContent(fetchAnimeWithVideos(it), offlineFallback) },
            fetchAnimeWithVideosByAlias = { RepositoryContent(fetchAnimeWithVideosByAlias(it), offlineFallback) },
            resolveEffectiveRating = resolveEffectiveRating,
            saveAnimeSummary = saveAnimeSummary,
            readPlaybackSelection = readPlaybackSelection,
            ioDispatcher = ioDispatcher,
        )
    }

    private fun details(userRating: Int? = null, animeId: Long = 10): AnimeDetails {
        return AnimeDetails(
            id = animeId,
            title = "Anime $animeId",
            otherTitles = emptyList(),
            description = "",
            posterUrl = "poster-$animeId",
            backdropUrl = null,
            year = 2026,
            rating = null,
            userRating = userRating,
            views = 0,
            status = "",
            type = "",
            minAge = "",
            genreTags = emptyList(),
            genres = emptyList(),
            episodeSummary = "",
            episodeAired = 0,
            episodeCount = 0,
            nextEpisodeText = "",
            durationSeconds = 0,
            ratingDetails = RatingDetails(),
            studios = emptyList(),
            creators = emptyList(),
            original = "",
            commentsCount = 0,
            listsCount = 0,
            translations = emptyList(),
            relatedAnime = emptyList(),
            screenshots = emptyList(),
            blockedIn = emptyList(),
        )
    }

    private fun video(
        id: Long,
        player: String,
        dubbing: String,
        localPlaybackUrl: String = "",
    ): VideoVariant {
        return VideoVariant(
            id = id,
            animeId = 10,
            player = player,
            dubbing = dubbing,
            episode = "1",
            url = "https://example.test/$id",
            index = id.toInt(),
            durationSeconds = null,
            views = 0,
            localPlaybackUrl = localPlaybackUrl,
        )
    }

}
