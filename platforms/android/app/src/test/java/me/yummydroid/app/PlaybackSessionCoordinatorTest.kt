package me.yummydroid.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.PlaybackHttpException
import me.yummydroid.app.data.ResolvedPlayback
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant

class PlaybackSessionCoordinatorTest {
    @Test
    fun rejectedCachedProfileClosesReadyPlayerAndIgnoresLateCallbacks() = runBlocking {
        val selected = video(1, 10, "CVH")
        val release = CompletableDeferred<Unit>()
        lateinit var metadata: Job
        val harness = harness(
            initialState = YummyDroidUiState(
                auth = AuthUiState(profile = UserProfile(1, "Cached", ""), loading = true),
                route = AppRoute.Details(selected.animeId),
            ),
            resolvePlaybackMetadata = { playback, _, _ ->
                metadata = currentCoroutineContext().job
                withContext(NonCancellable) { release.await() }
                playback.copy(stream = playback.stream.copy(maxVideoHeight = 1080))
            },
        )
        try {
            harness.coordinator.play(request(selected))
            assertIs<LoadState.Ready<*>>(harness.state.playerStream)
            assertTrue(harness.state.playbackMetadataLoading)
            harness.update { it.copy(
                playerNotice = PlayerNotice(1, "Previous source"),
                nextTitleSuggestion = NextTitleSuggestion(2, selected.animeId, 20, "Next"),
            ) }

            harness.coordinator.onViewerChanged()
            harness.update { it.withEndedProfileSession(it.settings).withContentContextTransition(it) }
            val guest = harness.state
            assertEquals(AppRoute.Home, guest.route)
            assertTrue(guest.navigationBackStack.isEmpty())
            assertIs<LoadState.Loading>(guest.playerStream)
            assertNull(guest.playerNotice)
            assertNull(guest.nextTitleSuggestion)
            assertFalse(guest.playbackMetadataLoading)
            assertFalse(guest.acceptsPlaybackCompletion(selected))
            assertTrue(metadata.isCancelled)
            release.complete(Unit)
            withTimeout(1_000) { metadata.join() }
            assertEquals(PlaybackFailureOutcome.Ignored, harness.coordinator.handlePlaybackFailure(
                selected, 5_000L, PlaybackFailure(PlaybackFailureKind.PlayerError), "Old failure",
            ))
            assertEquals(guest, harness.state)
        } finally {
            release.complete(Unit)
            harness.close()
        }
    }

    @Test
    fun changingViewerDuringResolutionLeavesPlayerAndRejectsLateResultForSameEpisode() = runBlocking {
        val selected = video(1, 10, "CVH")
        val release = CompletableDeferred<Unit>()
        lateinit var firstResolution: Job
        var calls = 0
        val harness = harness(
            initialState = YummyDroidUiState(auth = AuthUiState(profile = UserProfile(1, "First", ""))),
            resolveBestPlayback = { _, _, _, _ ->
                val call = ++calls
                if (call == 1) {
                    firstResolution = currentCoroutineContext().job
                    withContext(NonCancellable) { release.await() }
                }
                ResolvedPlayback(selected, stream("https://stream.test/$call.m3u8"))
            },
        )
        try {
            harness.coordinator.play(request(selected))
            assertIs<AppRoute.Player>(harness.state.route)
            assertIs<LoadState.Loading>(harness.state.playerStream)
            harness.coordinator.onViewerChanged()
            harness.update { it.withSignedInProfile(UserProfile(2, "Second", "")).withContentContextTransition(it) }
            assertTrue(firstResolution.isCancelled)
            assertEquals(AppRoute.Home, harness.state.route)
            assertTrue(harness.state.navigationBackStack.isEmpty())
            harness.coordinator.updatePendingPlaybackPosition(selected, 7_000L)
            harness.coordinator.updatePendingPlaybackIntent(selected, false)
            assertEquals(AppRoute.Home, harness.state.route)

            harness.coordinator.play(request(selected))
            val replacement = harness.state
            assertEquals("https://stream.test/2.m3u8", replacement.playerStream.readyDataOrNull()?.url)
            release.complete(Unit)
            withTimeout(1_000) { firstResolution.join() }
            assertEquals(replacement, harness.state)
        } finally {
            release.complete(Unit)
            harness.close()
        }
    }

    @Test
    fun verifyingOrSigningInToSameProfilePreservesPendingAndReadyPlayer() {
        val selected = video(1, 10, "CVH")
        val profile = UserProfile(1, "Cached", "")
        val verified = profile.copy(nickname = "Verified")
        val release = CompletableDeferred<Unit>()
        val harness = harness(
            initialState = YummyDroidUiState(auth = AuthUiState(profile = profile, loading = true)),
            resolveBestPlayback = { _, _, _, _ ->
                release.await()
                ResolvedPlayback(selected, stream("https://stream.test/active.m3u8"))
            },
        )
        try {
            harness.coordinator.play(request(selected, startPositionMs = 5_000L, playWhenReady = false))
            val pending = harness.state
            harness.update { it.copy(auth = AuthUiState(profile = verified)).withContentContextTransition(it) }
            assertEquals(pending.route, harness.state.route)
            assertIs<LoadState.Loading>(harness.state.playerStream)
            release.complete(Unit)
            val ready = harness.state
            assertIs<LoadState.Ready<*>>(ready.playerStream)
            harness.update { it.withSignedInProfile(verified).withContentContextTransition(it) }
            assertEquals(ready.route, harness.state.route)
            assertEquals(ready.navigationBackStack, harness.state.navigationBackStack)
            assertEquals(ready.playerStream, harness.state.playerStream)
            assertTrue(harness.state.acceptsPlaybackCompletion(selected))
        } finally {
            harness.close()
        }
    }

    @Test
    fun subscriptionChangeDuringResolutionPreservesTheNewFlagAndAcceptsSuccessOrFailure() = runBlocking {
        for (fail in listOf(false, true)) {
            val selected = video(1, 10, "CVH")
            val release = CompletableDeferred<Unit>()
            val harness = harness(
                initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
                resolveBestPlayback = { _, _, _, _ ->
                    release.await()
                    if (fail) error("resolution failed")
                    ResolvedPlayback(selected, stream("https://stream.test/master.m3u8"))
                },
            )
            try {
                harness.coordinator.play(request(selected))
                assertIs<LoadState.Loading>(harness.state.playerStream)
                harness.update { it.withConfirmedVideoSubscription(selected, true) }
                release.complete(Unit)
                yield()
                if (fail) assertIs<LoadState.Error>(harness.state.playerStream)
                else assertIs<LoadState.Ready<*>>(harness.state.playerStream)
                assertTrue(assertIs<AppRoute.Player>(harness.state.route).video.subscribed)
            } finally {
                harness.close()
            }
        }
    }

    @Test
    fun rapidSourceAndVoiceChangesCancelEveryPreviousSwitchAndMetadataLoad() = runBlocking {
        val original = video(1, 10, "CVH")
        val slowSource = video(2, 10, "Kodik")
        val slowVoice = video(3, 10, "Alloha").copy(dubbing = "Another voice")
        val latest = video(4, 10, "CVH").copy(dubbing = "Latest voice")
        val metadata = PendingPlaybackCheck()
        val source = PendingPlaybackCheck()
        val voice = PendingPlaybackCheck()
        val pending = listOf(metadata, source, voice)
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(original, slowSource, slowVoice, latest))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val selected = candidates.single()
                when (selected) {
                    slowSource -> source.awaitRelease()
                    slowVoice -> voice.awaitRelease { error("Superseded voice check failed") }
                }
                ResolvedPlayback(selected, stream("https://stream.test/${selected.id}.m3u8"))
            },
            resolvePlaybackMetadata = { playback, _, _ ->
                if (playback.video == original) metadata.awaitRelease()
                playback.copy(stream = playback.stream.copy(maxVideoHeight = 1080))
            },
        )
        try {
            harness.coordinator.play(request(original))
            assertTrue(metadata.job?.isActive == true)
            harness.coordinator.play(request(slowSource))
            assertTrue(metadata.job?.isCancelled == true)
            harness.coordinator.play(request(slowVoice))
            assertTrue(source.job?.isCancelled == true)
            harness.coordinator.play(request(latest, startPositionMs = 56_000L))
            assertTrue(voice.job?.isCancelled == true)

            assertTrue(pending.none { it.finished.isCompleted }, "The latest choice must not wait for old work to finish")
            val accepted = harness.state
            assertEquals(latest, assertIs<AppRoute.Player>(accepted.route).video)
            assertEquals(56_000L, assertIs<AppRoute.Player>(accepted.route).startPositionMs)
            assertEquals("https://stream.test/4.m3u8", accepted.playerStream.readyDataOrNull()?.url)
            assertEquals(1080, accepted.playerStream.readyDataOrNull()?.maxVideoHeight)
            assertFalse(accepted.playbackMetadataLoading)
            // Complete old work in reverse order, including both success and failure.
            for (check in pending.asReversed()) {
                check.releaseAndAwait()
                assertEquals(accepted, harness.state)
            }
        } finally {
            pending.forEach { it.release() }
            harness.close()
        }
    }

    @Test
    fun canReturnToWorkingSourceWhileCancelledSourceOrVoiceCheckIsStillPending() = runBlocking {
        for (changeVoice in listOf(false, true)) {
            assertReturnToWorkingSource(changeVoice, lateFailure = false)
            assertReturnToWorkingSource(changeVoice, lateFailure = true)
        }
    }

    private suspend fun assertReturnToWorkingSource(changeVoice: Boolean, lateFailure: Boolean) {
        val working = video(1, 10, "CVH")
        val broken = video(2, 10, "Kodik").let {
            if (changeVoice) it.copy(dubbing = "AnimeVost") else it
        }
        val pending = PendingPlaybackCheck()
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(working, broken))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val selected = candidates.single()
                if (selected == broken) {
                    pending.awaitRelease {
                        if (lateFailure) error("Late provider failure")
                        ResolvedPlayback(selected, stream("https://broken.test/old.m3u8"))
                    }
                } else {
                    ResolvedPlayback(selected, stream("https://working.test/master.m3u8"))
                }
            },
        )
        try {
            harness.coordinator.play(request(working))
            harness.coordinator.play(request(broken))
            assertIs<LoadState.Loading>(harness.state.playerStream)
            harness.coordinator.play(request(working, startPositionMs = 42_000L))

            assertFalse(pending.finished.isCompleted)
            val accepted = harness.state
            assertEquals(working, assertIs<AppRoute.Player>(accepted.route).video)
            assertEquals(42_000L, assertIs<AppRoute.Player>(accepted.route).startPositionMs)
            assertEquals("https://working.test/master.m3u8", accepted.playerStream.readyDataOrNull()?.url)
            pending.releaseAndAwait()
            assertEquals(accepted, harness.state)
        } finally {
            pending.release()
            harness.close()
        }
    }

    private class PendingPlaybackCheck {
        private val released = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        var job: Job? = null
            private set

        suspend fun awaitRelease() = awaitRelease { Unit }

        suspend fun <T> awaitRelease(result: () -> T): T {
            job = currentCoroutineContext().job
            try {
                withContext(NonCancellable) { released.await() }
                return result()
            } finally {
                finished.complete(Unit)
            }
        }

        fun release() {
            released.complete(Unit)
        }

        suspend fun releaseAndAwait() {
            release()
            finished.await()
            yield()
        }
    }

    @Test
    fun resetAndRetryDoesNotWaitForPreviousCheckOfTheSameSource() = runBlocking {
        val selected = video(1, 10, "CVH")
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
            resolveBestPlayback = { _, _, _, _ ->
                if (++calls == 1) withContext(NonCancellable) { release.await() }
                ResolvedPlayback(selected, stream("https://stream.test/attempt-$calls.m3u8"))
            },
        )
        try {
            harness.coordinator.play(request(selected))
            harness.coordinator.resetRuntime()
            harness.coordinator.play(request(selected, startPositionMs = 12_000L))
            assertEquals(2, calls)
            assertEquals("https://stream.test/attempt-2.m3u8", harness.state.playerStream.readyDataOrNull()?.url)
            val accepted = harness.state
            release.complete(Unit)
            yield()
            assertEquals(accepted, harness.state)
        } finally {
            release.complete(Unit)
            harness.close()
        }
    }

    @Test
    fun metadataRetryPreservesPlaybackAndRejectsDuplicateRequests() = runBlocking {
        val selected = video(1, 10, "CVH")
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
            onMetadataFailure = { assertEquals("metadata", it.message) },
            resolvePlaybackMetadata = { playback, _, _ ->
                if (++calls == 1) error("metadata")
                release.await()
                playback.copy(stream = playback.stream.copy(maxVideoHeight = 1080))
            },
        )
        try {
            harness.coordinator.play(request(selected))
            val route = harness.state.route
            val stream = requireNotNull(harness.state.playerStream.readyDataOrNull())
            assertTrue(harness.state.playbackMetadataFailed)
            harness.coordinator.retryMetadata()
            harness.coordinator.retryMetadata()
            assertTrue(harness.state.playbackMetadataLoading)
            assertFalse(harness.state.playbackMetadataFailed)
            assertEquals(2, calls)
            release.complete(Unit)
            yield()
            assertEquals(route, harness.state.route)
            assertEquals(stream.copy(maxVideoHeight = 1080), harness.state.playerStream.readyDataOrNull())
            assertFalse(harness.state.playbackMetadataLoading)
            harness.coordinator.retryMetadata()
            assertEquals(2, calls)
        } finally {
            release.complete(Unit)
            harness.close()
        }
    }

    @Test
    fun newMetadataLoadDoesNotWaitForCancelledEnrichmentOfTheSameSource() = runBlocking {
        val selected = video(1, 10, "CVH")
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
            resolvePlaybackMetadata = { playback, _, _ ->
                val height = if (++calls == 1) {
                    withContext(NonCancellable) { release.await() }
                    720
                } else 1080
                playback.copy(stream = playback.stream.copy(maxVideoHeight = height))
            },
        )
        try {
            harness.coordinator.play(request(selected))
            assertTrue(harness.state.playbackMetadataLoading)
            harness.coordinator.resetRuntime()
            harness.coordinator.play(request(selected))
            assertEquals(2, calls)
            assertEquals(1080, harness.state.playerStream.readyDataOrNull()?.maxVideoHeight)
            assertFalse(harness.state.playbackMetadataLoading)
            val accepted = harness.state
            release.complete(Unit)
            yield()
            assertEquals(accepted, harness.state)
        } finally {
            release.complete(Unit)
            harness.close()
        }
    }

    @Test
    fun playPreservesStateTransitionOrderAndEnrichesAcceptedStream() {
        val video = video(id = 1, animeId = 10, player = "CVH")
        val initialStream = stream("https://stream.test/master.m3u8")
        val enrichedStream = initialStream.copy(maxVideoHeight = 1080)
        val events = mutableListOf<String>()
        val harness = harness(
            initialState = YummyDroidUiState(
                route = AppRoute.Details(video.animeId),
                videos = LoadState.Ready(listOf(video)),
            ),
            resolveBestPlayback = { candidates, _, _, waitForRuntimeSubtitles ->
                events += "resolve:$waitForRuntimeSubtitles"
                ResolvedPlayback(candidates.single(), initialStream)
            },
            resolvePlaybackMetadata = { playback, candidates, quality ->
                events += "metadata:${candidates.size}:$quality"
                playback.copy(stream = enrichedStream)
            },
            cachedSiteBaseUrl = { "https://site.test" },
        )

        harness.coordinator.play(
            request(
                video = video,
                startPositionMs = -1L,
                resumeChoicePositionMs = -2L,
                preferredQuality = PreferredQuality.P1080,
            ),
        )

        val route = assertIs<AppRoute.Player>(harness.state.route)
        assertEquals(0L, route.startPositionMs)
        assertNull(route.resumeChoicePositionMs)
        assertEquals(video, route.video)
        assertEquals("https://site.test", harness.state.siteBaseUrl)
        assertEquals(video.groupKey, harness.state.selectedVideoGroup)
        assertEquals(enrichedStream.copy(playbackGeneration = 1L), harness.state.playerStream.readyDataOrNull())
        assertFalse(harness.state.playbackMetadataLoading)
        assertEquals(listOf(AppRoute.Details(video.animeId)), harness.state.navigationBackStack.map { it.route })
        assertEquals(listOf("resolve:false", "metadata:1:P1080"), events)

        val playerStates = harness.states.filter { it.route is AppRoute.Player }
        assertTrue(playerStates.first().playerStream is LoadState.Loading)
        assertTrue(playerStates.any { it.playerStream.readyDataOrNull() == initialStream.copy(playbackGeneration = 1L) })
        assertTrue(playerStates.any { it.playbackMetadataLoading })
        assertEquals(enrichedStream.copy(playbackGeneration = 1L), playerStates.last().playerStream.readyDataOrNull())
        harness.close()
    }

    @Test
    fun castLoadCanOpenPlayerWithoutStartingPlayback() {
        val video = video(id = 1, animeId = 10, player = "CVH")
        val harness = harness(
            initialState = YummyDroidUiState(
                route = AppRoute.Details(video.animeId),
                videos = LoadState.Ready(listOf(video)),
            ),
        )

        harness.coordinator.play(request(video = video, playWhenReady = false))

        val route = assertIs<AppRoute.Player>(harness.state.route)
        assertFalse(route.playWhenReady)
        assertEquals(video, route.video)
        harness.close()
    }

    @Test
    fun forcedOfflineModeReplacesOnlineRouteWithDownloadedVariant() {
        val online = video(id = 1, animeId = 10, player = "CVH")
        val offline = online.copy(localPlaybackUrl = "file:///episode-1.mp4")
        var providerCalls = 0
        val harness = harness(
            initialState = YummyDroidUiState(
                forcedOfflineMode = true,
                videos = LoadState.Ready(listOf(online, offline)),
            ),
            resolveLocalStream = { stream(it.localPlaybackUrl) },
            resolveBestPlayback = { _, _, _, _ ->
                providerCalls += 1
                error("Provider resolution must not run in this test")
            },
        )

        harness.coordinator.play(request(video = online))

        assertEquals(offline, assertIs<AppRoute.Player>(harness.state.route).video)
        assertEquals("file:///episode-1.mp4", harness.state.playerStream.readyDataOrNull()?.url)
        assertEquals(0, providerCalls)
        harness.close()
    }

    @Test
    fun forcedOfflineModeReportsUnavailableEpisodeWithoutResolvingProvider() {
        val online = video(id = 1, animeId = 10, player = "CVH")
        var resolverCalled = false
        val harness = harness(
            initialState = YummyDroidUiState(
                forcedOfflineMode = true,
                videos = LoadState.Ready(listOf(online)),
            ),
            resolveBestPlayback = { _, _, _, _ ->
                resolverCalled = true
                error("Provider resolution must not run")
            },
            offlineUnavailableMessage = { "Unavailable offline" },
        )

        harness.coordinator.play(request(video = online))

        assertFalse(resolverCalled)
        assertEquals("Unavailable offline", harness.state.offlineDownload.message)
        assertEquals("Unavailable offline", assertIs<LoadState.Error>(harness.state.playerStream).message)
        harness.close()
    }

    @Test
    fun offlinePlaybackCannotSubstituteAnotherProviderOrVoice() {
        val online = video(1, 10, "CVH")
        val downloaded = online.copy(id = 2, player = "Kodik", dubbing = "AnimeVost", localPlaybackUrl = "file:///one.mp4")
        val harness = harness(
            initialState = YummyDroidUiState(forcedOfflineMode = true, videos = LoadState.Ready(listOf(online, downloaded))),
            resolveLocalStream = { error("Offline playback must construct a local stream directly") },
            resolveBestPlayback = { _, _, _, _ -> error("Must not contact a provider") },
            resolvePlaybackMetadata = { _, _, _ -> error("Must not probe quality or subtitles") },
        )
        harness.coordinator.play(request(online))
        assertEquals(online, assertIs<AppRoute.Player>(harness.state.route).video)
        assertFalse(harness.state.playbackMetadataLoading)
        assertIs<LoadState.Error>(harness.state.playerStream)
        harness.close()
    }

    @Test
    fun offlineSourceLockAndMissingEpisodeNeverReintroduceOnlineCandidates() {
        val online = video(1, 10, "CVH")
        val otherSource = online.copy(id = 2, player = "Kodik", localPlaybackUrl = "file:///one.mp4")
        val differentVideo = online.copy(id = 4, localPlaybackUrl = "file:///alternate.mp4")
        val otherEpisode = online.copy(id = 3, episode = "2", localPlaybackUrl = "file:///two.mp4")
        val harness = harness(
            initialState = YummyDroidUiState(forcedOfflineMode = true, videos = LoadState.Ready(listOf(online, otherSource, differentVideo, otherEpisode))),
            resolveBestPlayback = { _, _, _, _ -> error("Must not contact a provider") },
        )
        harness.coordinator.play(request(online))
        assertIs<LoadState.Error>(harness.state.playerStream)
        harness.coordinator.play(request(online.copy(episode = "3")))
        assertIs<LoadState.Error>(harness.state.playerStream)
        harness.close()
    }

    @Test
    fun disconnectCancelsPendingOnlineResolutionAndStartsLocalPlayback() = runBlocking {
        val online = video(1, 10, "CVH")
        val local = online.copy(localPlaybackUrl = "file:///one.mp4")
        val started = CompletableDeferred<Unit>()
        val pending = CompletableDeferred<ResolvedPlayback>()
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(online))),
            resolveBestPlayback = { _, _, _, _ -> started.complete(Unit); pending.await() },
            resolvePlaybackMetadata = { _, _, _ -> error("Must not probe metadata offline") },
        )
        harness.coordinator.play(request(online))
        started.await()
        harness.update { it.copy(forcedOfflineMode = true, videos = LoadState.Ready(listOf(online, local))) }
        harness.coordinator.enterOfflineMode()
        pending.complete(ResolvedPlayback(online, stream("https://online.test/one.mp4")))
        yield()
        assertEquals("file:///one.mp4", harness.state.playerStream.readyDataOrNull()?.url)
        assertFalse(harness.state.playbackMetadataLoading)
        harness.close()
    }

    @Test
    fun lockedPlaybackSourceDoesNotFallbackToOtherSourceDuringManualQualityChange() = runBlocking {
        val cvh = video(id = 1, animeId = 10, player = "CVH")
        val kodik = video(id = 2, animeId = 10, player = "Kodik")
        val calls = mutableListOf<List<VideoVariant>>()
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(cvh, kodik))),
            resolveBestPlayback = { candidates, quality, _, _ ->
                calls += candidates
                assertEquals(PreferredQuality.P480, quality)
                error("CVH 480 failed")
            },
        )

        harness.coordinator.play(
            request(
                video = cvh,
                preferredQuality = PreferredQuality.P480,
            ),
        )
        harness.awaitPlayerStreamSettled()

        assertEquals(listOf(listOf(cvh)), calls)
        assertEquals(cvh, assertIs<AppRoute.Player>(harness.state.route).video)
        assertEquals("CVH 480 failed", assertIs<LoadState.Error>(harness.state.playerStream).message)
        harness.close()
    }

    @Test
    fun sourceResolutionTimeoutReportsPlaybackError() = runBlocking {
        val video = video(id = 1, animeId = 10, player = "Kodik")
        val neverResolved = CompletableDeferred<ResolvedPlayback>()
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(video))),
            resolveBestPlayback = { _, _, _, _ -> neverResolved.await() },
            sourceResolveTimeoutMessage = { "Source did not respond" },
            sourceResolveTimeoutMs = 1L,
        )

        harness.coordinator.play(request(video = video))
        harness.awaitPlayerStreamSettled()

        assertEquals(video, assertIs<AppRoute.Player>(harness.state.route).video)
        assertEquals("Source did not respond", assertIs<LoadState.Error>(harness.state.playerStream).message)
        harness.close()
    }

    @Test
    fun linkedEpisodeIgnoresThePreviousTitlesMatchingEpisodeAndVoice() {
        val linked = video(id = 27, animeId = 42, player = "Kodik")
        val previous = video(id = 26, animeId = 41, player = "CVH")
        val candidates = mutableListOf<VideoVariant>()
        val harness = harness(
            initialState = YummyDroidUiState(
                route = AppRoute.Details(previous.animeId),
                videos = LoadState.Ready(listOf(previous)),
            ),
            resolveBestPlayback = { available, _, _, _ ->
                candidates += available
                ResolvedPlayback(available.single(), stream("https://stream.test/linked.m3u8"))
            },
        )
        try {
            harness.coordinator.play(request(linked, startPositionMs = 61_000L))
            assertEquals(listOf(linked), candidates)
            val route = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(linked, route.video)
            assertEquals(61_000L, route.startPositionMs)
        } finally {
            harness.close()
        }
    }

    @Test
    fun missingStatePoolFallsBackToRequestedVideoWithoutExtraFetch() {
        val video = video(id = 1, animeId = 10, player = "Kodik")
        val resolvedCandidates = mutableListOf<List<VideoVariant>>()
        val harness = harness(
            initialState = YummyDroidUiState(),
            resolveBestPlayback = { candidates, _, _, _ ->
                resolvedCandidates += candidates
                ResolvedPlayback(candidates.single(), stream("https://stream.test/kodik.m3u8"))
            },
        )

        harness.coordinator.play(request(video = video))

        assertEquals(listOf(listOf(video)), resolvedCandidates)
        assertEquals("https://stream.test/kodik.m3u8", harness.state.playerStream.readyDataOrNull()?.url)
        harness.close()
    }

    @Test
    fun repeatedBufferingTimeoutStopsOnCurrentVideoEvenWithAnotherSource() {
        val selected = video(1, 10, "CVH")
        val other = video(2, 10, "Kodik")
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected, other))))
        try {
            harness.coordinator.play(request(selected))
            val failure = PlaybackFailure(PlaybackFailureKind.BufferingTimeout)
            assertEquals(
                PlaybackFailureOutcome.Recovering,
                harness.coordinator.handlePlaybackFailure(selected, 5_000L, failure, "Refresh"),
            )
            assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream)
            assertEquals(
                PlaybackFailureOutcome.Failed,
                harness.coordinator.handlePlaybackFailure(selected, 5_000L, failure, "Buffer is not filling"),
            )
            assertEquals("Buffer is not filling", assertIs<LoadState.Error>(harness.state.playerStream).message)
            assertEquals(selected, assertIs<AppRoute.Player>(harness.state.route).video)
        } finally {
            harness.close()
        }
    }

    @Test
    fun obsoletePlayerFailuresCannotBreakTheActiveSession() {
        val currentVideo = video(id = 1, animeId = 10, player = "CVH")
        val staleVideos = listOf(
            video(id = 2, animeId = 10, player = "Kodik"),
            currentVideo.copy(animeId = 20),
            currentVideo.copy(episode = "2"),
            currentVideo.copy(dubbing = "Another voice"),
        )
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(currentVideo))))
        try {
            harness.coordinator.play(request(currentVideo))
            val activeState = harness.state
            staleVideos.forEach { stale ->
                assertEquals(
                    PlaybackFailureOutcome.Ignored,
                    harness.coordinator.handlePlaybackFailure(
                        stale, 5_000L, PlaybackFailure(PlaybackFailureKind.PlayerError), "Old failure",
                    ),
                )
                assertEquals(activeState, harness.state)
            }
        } finally {
            harness.close()
        }
    }

    @Test
    fun retainedSurfaceFailureDuringReplacementDoesNotCancelNewResolution() = runBlocking {
        val currentVideo = video(id = 1, animeId = 10, player = "CVH")
        val resolution = CompletableDeferred<ResolvedPlayback>()
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(currentVideo))),
            resolveBestPlayback = { _, _, _, _ -> resolution.await() },
        )
        try {
            harness.coordinator.play(request(currentVideo))
            assertIs<LoadState.Loading>(harness.state.playerStream)
            assertEquals(
                PlaybackFailureOutcome.Ignored,
                harness.coordinator.handlePlaybackFailure(
                    currentVideo, 5_000L, PlaybackFailure(PlaybackFailureKind.PlayerError), "Old surface",
                ),
            )
            resolution.complete(ResolvedPlayback(currentVideo, stream("https://stream.test/new.m3u8")))
            harness.awaitPlayerStreamSettled()
            assertEquals("https://stream.test/new.m3u8", harness.state.playerStream.readyDataOrNull()?.url)
        } finally {
            harness.close()
        }
    }

    @Test
    fun failedStartWaitsForManualSourceChangeAndRecoveryStaysOnTheChosenVideo() {
        val firstChoice = video(1, 10, "CVH")
        val playing = video(2, 10, "Kodik")
        val calls = mutableListOf<VideoVariant>()
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(firstChoice, playing))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val candidate = candidates.single()
                calls += candidate
                if (calls.size == 1) error("First choice temporarily unavailable")
                ResolvedPlayback(candidate, stream("https://stream.test/${candidate.id}.m3u8"))
            },
        )
        try {
            harness.coordinator.play(request(firstChoice, preferredQuality = PreferredQuality.P720))
            assertEquals(listOf(firstChoice), calls)
            assertIs<LoadState.Error>(harness.state.playerStream)
            assertEquals(firstChoice, assertIs<AppRoute.Player>(harness.state.route).video)
            harness.coordinator.rememberManualSource(playing)
            harness.coordinator.play(request(playing, preferredQuality = PreferredQuality.P720))
            assertEquals(listOf(firstChoice, playing), calls)
            assertEquals(playing, assertIs<AppRoute.Player>(harness.state.route).video)
            val failure = PlaybackFailure(PlaybackFailureKind.SourceUnavailable, playWhenReady = false)
            assertEquals(
                PlaybackFailureOutcome.Recovering,
                harness.coordinator.handlePlaybackFailure(playing, 12_345L, failure, "Refresh"),
            )
            assertEquals(listOf(firstChoice, playing, playing), calls)
            assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream)
            assertEquals(
                PlaybackFailureOutcome.Failed,
                harness.coordinator.handlePlaybackFailure(playing, 12_456L, failure, "Unavailable"),
            )
            assertEquals(listOf(firstChoice, playing, playing), calls)
            assertEquals("Unavailable", assertIs<LoadState.Error>(harness.state.playerStream).message)
            val route = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(playing, route.video)
            assertEquals(12_456L, route.startPositionMs)
            assertEquals(PreferredQuality.P720, route.preferredQuality)
            assertFalse(route.playWhenReady)

            harness.coordinator.play(request(
                video = route.video,
                startPositionMs = route.startPositionMs,
                preferredQuality = route.preferredQuality,
                playWhenReady = route.playWhenReady,
            ))
            assertEquals(listOf(firstChoice, playing, playing, playing), calls)
            assertEquals(route, harness.state.route)
            assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream)
        } finally {
            harness.close()
        }
    }

    @Test
    fun terminalFailureKeepsPositionForErrorShellRetryAndSourceSelection() {
        val current = video(id = 1, animeId = 10, player = "Alloha")
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(current))))
        try {
            harness.coordinator.play(request(current, startPositionMs = 1_000L))
            harness.coordinator.handlePlaybackFailure(
                current, 615_000L, PlaybackFailure(PlaybackFailureKind.SourceUnavailable), "Refresh",
            )
            assertEquals(
                PlaybackFailureOutcome.Failed,
                harness.coordinator.handlePlaybackFailure(
                    current, 615_000L, PlaybackFailure(PlaybackFailureKind.SourceUnavailable), "HTTP 403",
                ),
            )
            assertIs<LoadState.Error>(harness.state.playerStream)
            val route = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(615_000L, route.startPositionMs)
            // The shell passes this route position when the user chooses another source.
            val other = video(id = 2, animeId = 10, player = "Kodik")
            harness.coordinator.play(request(other, startPositionMs = route.startPositionMs))
            assertEquals(615_000L, assertIs<AppRoute.Player>(harness.state.route).startPositionMs)
        } finally { harness.close() }
    }

    @Test
    fun manualSelectionAfterResolveFailureLeavesErrorAndLoadsTheNewSource() {
        val failed = video(id = 1, animeId = 10, player = "Alloha")
        val working = video(id = 2, animeId = 10, player = "Kodik")
        val calls = mutableListOf<VideoVariant>()
        val harness = harness(
            YummyDroidUiState(videos = LoadState.Ready(listOf(failed, working))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val selected = candidates.single()
                calls += selected
                if (selected == failed) throw java.io.IOException("HTTP 403")
                ResolvedPlayback(selected, stream("https://stream.test/working.mp4"))
            },
        )
        try {
            harness.coordinator.rememberManualSource(failed)
            harness.coordinator.play(request(failed, startPositionMs = 615_000L))
            assertEquals("HTTP 403", assertIs<LoadState.Error>(harness.state.playerStream).message)
            harness.coordinator.rememberManualSource(working)
            harness.coordinator.resetRuntime()
            harness.coordinator.play(request(working, startPositionMs = 615_000L))
            assertEquals(listOf(failed, working), calls)
            assertEquals(working, assertIs<AppRoute.Player>(harness.state.route).video)
            assertEquals(615_000L, assertIs<AppRoute.Player>(harness.state.route).startPositionMs)
            assertEquals("https://stream.test/working.mp4", harness.state.playerStream.readyDataOrNull()?.url)
        } finally { harness.close() }
    }

    @Test
    fun playerErrorLeavesAnotherVoiceAvailableForManualSelectionOnly() {
        val selected = video(1, 10, "Kodik")
        val otherVoice = video(2, 10, "Alloha").copy(dubbing = "AniDUB")
        val calls = mutableListOf<VideoVariant>()
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(selected, otherVoice))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val candidate = candidates.single()
                calls += candidate
                ResolvedPlayback(candidate, stream("https://stream.test/${candidate.id}.m3u8"))
            },
        )
        try {
            harness.coordinator.play(request(selected))
            assertEquals(
                PlaybackFailureOutcome.Failed,
                harness.coordinator.handlePlaybackFailure(
                    selected, 15_000L, PlaybackFailure(PlaybackFailureKind.PlayerError), "Decoder failure",
                ),
            )
            assertEquals(listOf(selected), calls)
            assertEquals("Decoder failure", assertIs<LoadState.Error>(harness.state.playerStream).message)
            val failedRoute = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(selected, failedRoute.video)
            assertNull(harness.coordinator.manualSourceKey(selected))

            harness.coordinator.rememberManualSource(otherVoice)
            harness.coordinator.play(request(
                video = otherVoice,
                startPositionMs = failedRoute.startPositionMs,
            ))
            assertEquals(listOf(selected, otherVoice), calls)
            val route = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(otherVoice, route.video)
            assertEquals(15_000L, route.startPositionMs)
            assertEquals(otherVoice.sourceSelectionKey, harness.coordinator.manualSourceKey(otherVoice))
            assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream)
        } finally {
            harness.close()
        }
    }

    @Test
    fun newerSessionCancelsOldResolutionAndKeepsItsRouteAndStream() = runBlocking {
        val first = video(id = 1, animeId = 10, player = "CVH")
        val second = video(id = 2, animeId = 20, player = "Kodik")
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(first, second))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val selected = candidates.single()
                if (selected == first) {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                }
                ResolvedPlayback(selected, stream("https://stream.test/${selected.id}.m3u8"))
            },
        )

        harness.coordinator.play(request(video = first))
        firstStarted.await()
        harness.coordinator.play(request(video = second))
        releaseFirst.complete(Unit)
        yield()

        assertEquals(second, assertIs<AppRoute.Player>(harness.state.route).video)
        assertEquals("https://stream.test/2.m3u8", harness.state.playerStream.readyDataOrNull()?.url)
        harness.close()
    }

    @Test
    fun newerSessionCancelsOldMetadataAndKeepsItsEnrichedStream() = runBlocking {
        val first = video(id = 1, animeId = 10, player = "CVH")
        val second = video(id = 2, animeId = 20, player = "Kodik")
        val firstMetadataStarted = CompletableDeferred<Unit>()
        val releaseFirstMetadata = CompletableDeferred<Unit>()
        val harness = harness(
            initialState = YummyDroidUiState(videos = LoadState.Ready(listOf(first, second))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val selected = candidates.single()
                ResolvedPlayback(selected, stream("https://stream.test/${selected.id}.m3u8"))
            },
            resolvePlaybackMetadata = { playback, _, _ ->
                if (playback.video == first) {
                    firstMetadataStarted.complete(Unit)
                    releaseFirstMetadata.await()
                }
                playback.copy(stream = playback.stream.copy(maxVideoHeight = playback.video.id.toInt() * 360))
            },
        )

        harness.coordinator.play(request(video = first))
        firstMetadataStarted.await()
        harness.coordinator.play(request(video = second))
        releaseFirstMetadata.complete(Unit)
        yield()

        assertEquals(second, assertIs<AppRoute.Player>(harness.state.route).video)
        assertEquals("https://stream.test/2.m3u8", harness.state.playerStream.readyDataOrNull()?.url)
        assertEquals(720, harness.state.playerStream.readyDataOrNull()?.maxVideoHeight)
        assertFalse(harness.state.playbackMetadataLoading)
        harness.close()
    }

    @Test
    fun allProvidersRefreshOnceWithoutLosingManualSelectionPausedStatePositionOrQuality() {
        listOf("CVH", "Alloha", "Kodik", "Aksor", "Sibnet").forEach { provider ->
            val selected = video(1, 10, provider)
            val calls = mutableListOf<VideoVariant>()
            val harness = harness(
                YummyDroidUiState(videos = LoadState.Ready(listOf(selected, video(2, 10, "Other")))),
                resolveBestPlayback = { candidates, quality, _, _ ->
                    assertEquals(PreferredQuality.P720, quality)
                    calls += candidates.single()
                    ResolvedPlayback(candidates.single(), stream("https://stream.test/${calls.size}.m3u8"))
                },
            )
            try {
                harness.coordinator.rememberManualSource(selected)
                harness.coordinator.play(request(selected, preferredQuality = PreferredQuality.P720, playWhenReady = false))
                assertEquals(PlaybackFailureOutcome.Recovering, harness.coordinator.handlePlaybackFailure(
                    selected, 615_000L, PlaybackFailure(PlaybackFailureKind.SourceUnavailable), "Unavailable"))
                assertEquals(listOf(selected, selected), calls)
                val route = assertIs<AppRoute.Player>(harness.state.route)
                assertFalse(route.playWhenReady)
                assertEquals(615_000L, route.startPositionMs)
                assertEquals(PreferredQuality.P720, route.preferredQuality)
                harness.coordinator.confirm(selected, selected)
                assertEquals(PlaybackFailureOutcome.Failed, harness.coordinator.handlePlaybackFailure(
                    selected, 616_000L, PlaybackFailure(PlaybackFailureKind.SourceUnavailable), "Unavailable"))
                assertEquals(2, calls.size)
                assertEquals(selected.sourceSelectionKey, harness.coordinator.manualSourceKey(selected))
            } finally { harness.close() }
        }
    }

    @Test
    fun rateLimitsAndLongServerDeadlinesDoNotResolveEvenOnManualRetry() {
        listOf(429, 503).forEach { status ->
            val selected = video(1, 10, "Alloha")
            var calls = 0
            val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
                resolveBestPlayback = { candidates, _, _, _ ->
                    calls++
                    ResolvedPlayback(candidates.single(), stream("https://stream.test/current.m3u8"))
                })
            try {
                harness.coordinator.play(request(selected))
                assertEquals(PlaybackFailureOutcome.Failed, harness.coordinator.handlePlaybackFailure(
                    selected, 5_000L, PlaybackFailure(PlaybackFailureKind.SourceUnavailable,
                        httpStatusCode = status, retryAtEpochMs = 120_000L), "Busy"))
                harness.coordinator.play(request(selected))
                assertEquals(1, calls)
                assertIs<LoadState.Error>(harness.state.playerStream)
            } finally { harness.close() }
        }
    }

    @Test
    fun newSelectionCancelsDelayedRefresh() = runBlocking {
        val selected = video(1, 10, "Alloha")
        val next = video(2, 20, "Kodik")
        val delayStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<VideoVariant>()
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected, next))),
            resolveBestPlayback = { candidates, _, _, _ ->
                calls += candidates.single()
                ResolvedPlayback(candidates.single(), stream("https://stream.test/${calls.size}.m3u8"))
            }, recoveryDelay = { milliseconds ->
                assertEquals(2_000L, milliseconds)
                delayStarted.complete(Unit)
                release.await()
            })
        try {
            harness.coordinator.play(request(selected))
            harness.coordinator.handlePlaybackFailure(selected, 5000L,
                PlaybackFailure(PlaybackFailureKind.BufferingTimeout), "Timeout")
            delayStarted.await()
            harness.coordinator.play(request(next))
            release.complete(Unit)
            yield()
            assertEquals(listOf(selected, next), calls)
            assertEquals(next, assertIs<AppRoute.Player>(harness.state.route).video)
        } finally { harness.close() }
    }

    @Test
    fun failedRefreshShowsErrorWithoutResolvingAnotherSource() {
        val selected = video(1, 10, "CVH")
        val other = video(2, 10, "Kodik")
        val calls = mutableListOf<VideoVariant>()
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected, other))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val candidate = candidates.first()
                calls += candidate
                if (candidate == selected && calls.size > 1) error("Expired source")
                ResolvedPlayback(candidate, stream("https://stream.test/${candidate.id}.m3u8"))
            })
        try {
            harness.coordinator.play(request(selected, playWhenReady = false))
            harness.coordinator.handlePlaybackFailure(selected, 5_000L,
                PlaybackFailure(PlaybackFailureKind.SourceUnavailable), "Unavailable")
            assertEquals(listOf(selected, selected), calls)
            assertIs<LoadState.Error>(harness.state.playerStream)
            val route = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(selected, route.video)
            assertEquals(5_000L, route.startPositionMs)
            assertFalse(route.playWhenReady)
        } finally { harness.close() }
    }

    @Test
    fun shortServiceCooldownWaitsUntilServerDeadlineBeforeResolving() {
        val selected = video(1, 10, "Sibnet")
        var now = 1_000L
        val requestTimes = mutableListOf<Long>()
        val waits = mutableListOf<Long>()
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
            resolveBestPlayback = { candidates, _, _, _ ->
                requestTimes += now
                ResolvedPlayback(candidates.single(), stream("https://stream.test/current.m3u8"))
            }, recoveryClockMs = { now }, recoveryDelay = { milliseconds ->
                waits += milliseconds
                now += milliseconds
            })
        try {
            harness.coordinator.play(request(selected))
            harness.coordinator.handlePlaybackFailure(selected, 5_000L,
                PlaybackFailure(PlaybackFailureKind.SourceUnavailable,
                    httpStatusCode = 503, retryAtEpochMs = 12_000L), "Busy")
            assertEquals(listOf(11_000L), waits)
            assertEquals(listOf(1_000L, 12_000L), requestTimes)
            assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream)
        } finally { harness.close() }
    }

    @Test
    fun resolverDeadlineSchedulesOneRetryAndTheNextEngineFailureDoesNotSpendItAgain() {
        val selected = video(1, 10, "Alloha")
        val calls = mutableListOf<Long>()
        var now = 1_000L
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
            resolveBestPlayback = { candidates, quality, _, _ ->
                calls += now
                assertEquals(PreferredQuality.P480, quality)
                assertEquals(listOf(selected), candidates)
                if (calls.size == 1) throw PlaybackHttpException(503, 6_000L)
                ResolvedPlayback(selected, stream("https://stream.test/current.m3u8"))
            }, recoveryClockMs = { now }, recoveryDelay = { now += it })
        try {
            harness.coordinator.play(request(selected, startPositionMs = 7_000L, playWhenReady = false,
                preferredQuality = PreferredQuality.P480))
            assertEquals(listOf(1_000L, 6_000L), calls)
            assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream)
            val route = assertIs<AppRoute.Player>(harness.state.route)
            assertFalse(route.playWhenReady)
            assertEquals(7_000L, route.startPositionMs)
            assertEquals(PlaybackFailureOutcome.Failed, harness.coordinator.handlePlaybackFailure(
                selected, 7_000L, PlaybackFailure(PlaybackFailureKind.SourceUnavailable), "Unavailable"))
            assertEquals(2, calls.size)
        } finally { harness.close() }
    }

    @Test
    fun oldFailureForIdenticalEpisodeAndUrlCannotFailTheNewLoadOrSetACooldown() {
        val selected = video(1, 10, "Alloha")
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected))))
        try {
            harness.coordinator.play(request(selected))
            val old = assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream).data
            harness.coordinator.play(request(selected, startPositionMs = 12_000L, playWhenReady = false))
            val reopened = harness.state
            val stale = PlaybackFailure(PlaybackFailureKind.SourceUnavailable, httpStatusCode = 429,
                playbackGeneration = old.playbackGeneration)
            assertEquals(PlaybackFailureOutcome.Ignored,
                harness.coordinator.handlePlaybackFailure(selected, 17_000L, stale, "old"))
            assertTrue(reopened === harness.state)
            harness.coordinator.play(request(selected))
            assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream)
        } finally { harness.close() }
    }

    @Test
    fun resolverRateLimitPersistsAcrossExplicitRetryWithoutMoreNetwork() {
        val selected = video(1, 10, "Alloha")
        var calls = 0
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
            resolveBestPlayback = { _, _, _, _ ->
                calls++
                throw me.yummydroid.app.data.PlaybackHttpException(429, 120_000L)
            })
        try {
            harness.coordinator.play(request(selected))
            assertIs<LoadState.Error>(harness.state.playerStream)
            harness.coordinator.resetRuntime()
            harness.coordinator.play(request(selected))
            assertIs<LoadState.Error>(harness.state.playerStream)
            assertEquals(1, calls)
        } finally { harness.close() }
    }

    @Test
    fun livePauseSnapshotOverridesInitiallyPlayingRouteAcrossRefreshAndTerminalFailure() {
        val selected = video(1, 10, "Alloha")
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected))))
        try {
            harness.coordinator.play(request(selected, startPositionMs = 50_000L, playWhenReady = true))
            val generation = harness.state.playerStream.readyDataOrNull()!!.playbackGeneration
            harness.coordinator.handlePlaybackFailure(selected, 0L,
                PlaybackFailure(PlaybackFailureKind.SourceUnavailable, playWhenReady = false), "Unavailable")
            assertFalse(assertIs<AppRoute.Player>(harness.state.route).playWhenReady)
            assertEquals(0L, assertIs<AppRoute.Player>(harness.state.route).startPositionMs)
            assertTrue(harness.state.playerStream.readyDataOrNull()!!.playbackGeneration > generation)
            harness.coordinator.handlePlaybackFailure(selected, 6000L,
                PlaybackFailure(PlaybackFailureKind.SourceUnavailable, playWhenReady = false), "Unavailable")
            assertIs<LoadState.Error>(harness.state.playerStream)
            val route = assertIs<AppRoute.Player>(harness.state.route)
            assertFalse(route.playWhenReady)
            harness.coordinator.play(request(selected, startPositionMs = route.startPositionMs,
                playWhenReady = route.playWhenReady))
            assertFalse(assertIs<AppRoute.Player>(harness.state.route).playWhenReady)
        } finally { harness.close() }
    }

    @Test
    fun differentRequestedProviderCannotResolveOrEnrichWithCooledProvider() {
        val cooled = video(1, 10, "Alloha")
        val available = video(2, 10, "CVH")
        val calls = mutableListOf<VideoVariant>()
        val metadataCalls = mutableListOf<List<VideoVariant>>()
        var failAvailable = false
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(cooled, available))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val candidate = candidates.single()
                calls += candidate
                if (failAvailable) error("CVH unavailable")
                ResolvedPlayback(candidate, stream("https://stream.test/current.m3u8"))
            }, resolvePlaybackMetadata = { playback, candidates, _ ->
                metadataCalls += candidates
                playback
            })
        try {
            harness.coordinator.play(request(cooled))
            harness.coordinator.handlePlaybackFailure(cooled, 5000L, PlaybackFailure(
                PlaybackFailureKind.SourceUnavailable, httpStatusCode = 429, retryAtEpochMs = 120_000L), "Busy")
            calls.clear()
            metadataCalls.clear()
            harness.coordinator.play(request(available))
            assertEquals(listOf(available), calls)
            assertTrue(metadataCalls.isNotEmpty())
            assertTrue(metadataCalls.flatten().none { it == cooled })
            calls.clear()
            failAvailable = true
            harness.coordinator.play(request(available))
            assertEquals(listOf(available), calls)
            assertIs<LoadState.Error>(harness.state.playerStream)
        } finally { harness.close() }
    }

    @Test
    fun navigatingAwayWhileRefreshWaitsDoesNotResolveOrRestorePlayer() = runBlocking {
        val selected = video(1, 10, "Alloha")
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
            resolveBestPlayback = { candidates, _, _, _ ->
                calls++
                ResolvedPlayback(candidates.single(), stream("https://stream.test/current.m3u8"))
            }, recoveryDelay = { release.await() })
        try {
            harness.coordinator.play(request(selected))
            harness.coordinator.handlePlaybackFailure(selected, 5000L,
                PlaybackFailure(PlaybackFailureKind.SourceUnavailable), "Unavailable")
            harness.update { it.copy(route = AppRoute.Details(10)) }
            release.complete(Unit)
            yield()
            assertEquals(1, calls)
            assertEquals(AppRoute.Details(10), harness.state.route)
        } finally { harness.close() }
    }

    @Test
    fun pendingSeekAndPauseSurviveRefreshFailureWithoutChangingSource() = runBlocking {
        val selected = video(1, 10, "CVH")
        val other = video(2, 10, "Kodik")
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected, other))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val candidate = candidates.single()
                calls++
                if (calls > 1 && candidate == selected) error("Expired")
                ResolvedPlayback(candidate, stream("https://stream.test/current.m3u8"))
            }, recoveryDelay = { release.await() })
        try {
            harness.coordinator.play(request(selected))
            harness.coordinator.handlePlaybackFailure(selected, 5000L,
                PlaybackFailure(PlaybackFailureKind.SourceUnavailable), "Unavailable")
            harness.coordinator.updatePendingRecoveryPosition(selected, 123_000L)
            harness.coordinator.updatePendingRecoveryIntent(selected, false)
            release.complete(Unit)
            yield()
            val route = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(2, calls)
            assertIs<LoadState.Error>(harness.state.playerStream)
            assertEquals(selected, route.video)
            assertEquals(123_000L, route.startPositionMs)
            assertFalse(route.playWhenReady)
        } finally { harness.close() }
    }

    @Test
    fun navigatingAwayDuringFailedRefreshCannotRestorePlayer() = runBlocking {
        val selected = video(1, 10, "CVH")
        val other = video(2, 10, "Kodik")
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<VideoVariant>()
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected, other))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val candidate = candidates.single()
                calls += candidate
                if (calls.size > 1) {
                    release.await()
                    error("Expired")
                }
                ResolvedPlayback(candidate, stream("https://stream.test/current.m3u8"))
            })
        try {
            harness.coordinator.play(request(selected))
            harness.coordinator.handlePlaybackFailure(selected, 5000L,
                PlaybackFailure(PlaybackFailureKind.SourceUnavailable), "Unavailable")
            harness.update { it.copy(route = AppRoute.Details(10)) }
            release.complete(Unit)
            yield()
            assertEquals(listOf(selected, selected), calls)
            assertEquals(AppRoute.Details(10), harness.state.route)
        } finally { harness.close() }
    }

    @Test
    fun metadataEnrichmentCannotReplaceRuntimeLoadIdentity() {
        val selected = video(1, 10, "Alloha")
        val runtimeStream = stream("https://stream.test/current.m3u8").copy(
            mimeType = "application/x-mpegURL", headers = mapOf("Referer" to "https://origin.test"))
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
            resolveBestPlayback = { _, _, _, _ -> ResolvedPlayback(selected, runtimeStream) },
            resolvePlaybackMetadata = { playback, _, _ ->
                playback.copy(stream = playback.stream.copy(url = "https://stale.test/old.mp4",
                    mimeType = "video/mp4", headers = emptyMap(), playbackGeneration = 999L, maxVideoHeight = 1080))
            })
        try {
            harness.coordinator.play(request(selected))
            val actual = assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream).data
            assertEquals(runtimeStream.url, actual.url)
            assertEquals(runtimeStream.mimeType, actual.mimeType)
            assertEquals(runtimeStream.headers, actual.headers)
            assertEquals(1L, actual.playbackGeneration)
            assertEquals(1080, actual.maxVideoHeight)
        } finally { harness.close() }
    }

    @Test
    fun recoveringWhileChoosingAnotherEpisodeKeepsIntentAfterBack() = runBlocking {
        for (playing in listOf(true, false)) {
            val current = video(1, 10, "Alloha")
            val next = video(2, 10, "Alloha").copy(episode = "2", index = 2)
            val release = CompletableDeferred<Unit>()
            val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(current, next))),
                recoveryDelay = { release.await() })
            try {
                val choice = PlayerEpisodeResumeChoice(next, 25_000L, PreferredQuality.P720)
                harness.coordinator.play(request(current, playWhenReady = playing))
                harness.update { it.copy(route = (it.route as AppRoute.Player).copy(episodeResumeChoice = choice)) }
                val failure = PlaybackFailure(PlaybackFailureKind.SourceUnavailable,
                    playbackGeneration = harness.state.playerStream.readyDataOrNull()!!.playbackGeneration,
                    playWhenReady = false)
                assertEquals(PlaybackFailureOutcome.Recovering,
                    harness.coordinator.handlePlaybackFailure(current, 7_000L, failure, "Unavailable"))
                assertEquals(playing, assertIs<AppRoute.Player>(harness.state.route).playWhenReady)
                harness.coordinator.updatePendingRecoveryIntent(current, !playing)
                release.complete(Unit)
                harness.awaitPlayerStreamSettled()
                assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream)
                assertEquals(choice, assertIs<AppRoute.Player>(harness.state.route).episodeResumeChoice)
                val returned = backNavigationTransition(harness.state, { null }, { null }).state
                val route = assertIs<AppRoute.Player>(returned.route)
                assertNull(route.episodeResumeChoice)
                assertEquals(current, route.video)
                assertEquals(7_000L, route.startPositionMs)
                assertEquals(playing, route.playWhenReady)
            } finally { harness.close() }
        }
    }

    @Test
    fun pauseAndSeekDuringDelayedRecoverySurviveFreshResolution() = runBlocking {
        val selected = video(1, 10, "Alloha")
        val release = CompletableDeferred<Unit>()
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected))),
            recoveryDelay = { release.await() })
        try {
            harness.coordinator.play(request(selected, playWhenReady = true))
            harness.coordinator.handlePlaybackFailure(selected, 5000L,
                PlaybackFailure(PlaybackFailureKind.SourceUnavailable, playWhenReady = true), "Unavailable")
            harness.coordinator.updatePendingRecoveryPosition(selected, 123_000L)
            harness.coordinator.updatePendingRecoveryIntent(selected, false)
            assertEquals(123_000L, assertIs<AppRoute.Player>(harness.state.route).startPositionMs)
            release.complete(Unit)
            yield()
            val route = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(selected, route.video)
            assertEquals(123_000L, route.startPositionMs)
            assertFalse(route.playWhenReady)
            assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream)
            // Once recovery ends, retained callbacks cannot mutate the active route.
            harness.coordinator.updatePendingRecoveryIntent(selected, true)
            assertFalse(assertIs<AppRoute.Player>(harness.state.route).playWhenReady)
        } finally { harness.close() }
    }

    @Test
    fun explicitPauseAndSeekDuringPendingSelectionSurviveResolution() = runBlocking {
        val first = video(1, 10, "CVH")
        val pending = video(2, 10, "Kodik")
        val release = CompletableDeferred<Unit>()
        val harness = harness(
            YummyDroidUiState(videos = LoadState.Ready(listOf(first, pending))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val selected = candidates.single()
                if (selected == pending) release.await()
                ResolvedPlayback(selected, stream("https://stream.test/${selected.id}.m3u8"))
            },
        )
        try {
            harness.coordinator.play(request(first))
            harness.coordinator.play(request(pending))
            assertIs<LoadState.Loading>(harness.state.playerStream)

            harness.coordinator.updatePendingPlaybackIntent(pending, false)
            harness.coordinator.updatePendingPlaybackPosition(pending, 42_000L)
            release.complete(Unit)
            harness.awaitPlayerStreamSettled()

            val route = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(pending, route.video)
            assertFalse(route.playWhenReady)
            assertEquals(42_000L, route.startPositionMs)
        } finally {
            release.complete(Unit)
            harness.close()
        }
    }

    @Test
    fun readyCheckpointRestoresPositionAndIntentWithoutPublishingPeriodicProgress() = runBlocking {
        val selected = video(1, 10, "CVH")
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(selected))))
        try {
            harness.coordinator.play(request(selected, startPositionMs = 60_000L))
            harness.awaitPlayerStreamSettled()
            val ready = harness.state
            val generation = assertIs<LoadState.Ready<ResolvedVideoStream>>(ready.playerStream).data.playbackGeneration
            harness.coordinator.observePlaybackProgress(selected, 72_000L)
            assertTrue(ready === harness.state)

            val paused = PlaybackCheckpoint(selected, generation, 83_123L, playWhenReady = false)
            harness.coordinator.savePlaybackCheckpoint(paused)
            val restored = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(83_123L, restored.startPositionMs)
            assertFalse(restored.playWhenReady)
            assertTrue(ready.playerStream === harness.state.playerStream)
            val unchanged = harness.state
            harness.coordinator.savePlaybackCheckpoint(paused)
            assertTrue(unchanged === harness.state)

            harness.coordinator.savePlaybackCheckpoint(paused.copy(positionMs = 0L, playWhenReady = true))
            val restarted = assertIs<AppRoute.Player>(harness.state.route)
            assertEquals(0L, restarted.startPositionMs)
            assertTrue(restarted.playWhenReady)
        } finally {
            harness.close()
        }
    }

    @Test
    fun lateCheckpointCannotOverwriteAnotherEpisodeOrANewLoadOfTheSameVideo() = runBlocking {
        val first = video(1, 10, "CVH")
        val next = video(2, 10, "CVH").copy(episode = "2", index = 2)
        val harness = harness(YummyDroidUiState(videos = LoadState.Ready(listOf(first, next))))
        try {
            harness.coordinator.play(request(first))
            harness.awaitPlayerStreamSettled()
            val firstStream = assertIs<LoadState.Ready<ResolvedVideoStream>>(harness.state.playerStream).data
            val stale = PlaybackCheckpoint(first, firstStream.playbackGeneration, 83_123L, playWhenReady = false)
            harness.coordinator.play(request(next, startPositionMs = 15_000L))
            harness.awaitPlayerStreamSettled()
            val otherEpisode = harness.state
            val nextStream = assertIs<LoadState.Ready<ResolvedVideoStream>>(otherEpisode.playerStream).data
            harness.coordinator.savePlaybackCheckpoint(stale)
            harness.coordinator.savePlaybackCheckpoint(stale.copy(playbackGeneration = nextStream.playbackGeneration))
            assertTrue(otherEpisode === harness.state)

            harness.coordinator.play(request(first, startPositionMs = 5_000L))
            harness.awaitPlayerStreamSettled()
            val reopened = harness.state
            harness.coordinator.savePlaybackCheckpoint(stale)
            assertTrue(reopened === harness.state)
        } finally {
            harness.close()
        }
    }

    @Test
    fun pendingSelectionCommandsRejectWrongVideoAndCannotMutateAfterReadyOrNavigationAway() = runBlocking {
        val first = video(1, 10, "CVH")
        val pending = video(2, 10, "Kodik")
        val release = CompletableDeferred<Unit>()
        val harness = harness(
            YummyDroidUiState(videos = LoadState.Ready(listOf(first, pending))),
            resolveBestPlayback = { candidates, _, _, _ ->
                val selected = candidates.single()
                if (selected == pending) release.await()
                ResolvedPlayback(selected, stream("https://stream.test/${selected.id}.m3u8"))
            },
        )
        try {
            harness.coordinator.play(request(first))
            harness.coordinator.play(request(pending))
            val loadingRoute = assertIs<AppRoute.Player>(harness.state.route)
            harness.coordinator.updatePendingPlaybackIntent(pending, false)
            harness.coordinator.updatePendingPlaybackIntent(pending, true)
            harness.coordinator.updatePendingPlaybackIntent(first, false)
            harness.coordinator.updatePendingPlaybackPosition(first, 42_000L)
            assertEquals(loadingRoute, harness.state.route)

            release.complete(Unit)
            harness.awaitPlayerStreamSettled()
            val readyRoute = assertIs<AppRoute.Player>(harness.state.route)
            harness.coordinator.updatePendingPlaybackIntent(pending, false)
            harness.coordinator.updatePendingPlaybackPosition(pending, 42_000L)
            assertEquals(readyRoute, harness.state.route)

            harness.update { it.copy(route = AppRoute.Details(pending.animeId)) }
            val navigated = harness.state
            harness.coordinator.updatePendingPlaybackIntent(pending, false)
            harness.coordinator.updatePendingPlaybackPosition(pending, 42_000L)
            assertEquals(navigated, harness.state)
        } finally {
            release.complete(Unit)
            harness.close()
        }
    }

    private fun harness(
        initialState: YummyDroidUiState,
        onMetadataFailure: (Throwable) -> Unit = { throw AssertionError("Unexpected metadata failure", it) },
        resolveLocalStream: suspend (VideoVariant) -> ResolvedVideoStream = { stream(it.localPlaybackUrl) },
        resolveBestPlayback: suspend (
            List<VideoVariant>,
            PreferredQuality,
            List<VideoVariant>,
            Boolean,
        ) -> ResolvedPlayback = { candidates, _, _, _ ->
            ResolvedPlayback(candidates.first(), stream("https://stream.test/master.m3u8"))
        },
        resolvePlaybackMetadata: suspend (
            ResolvedPlayback,
            List<VideoVariant>,
            PreferredQuality,
        ) -> ResolvedPlayback = { playback, _, _ -> playback },
        cachedSiteBaseUrl: () -> String = { "https://site.test" },
        offlineUnavailableMessage: () -> String = { "Unavailable offline" },
        sourceResolveTimeoutMessage: () -> String = { "Source did not respond" },
        sourceResolveTimeoutMs: Long = 30_000L,
        recoveryDelay: suspend (Long) -> Unit = {},
        recoveryClockMs: () -> Long = { 1_000L },
    ): Harness {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val harness = Harness(scope = scope, initialState = initialState)
        val sourceCoordinator = PlaybackSourceCoordinator(
            resolveLocalStream = resolveLocalStream,
            resolveBestPlayback = resolveBestPlayback,
            couldNotSelectSourceMessage = { "Could not select source" },
        )
        harness.coordinator = PlaybackSessionCoordinator(
            scope = scope,
            sourceCoordinator = sourceCoordinator,
            currentState = { harness.state },
            updateState = harness::update,
            resolvePlaybackMetadata = resolvePlaybackMetadata,
            cachedSiteBaseUrl = cachedSiteBaseUrl,
            offlineUnavailableMessage = offlineUnavailableMessage,
            sourceResolveTimeoutMessage = sourceResolveTimeoutMessage,
            onMetadataFailure = onMetadataFailure,
            sourceResolveTimeoutMs = sourceResolveTimeoutMs,
            recoveryDelay = recoveryDelay,
            recoveryClockMs = recoveryClockMs,
        )
        return harness
    }

    private fun request(
        video: VideoVariant,
        startPositionMs: Long = 0L,
        resumeChoicePositionMs: Long? = null,
        preferredQuality: PreferredQuality = PreferredQuality.Auto,
        playWhenReady: Boolean = true,
    ): PlaybackSessionRequest {
        return PlaybackSessionRequest(
            video = video,
            title = "Anime ${video.animeId}",
            startPositionMs = startPositionMs,
            preferredQuality = preferredQuality,
            resumeChoicePositionMs = resumeChoicePositionMs,
            playWhenReady = playWhenReady,
        )
    }

    private fun video(id: Long, animeId: Long, player: String): VideoVariant {
        return VideoVariant(
            id = id,
            animeId = animeId,
            player = player,
            dubbing = "AniLibria",
            episode = "1",
            url = "https://${player.lowercase()}.test/$id",
            index = 1,
            durationSeconds = 1_400,
            views = 0,
        )
    }

    private class Harness(
        private val scope: CoroutineScope,
        initialState: YummyDroidUiState,
    ) {
        var state: YummyDroidUiState = initialState
        val states = mutableListOf<YummyDroidUiState>()
        lateinit var coordinator: PlaybackSessionCoordinator

        fun update(transform: (YummyDroidUiState) -> YummyDroidUiState) {
            val updated = transform(state)
            if (updated != state) states += updated
            state = updated
        }

        fun close() {
            scope.cancel()
        }

        suspend fun awaitPlayerStreamSettled() {
            withTimeout(1_000L) {
                while (state.playerStream is LoadState.Loading) yield()
            }
        }
    }

    private companion object {
        fun stream(url: String): ResolvedVideoStream {
            return ResolvedVideoStream(url = url, mimeType = null, headers = emptyMap())
        }
    }
}
