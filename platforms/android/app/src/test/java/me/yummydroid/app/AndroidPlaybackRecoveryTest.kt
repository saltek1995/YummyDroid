package me.yummydroid.app

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.HistoryAnimeCacheStorage
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.PlaybackProgressStorage
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.RelatedAnime
import me.yummydroid.app.data.ResolvedPlayback
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.hasInternetConnection
import me.yummydroid.app.data.selectedOfflinePlayback
import me.yummydroid.app.player.playerSelection
import me.yummydroid.app.ui.profileNavigationApi
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class AndroidPlaybackRecoveryTest : OfflineGuestFixture() {
    @Test
    fun returningFromAnotherTitleRestoresTheOriginalEpisodeListAndQualityControls() = runBlocking {
        val first = saveEpisode()
        val high = saveEpisode("1080p")
        val second = record(episode().copy(id = 12, episode = "2", index = 2))
        val other = record(episode().copy(animeId = 200, id = 21))
        shadowOf(checkNotNull(app.getSystemService(ConnectivityManager::class.java))).clearAllNetworks()
        assertFalse(app.hasInternetConnection())
        AppSettingsStorage(app).save(defaults.copy(defaultQuality = PreferredQuality.P720))
        val site = OkHttpClient.Builder().addInterceptor { throw IOException("Offline fixture") }.build()
        val job = Job(coroutineContext.job)
        try {
            val runtime = YummyDroidRuntime(
                app, CoroutineScope(coroutineContext + job),
                api = profileNavigationApi { error("Unexpected API call") },
                siteResolver = { SiteDomainResolver(site, it) },
            )
            withTimeout(10_000) {
                val states = runtime.uiState
                states.first { !it.auth.loading && it.offlineEntries.readyListOrEmpty().size == 2 }
                runtime.openAnime(100)
                val title = states.first { it.details.readyDataOrNull()?.id == 100L }
                runtime.playVideoAt(title.videos.readyListOrEmpty().single { it.id == 11L }, 18_000L)
                states.first { it.playerStream.readyDataOrNull()?.url == first.playbackUrl }
                runtime.openAnime(other.animeId)
                states.first { it.details.readyDataOrNull()?.id == other.animeId }
                runtime.navigateBack()
                val returned = states.first {
                    it.route is AppRoute.Player && it.playerStream is LoadState.Ready && it.details !is LoadState.Loading
                }
                val route = assertIs<AppRoute.Player>(returned.route)
                assertEquals(100L, returned.details.readyDataOrNull()?.id)
                assertEquals(setOf(11L, 12L), returned.videos.readyListOrEmpty().map { it.id }.toSet())
                assertEquals("Anime 100", route.animeTitle)
                runtime.selectPlayerVideo(route.video.playerSelection(route.video, 18_000L, PreferredQuality.P1080, false))
                val changed = states.first { it.playerStream.readyDataOrNull()?.url == high.playbackUrl }
                val paused = assertIs<AppRoute.Player>(changed.route)
                assertEquals("Anime 100", paused.animeTitle)
                assertEquals(18_000L, paused.startPositionMs)
                assertFalse(paused.playWhenReady)
                runtime.selectPlayerVideo(paused.video.playerSelection(second, 18_000L, PreferredQuality.P1080, false))
                val advanced = states.first { it.playerStream.readyDataOrNull()?.url == second.localPlaybackUrl }
                assertEquals(second.id, assertIs<AppRoute.Player>(advanced.route).video.id)
                runtime.navigateBack()
                assertEquals(AppRoute.Details(100), states.value.route)
            }
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun onlyAConfirmedSuccessorReplacesThePlayerAndResetsThePreviousTitlesProgress() = withPlayer {
        val current = record(episode())
        val next = record(episode().copy(animeId = 200, id = 21))
        val order = listOf(100L, 200L).map { RelatedAnime(it, "Series", "", null, null, "", "", "", it == 100L) }
        val saved = watchHistoryProgress(100, 11, updatedAtMs = 5_000)
        state.value = state.value.copy(
            route = AppRoute.Details(100),
            details = LoadState.Ready(hostAnimeDetails(100).copy(relatedAnime = order)),
            videos = LoadState.Ready(listOf(current)),
            playbackProgress = saved, playbackHistory = listOf(saved),
        )
        actions.playVideoAt(current, 70_000L)
        val original = ready()
        actions.handlePlaybackEnded(current)
        val first = assertNotNull(state.first { it.nextTitleSuggestion != null }.nextTitleSuggestion)
        actions.dismissNextTitleSuggestion(first.requestId)
        actions.confirmNextTitleSuggestion(first.requestId)
        assertEquals(original.route, state.value.route)
        assertNull(state.value.nextTitleSuggestion)
        assertFalse(cached.isCompleted)

        actions.retryVideo()
        ready()
        actions.handlePlaybackEnded(current)
        val offer = assertNotNull(state.first { it.nextTitleSuggestion != null }.nextTitleSuggestion)
        actions.confirmNextTitleSuggestion(first.requestId)
        assertEquals(offer, state.value.nextTitleSuggestion)
        actions.confirmNextTitleSuggestion(offer.requestId)
        val started = ready()
        assertEquals(next.localPlaybackUrl, started.playerStream.readyDataOrNull()?.url)
        val route = assertIs<AppRoute.Player>(started.route)
        assertEquals("Anime 200", route.animeTitle)
        assertEquals(0L, route.startPositionMs)
        assertEquals(listOf(AppRoute.Details(100), AppRoute.Details(200)), started.navigationBackStack.map { it.route })
        assertNull(started.playbackProgress)
        assertTrue(started.playbackHistory.isEmpty())
        assertNull(started.nextTitleSuggestion)
        assertEquals(200L, cached.await().details.id)
        actions.handlePlaybackEnded(next)
        assertEquals(200L to false, opened.await())
    }

    @Test
    fun terminalErrorAfterRecoveryRejectsLateCommandsAndRetriesAtThePausedPosition() = withPlayer {
        val video = episode().copy(player = "CVH")
        actions.playVideoAt(video, 4_000)
        val first = assertNotNull(ready().playerStream.readyDataOrNull())
        actions.fallbackPlaybackSource(video, 12_000, PlaybackFailure(
            PlaybackFailureKind.SourceUnavailable, playbackGeneration = first.playbackGeneration,
        ))
        waitingForRetry.await()
        actions.updatePendingRecoveryPosition(video, 31_000)
        actions.updatePendingRecoveryIntent(video, false)
        resumeRetry.complete(Unit)
        val recovered = ready()
        val generation = assertNotNull(recovered.playerStream.readyDataOrNull()).playbackGeneration
        assertTrue(generation > first.playbackGeneration)
        val paused = assertIs<AppRoute.Player>(recovered.route)
        assertFalse(paused.playWhenReady)
        assertEquals(31_000L, paused.startPositionMs)
        actions.fallbackPlaybackSource(video, -1, PlaybackFailure(
            PlaybackFailureKind.PlayerError, message = "file:///private/session", playbackGeneration = generation,
        ))
        assertEquals("Playback failed", assertIs<LoadState.Error>(state.value.playerStream).message)
        assertEquals(listOf("Playback failed"), notices)
        actions.updatePendingRecoveryIntent(video, true)
        actions.updatePendingRecoveryPosition(video, 0)
        actions.retryVideo()
        val retried = ready()
        assertEquals(paused, retried.route)
        actions.fallbackPlaybackSource(video, 0, PlaybackFailure(
            PlaybackFailureKind.PlayerError, playbackGeneration = generation,
        ))
        assertEquals(retried.playerStream, state.value.playerStream)
        assertEquals(1, notices.size)
        assertEquals(listOf(video, video, video), resolved)
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun aSourceResolvedAfterDisconnectionUsesTheLocalFileThatFitsTheDisplay() = withPlayer {
        val low = saveEpisode("720p")
        val recording = record(episode(), "1080p")
        state.value = state.value.copy(videos = LoadState.Ready(listOf(recording)))
        val release = CompletableDeferred<Unit>()
        val resolving = CompletableDeferred<Unit>()
        beforeResolution = { resolving.complete(Unit); release.await() }
        actions.restorePlayer(AppRoute.Player(episode(), "Local", 12_000, playWhenReady = false))
        resolving.await()
        state.value = state.value.copy(forcedOfflineMode = true)
        release.complete(Unit)
        val result = ready()
        val route = assertIs<AppRoute.Player>(result.route)
        assertEquals(low.playbackUrl, result.playerStream.readyDataOrNull()?.url)
        assertEquals(12_000L, route.startPositionMs)
        assertFalse(route.playWhenReady)
        assertTrue(route.video.isOfflineAvailable)
        assertEquals(0, metadataRequests)
    }

    @Test
    fun frameQualityFollowsTheTitleAndPreservesThePausedInput() = withPlayer {
        val video = episode().copy(player = "Yummy")
        val route = AppRoute.Player(video, "Series", 24_000, PreferredQuality.P1080, playWhenReady = false)
        val frame = ResolvedVideoStream(
            "https://example.invalid/frame", "text/html", emptyMap(), playbackGeneration = 17,
            provider = me.yummydroid.app.data.PlaybackProvider.Yummy, runtimeMetadataResolved = true,
        )
        val initial = state.value.copy(route = route, playerStream = LoadState.Ready(frame))
        state.value = initial
        val selection = video.playerSelection(video, 24_000, PreferredQuality.P720, false)
        assertTrue(actions.selectFrameSelection(selection, 17))
        assertEquals(initial.copy(route = route.copy(preferredQuality = PreferredQuality.P720)), state.value)
        assertFalse(actions.selectFrameSelection(selection.copy(quality = PreferredQuality.P480), 16))
        assertTrue(resolved.isEmpty())
        val next = video.copy(id = 12, episode = "2", index = 2)
        actions.playVideoAt(next, 0)
        assertEquals(PreferredQuality.P720, assertIs<AppRoute.Player>(ready().route).preferredQuality)
        assertEquals(listOf(next), resolved)
        state.value = initial
        assertTrue(actions.selectFrameSelection(selection.copy(quality = PreferredQuality.Auto), 17))
        assertEquals(route.copy(preferredQuality = PreferredQuality.Auto), state.value.route)
        actions.playVideoAt(video, 12_000)
        assertEquals(PreferredQuality.Auto, assertIs<AppRoute.Player>(ready().route).preferredQuality)
    }

    @Test
    fun frameVoiceKeepsThePausedEpisodeAndRejectsLateCommandsFromTheOldStudio() = withPlayer {
        val first = episode().copy(
            player = "Yummy", playerId = 9, dubbing = "Studio A",
            url = "https://yummyplayer.me/player/100/1?default_audio=42",
        )
        val second = first.copy(id = 12, dubbing = "Studio B", url = first.url.replace("42", "73"))
        val route = AppRoute.Player(first, "Series", 4_000, PreferredQuality.P720)
        val frame = ResolvedVideoStream(
            first.url, "text/html", mapOf("Referer" to "https://example.invalid/"),
            maxVideoHeight = 1080, skipPlaybackProbe = true, runtimeMetadataResolved = true,
            provider = me.yummydroid.app.data.PlaybackProvider.Yummy, playbackGeneration = 17,
        )
        val initial = state.value.copy(
            route = route, playerStream = LoadState.Ready(frame), selectedVideoGroup = first.groupKey,
            videos = LoadState.Ready(listOf(first, second)),
        )
        val switch = first.playerSelection(second, 24_000, PreferredQuality.P720, false)
        state.value = initial.copy(videos = LoadState.Ready(listOf(first)))
        assertFalse(actions.selectFrameSelection(switch, 17))
        state.value = initial.copy(forcedOfflineMode = true)
        assertFalse(actions.selectFrameSelection(switch, 17))
        state.value = initial.copy(route = route.copy(resumeChoicePositionMs = 8_000))
        assertFalse(actions.selectFrameSelection(switch, 17))
        state.value = initial.copy(playerStream = LoadState.Ready(frame.copy(playbackGeneration = 0)))
        assertFalse(actions.selectFrameSelection(switch, 0))
        state.value = initial
        assertFalse(actions.selectFrameSelection(switch, 16))
        assertNull(session.manualSourceKey(second))
        assertEquals(initial, state.value)

        state.value = initial.copy(playbackMetadataLoading = true)
        assertTrue(actions.selectFrameSelection(switch, 17))
        val changed = initial.copy(
            route = route.copy(video = second, startPositionMs = 24_000, playWhenReady = false),
            selectedVideoGroup = second.groupKey, playerStream = LoadState.Ready(frame.copy(url = second.url)),
        )
        assertEquals(changed, state.value)
        assertEquals(second.sourceSelectionKey, session.manualSourceKey(second))
        assertFalse(actions.selectFrameSelection(switch, 17))
        session.savePlaybackCheckpoint(PlaybackCheckpoint(first, 17, 5_000, true))
        assertEquals(changed, state.value)
        assertTrue(resolved.isEmpty())
        assertEquals(0, metadataRequests)
    }

    @Test
    fun frameChangeCannotOverrideAResumePromptOrAnotherSource() = withPlayer {
        val video = episode().copy(player = "Yummy")
        val frame = ResolvedVideoStream(
            "https://example.invalid/frame", "text/html", emptyMap(), playbackGeneration = 7,
            provider = me.yummydroid.app.data.PlaybackProvider.Yummy,
        )
        val route = AppRoute.Player(video, "Series")
        val selection = video.playerSelection(video, 12_000, PreferredQuality.P720, false)
        val initial = state.value.copy(route = route, playerStream = LoadState.Ready(frame))
        state.value = initial.copy(route = route.copy(resumeChoicePositionMs = 12_000))
        assertFalse(actions.selectFrameSelection(selection, 7))
        state.value = initial
        assertFalse(actions.selectFrameSelection(selection.copy(video = video.copy(player = "CVH")), 7))
        assertEquals(initial, state.value)
        state.value = initial.copy(playerStream = LoadState.Ready(frame.copy(mimeType = "video/mp4")))
        assertFalse(actions.selectFrameSelection(selection, 7))
        assertTrue(resolved.isEmpty())
    }

    @Test
    fun restoredResumeChoiceAcceptsOneAnswerAndRejectsAnInterveningQualityChange() = withPlayer {
        val video = record(episode())
        val pending = AppRoute.Player(video, "Local", resumeChoicePositionMs = 23_000, playWhenReady = false)
        actions.restorePlayer(pending)
        val restored = ready()
        actions.selectPlayerVideo(video.playerSelection(video, 0, PreferredQuality.P720, true))
        assertEquals(restored.route, state.value.route)
        actions.choosePlayerResumePosition(23_000)
        actions.choosePlayerResumePosition(0)
        assertEquals(pending.copy(startPositionMs = 23_000, resumeChoicePositionMs = null), state.value.route)
        assertEquals(restored.playerStream, state.value.playerStream)
    }

    @Test
    fun queuedGuestHistoryPublishesTheLatestPositionOnlyToTheSameSession() = withPlayer {
        val video = record(episode())
        state.value = state.value.copy(route = AppRoute.Details(100), details = LoadState.Ready(hostAnimeDetails(100)))
        actions.playVideo(video)
        ready()
        actions.savePlaybackProgress(video, 10_000, 180_000)
        actions.savePlaybackProgress(video, 30_000, 180_000)
        assertTrue(state.value.playbackHistory.isEmpty())
        state.value = state.value.copy(route = AppRoute.Details(100))
        delivery.awaitRecorded()
        assertEquals(30_000L, state.value.playbackHistory.single().positionMs)
        assertEquals(30_000L, saved.last().positionMs)

        actions.playVideo(video)
        ready()
        actions.savePlaybackProgress(video, 45_000, 180_000)
        val publications = saved.size
        state.value = state.value.copy(
            route = AppRoute.Details(100), playbackHistory = emptyList(), contentSessionRevision = 1,
        )
        delivery.awaitRecorded()
        assertTrue(state.value.playbackHistory.isEmpty())
        assertEquals(publications, saved.size)
        assertEquals(45_000L, progress.readForProfile(null, 100).single().positionMs)
    }

    private fun record(video: VideoVariant, quality: String = "720p"): VideoVariant {
        installEpisode(video, quality)
        return checkNotNull(OfflineAnimeStorage(app).read(video.animeId)).downloadedVariants.single { it.id == video.id }
    }

    private fun withPlayer(test: suspend Player.() -> Unit) = withIsolatedWidgetHistory { Player(this).test() }

    private inner class Player(scope: CoroutineScope) {
        val state = MutableStateFlow(YummyDroidUiState())
        val saved = mutableListOf<PlaybackProgress>()
        val notices = mutableListOf<String>()
        val resolved = mutableListOf<VideoVariant>()
        val waitingForRetry = CompletableDeferred<Unit>()
        val resumeRetry = CompletableDeferred<Unit>()
        val opened = CompletableDeferred<Pair<Long, Boolean>>()
        val cached = CompletableDeferred<LoadedAnimeDetails>()
        var metadataRequests = 0
        var beforeResolution: suspend () -> Unit = {}
        val progress = PlaybackProgressStorage(app)
        val delivery = ClientProgressDelivery()
        private val storage = HistoryAnimeCacheStorage(app)
        private val repository = YummyAnimeRepository(
            api = profileNavigationApi { error("Unexpected API call") }, context = app, isNetworkAvailable = { false },
        )
        private val current = { state.value }
        private val update: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit = { state.value = it(state.value) }
        private val retry: CaptchaRetry = { _, _ -> false }
        private val history = createWatchHistoryCoordinator(progress, storage, repository, delivery)
        private val operations = LatestStateOperationCoordinator()
        private val cache = ProfilePlaybackHistoryCache()
        private val browse = BrowseContentCoordinator(
            scope, current, update, { error("Unexpected catalog lookup") }, { emptyList() }, { emptyList() },
            history, operations, retry, { "Offline" }, { 0L },
        )
        private val marks = AnimeMarkCoordinator(
            scope, current, update, repository.titleMarkActions, { null }, retry, {}, {}, {},
        )
        private val displayContext = object : ContextWrapper(app) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.WINDOW_SERVICE) null else super.getSystemService(name)
        }
        val session = PlaybackSessionCoordinator(
            scope, PlaybackSourceCoordinator(
                resolveLocalStream = { checkNotNull(it.selectedOfflinePlayback()).stream },
                resolveBestPlayback = { candidates, _, _, _ ->
                    val video = candidates.single()
                    resolved.add(video)
                    beforeResolution()
                    ResolvedPlayback(video, ResolvedVideoStream("https://fixture.invalid/stream", null, emptyMap()))
                },
                couldNotSelectSourceMessage = { "No source" },
            ),
            current, update, { playback, _, _ -> metadataRequests++; playback },
            { "https://fixture.invalid" }, { "Offline" }, { "Timeout" }, { throw it },
            recoveryDelay = { waitingForRetry.complete(Unit); resumeRetry.await() },
            screenHeightPx = { playbackScreenHeightPx(displayContext) },
        )
        val actions = PlaybackActionRuntime(
            scope, repository, session, marks,
            PlaybackHistoryStateRuntime(
                scope, state, progress, history, delivery, operations, cache, { _, _ -> error("Guest upload") },
                retry, { false },
            ),
            progress, storage, delivery, cache, browse, current, update,
            updateCachedPlaybackProgress = { sample, _ -> saved.add(sample) }, clearCachedPlaybackProgress = {},
            isActiveProfile = { false }, requestCaptchaRetry = retry,
            playbackFailureReason = { it.userMessage({ "Playback failed" }, { "Timeout" }) },
            openAnime = { id, push -> opened.complete(id to push) }, showNotice = { notices.add(it) },
            loadNextAnime = { id, _ ->
                val (details, videos) = repository.getOfflineAnimeWithVideos(id).value
                LoadedAnimeDetails(details, videos, offlineMode = true)
            },
            cacheLoadedAnime = { cached.complete(it) },
        )

        suspend fun ready() = state.first { it.playerStream is LoadState.Ready }
    }
}
