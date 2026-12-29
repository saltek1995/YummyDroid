package me.yummydroid.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant

class VideoSubscriptionStateCoordinatorTest {
    @Test
    fun profileDeleteCommitsOnceEvenIfRefreshRequiresCaptcha() = runBlocking {
        val target = video(1, subscribed = true)
        val removed = subscription(0).copy(subscriptionId = 91, playerId = target.playerId)
        val deleted = mutableListOf<Long>()
        var refreshes = 0
        val harness = harness(
            initialState = detailsState(listOf(target), listOf(removed)),
            deleteSubscription = { deleted.add(it.subscriptionId) },
            fetchSubscriptions = {
                if (++refreshes == 1) throw CaptchaRequiredException("captcha")
                listOf(removed)
            },
        )
        harness.coordinator.unsubscribe(removed)
        assertIs<LoadState.Error>(harness.state.globalSubscriptions.load)
        assertEquals(false, harness.state.videos.readyListOrEmpty().single().subscribed)
        assertNotNull(harness.captchaRetry).invoke()
        assertEquals(listOf(91L), deleted)
        assertEquals(2, refreshes)
        assertEquals(LoadState.Ready(emptyList<VideoSubscription>()), harness.state.globalSubscriptions.load)
        harness.close()
    }

    @Test
    fun duplicateRemovalAndRefreshWaitForConfirmationAndDoNotResubmit() = runBlocking {
        val removed = subscription(1).copy(subscriptionId = 91)
        val other = subscription(2).copy(subscriptionId = 92)
        val confirm = CompletableDeferred<Boolean>()
        var deletes = 0
        var reads = 0
        val harness = harness(
            initialState = detailsState(detailsSubscriptions = listOf(removed, other)),
            deleteSubscription = { deletes++; confirm.await() },
            fetchSubscriptions = { reads++; listOf(removed, other) },
        )
        try {
            harness.coordinator.unsubscribe(removed)
            assertTrue(harness.state.globalSubscriptions.busy)
            assertEquals(listOf(removed, other), harness.state.globalSubscriptions.rows)
            harness.coordinator.unsubscribe(removed)
            harness.coordinator.synchronize()
            assertEquals(0, reads)
            confirm.complete(true)
            yield()
            assertEquals(1, deletes)
            assertEquals(1, reads)
            assertEquals(listOf(other), harness.state.globalSubscriptions.rows)
            assertEquals(false, harness.state.globalSubscriptions.busy)
        } finally {
            harness.close()
        }
    }

    @Test
    fun removalCaptchaCannotRetryForAReplacementSessionWithTheSameProfileId() = runBlocking {
        val row = subscription(1).copy(subscriptionId = 91)
        var deletes = 0
        val harness = harness(
            initialState = detailsState(detailsSubscriptions = listOf(row)),
            deleteSubscription = { deletes++; throw CaptchaRequiredException("captcha") },
        )
        try {
            harness.coordinator.unsubscribe(row)
            val retry = assertNotNull(harness.captchaRetry)
            harness.coordinator.clear()
            retry()
            assertEquals(1, deletes)
            assertEquals(listOf(row), harness.state.globalSubscriptions.rows)
            assertEquals(false, harness.state.globalSubscriptions.busy)
        } finally {
            harness.close()
        }
    }

    @Test
    fun cancellingAnUnconfirmedRemovalReleasesTheInboxWithoutChangingVideosOrReloading() = runBlocking {
        val row = subscription(1).copy(subscriptionId = 91)
        val confirm = CompletableDeferred<Boolean>()
        val original = detailsState(listOf(video(1, subscribed = true)), listOf(row))
        var reads = 0
        val harness = harness(
            initialState = original,
            deleteSubscription = { confirm.await() },
            fetchSubscriptions = { reads++; emptyList() },
        )
        try {
            harness.coordinator.unsubscribe(row)
            assertTrue(harness.state.globalSubscriptions.busy)
            harness.coordinator.clear()
            confirm.complete(true)
            yield()
            assertEquals(original.globalSubscriptions, harness.state.globalSubscriptions)
            assertEquals(original.videos, harness.state.videos)
            assertEquals(0, reads)
        } finally {
            harness.close()
        }
    }

    @Test
    fun offlineSynchronizationPublishesEmptyReadyStateWithoutRequest() {
        var requests = 0
        val harness = harness(
            initialState = detailsState().copy(
                forcedOfflineMode = true,
                globalSubscriptions = SubscriptionInboxState(LoadState.Ready(listOf(subscription(1)))),
            ),
            fetchSubscriptions = {
                requests += 1
                emptyList()
            },
        )

        harness.coordinator.synchronize()

        assertEquals(0, requests)
        assertEquals(emptyList(), harness.state.globalSubscriptions.load.readyListOrEmpty())
        harness.close()
    }

    @Test
    fun synchronizationPublishesLoadingThenExactGlobalAndDetailsState() {
        val resolved = subscription(videoId = 1)
        val harness = harness(
            initialState = detailsState(),
            fetchSubscriptions = { listOf(resolved) },
        )

        harness.coordinator.synchronize()

        assertIs<LoadState.Loading>(harness.states.first().globalSubscriptions.load)
        assertEquals(listOf(resolved), harness.state.globalSubscriptions.load.readyListOrEmpty())
        assertEquals(1, harness.cacheCurrentCalls)
        harness.close()
    }

    @Test
    fun synchronizationUsesActiveProfileId() {
        var requestedProfileId: Long? = null
        val harness = harness(
            initialState = detailsState(),
            fetchSubscriptions = { profileId ->
                requestedProfileId = profileId
                emptyList()
            },
        )

        harness.coordinator.synchronize()

        assertEquals(42L, requestedProfileId)
        harness.close()
    }

    @Test
    fun profileRefreshDoesNotOverwriteDetailsVideoSubscriptionState() {
        val harness = harness(
            initialState = detailsState(videos = listOf(video(id = 1, subscribed = true))),
            fetchSubscriptions = { emptyList() },
        )

        harness.coordinator.synchronize()

        assertEquals(emptyList(), harness.state.globalSubscriptions.load.readyListOrEmpty())
        assertEquals(true, harness.state.videos.readyListOrEmpty().single().subscribed)
        harness.close()
    }

    @Test
    fun synchronizationKeepsServerEntryWithoutLocalResolution() {
        val resolved = subscription(videoId = 0, voice = "MiraiDUB")
        val harness = harness(
            initialState = detailsState(),
            fetchSubscriptions = { listOf(resolved) },
        )

        harness.coordinator.synchronize()

        assertEquals(listOf(resolved), harness.state.globalSubscriptions.load.readyListOrEmpty())
        harness.close()
    }

    @Test
    fun newerSynchronizationCancelsOlderRequest() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var request = 0
        val harness = harness(
            initialState = detailsState(),
            fetchSubscriptions = {
                request += 1
                if (request == 1) {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                    listOf(subscription(videoId = 1))
                } else {
                    listOf(subscription(videoId = 2))
                }
            },
        )

        harness.coordinator.synchronize()
        firstStarted.await()
        harness.coordinator.synchronize()
        releaseFirst.complete(Unit)
        yield()

        assertEquals(listOf(2L), harness.state.globalSubscriptions.load.readyListOrEmpty().map { it.videoId })
        harness.close()
    }

    @Test
    fun toggleMutatesSelectedVideoAndPublishesServerState() {
        val targetVideos = listOf(
            video(id = 1, player = "Alloha", playerId = 7),
            video(id = 3, player = "Alloha", playerId = 7).copy(episode = "2", index = 2),
            video(id = 2, player = "CVH", playerId = 8),
        )
        val subscribedIds = mutableListOf<Long>()
        val harness = harness(
            initialState = detailsState(videos = targetVideos),
            fetchSubscriptions = {
                listOf(subscription(videoId = 1))
            },
            subscribeVideo = { id ->
                subscribedIds += id
                true
            },
        )

        harness.coordinator.toggle(targetVideos.first(), showNotice = true)

        assertEquals(listOf(1L), subscribedIds)
        assertEquals(listOf(1L), harness.state.globalSubscriptions.load.readyListOrEmpty().map { it.videoId })
        assertEquals(listOf(true, true, false), harness.state.videos.readyListOrEmpty().map { it.subscribed })
        assertEquals(listOf(true), harness.notices)
        assertEquals(listOf(10L), harness.cachedAnimeIds)
        harness.close()
    }

    @Test
    fun toggleUnsubscribesUsingCurrentSelectedVideoIdWhenServerOmitsIt() {
        val selectedVideo = video(id = 1, subscribed = true)
        val serverSubscription = subscription(videoId = 0)
        val unsubscribedIds = mutableListOf<Long>()
        val harness = harness(
            initialState = detailsState(
                videos = listOf(selectedVideo),
                detailsSubscriptions = listOf(serverSubscription),
            ),
            fetchSubscriptions = { emptyList() },
            unsubscribeVideo = { videoId ->
                unsubscribedIds += videoId
                true
            },
        )

        harness.coordinator.toggle(selectedVideo, showNotice = true)

        assertEquals(listOf(1L), unsubscribedIds)
        assertEquals(emptyList(), harness.state.globalSubscriptions.load.readyListOrEmpty())
        assertEquals(false, harness.state.videos.readyListOrEmpty().single().subscribed)
        assertEquals(listOf(false), harness.notices)
        harness.close()
    }

    @Test
    fun captchaFailureKeepsServerStateAndPublishesRetry() {
        val existing = subscription(videoId = 9, voice = "Existing")
        val target = video(1)
        val harness = harness(
            initialState = detailsState(
                videos = listOf(target),
                detailsSubscriptions = listOf(existing),
            ),
            subscribeVideo = { throw CaptchaRequiredException("captcha") },
        )

        harness.coordinator.toggle(target, showNotice = true)

        assertEquals(false, harness.state.videos.readyListOrEmpty().single().subscribed)
        assertIs<CaptchaRequiredException>(harness.captchaThrowable)
        assertNotNull(harness.captchaRetry)
        assertTrue(harness.states.none { state ->
            state.videos.readyListOrEmpty().any { it.id == target.id && it.subscribed }
        })
        harness.close()
    }

    @Test
    fun rejectedToggleDoesNotChangeVideoSubscriptionState() {
        val target = video(1)
        val harness = harness(
            initialState = detailsState(videos = listOf(target)),
            subscribeVideo = { false },
        )

        harness.coordinator.toggle(target, showNotice = true)

        assertEquals(false, harness.state.videos.readyListOrEmpty().single().subscribed)
        assertEquals(listOf(SUBSCRIPTION_ENABLE_FAILED_KEY), harness.errorNotices)
        assertEquals(emptyList(), harness.notices)
        harness.close()
    }

    @Test
    fun unsubscribeFailureReloadsServerStateAndPublishesLocalError() {
        val removed = subscription(videoId = 1)
        val retained = subscription(videoId = 2, voice = "Other")
        val harness = harness(
            initialState = detailsState(
                videos = listOf(video(1), video(2, voice = "Other")),
                detailsSubscriptions = listOf(removed, retained),
            ).copy(globalSubscriptions = SubscriptionInboxState(LoadState.Ready(listOf(removed, retained)))),
            fetchSubscriptions = { listOf(removed, retained) },
            unsubscribeVideo = { error("unsubscribe failed") },
        )

        harness.coordinator.unsubscribe(removed)

        assertEquals(setOf(1L, 2L), harness.state.globalSubscriptions.load.readyListOrEmpty().map { it.videoId }.toSet())
        assertEquals(listOf("unsubscribe failed"), harness.errorNotices)
        assertNull(harness.state.auth.error)
        assertTrue(harness.states.any { state ->
            state.globalSubscriptions.load.readyListOrEmpty().none { it.videoId == removed.videoId }
        })
        harness.close()
    }

    @Test
    fun profileUnsubscribeResolvesMissingVideoIdWithOneTargetedAnimeRequest() {
        val removed = subscription(videoId = 0)
        val fetchedAnimeIds = mutableListOf<Long>()
        val unsubscribedIds = mutableListOf<Long>()
        val harness = harness(
            initialState = detailsState(
                videos = emptyList(),
                detailsSubscriptions = listOf(removed),
            ),
            fetchSubscriptions = { emptyList() },
            fetchVideos = { animeId ->
                fetchedAnimeIds += animeId
                listOf(video(id = 31, playerId = removed.playerId))
            },
            unsubscribeVideo = { videoId ->
                unsubscribedIds += videoId
                true
            },
        )

        harness.coordinator.unsubscribe(removed)

        assertEquals(listOf(10L), fetchedAnimeIds)
        assertEquals(listOf(31L), unsubscribedIds)
        assertEquals(emptyList(), harness.state.globalSubscriptions.load.readyListOrEmpty())
        harness.close()
    }

    @Test
    fun profileUnsubscribeCommitsMatchingFallbackTargetBeforeRefreshFailure() {
        val subscribed = video(id = 31, playerId = 7, subscribed = true)
        val otherVoice = video(id = 32, playerId = 7, voice = "Other", subscribed = true)
        val removed = subscription(videoId = 0).copy(playerId = 7)
        val unsubscribedIds = mutableListOf<Long>()
        val subscribedIds = mutableListOf<Long>()
        var requests = 0
        val harness = harness(
            initialState = detailsState(
                videos = listOf(subscribed, otherVoice),
                detailsSubscriptions = listOf(removed),
            ).copy(route = AppRoute.Player(subscribed, "Anime 10")),
            fetchSubscriptions = {
                requests += 1
                error("refresh failed")
            },
            unsubscribeVideo = { videoId ->
                unsubscribedIds += videoId
                true
            },
            subscribeVideo = { videoId ->
                subscribedIds += videoId
                true
            },
        )

        harness.coordinator.unsubscribe(removed)

        assertEquals(listOf(31L), unsubscribedIds)
        assertEquals(listOf(false, true), harness.state.videos.readyListOrEmpty().map { it.subscribed })
        assertEquals(false, (harness.state.route as AppRoute.Player).video.subscribed)
        assertIs<LoadState.Error>(harness.state.globalSubscriptions.load)
        harness.coordinator.toggle(subscribed, showNotice = false)

        assertEquals(listOf(31L), subscribedIds)
        assertTrue(requests >= 1)
        harness.close()
    }

    @Test
    fun captchaSynchronizationPublishesTerminalErrorWithoutAdditionalRequests() = runBlocking {
        var requests = 0
        val harness = harness(
            initialState = detailsState(),
            fetchSubscriptions = {
                requests += 1
                throw CaptchaRequiredException("captcha")
            },
        )

        harness.coordinator.synchronize()
        harness.coordinator.clear()

        assertIs<LoadState.Error>(harness.state.globalSubscriptions.load)
        assertIs<CaptchaRequiredException>(harness.captchaThrowable)
        assertNotNull(harness.captchaRetry)
        assertEquals(1, requests)
        harness.close()
    }

    @Test
    fun pressingTwiceBeforeTheResponseSendsOneRequestAndLeavesTheSubscriptionOn() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val target = video(1)
        val harness = harness(
            initialState = detailsState(videos = listOf(target)),
            subscribeVideo = { calls++; release.await(); true },
            unsubscribeVideo = { calls++; true },
        )
        try {
            harness.coordinator.toggle(target, showNotice = false)
            harness.coordinator.toggle(target.copy(), showNotice = false)
            assertEquals(target, harness.state.voiceEdit.pending)
            assertEquals(false, harness.state.videos.readyListOrEmpty().single().subscribed)
            release.complete(Unit)
            yield()
            assertEquals(1, calls)
            assertEquals(true, harness.state.videos.readyListOrEmpty().single().subscribed)
            assertEquals(VoiceSubscriptionEdit(), harness.state.voiceEdit)
        } finally {
            harness.close()
        }
    }

    @Test
    fun clearCancelsInFlightMutationBeforeAnotherAccountCanBePopulated() = runBlocking {
        val mutationStarted = CompletableDeferred<Unit>()
        val releaseMutation = CompletableDeferred<Unit>()
        val target = video(1)
        val harness = harness(
            initialState = detailsState(videos = listOf(target)),
            subscribeVideo = {
                mutationStarted.complete(Unit)
                releaseMutation.await()
                true
            },
        )

        harness.coordinator.toggle(target, showNotice = false)
        mutationStarted.await()
        harness.coordinator.clear()
        harness.state = harness.state.copy(
            auth = AuthUiState(),
            globalSubscriptions = SubscriptionInboxState(),
            detailsExtras = LoadState.Ready(AnimeDetailsExtras()),
        )
        releaseMutation.complete(Unit)
        yield()

        assertEquals(emptyList(), harness.state.globalSubscriptions.load.readyListOrEmpty())
        assertEquals(false, harness.state.videos.readyListOrEmpty().single().subscribed)
        harness.close()
    }

    private fun harness(
        initialState: YummyDroidUiState,
        fetchSubscriptions: suspend (Long) -> List<VideoSubscription> = { emptyList() },
        fetchVideos: suspend (Long) -> List<VideoVariant> = { emptyList() },
        subscribeVideo: suspend (Long) -> Boolean = { true },
        unsubscribeVideo: suspend (Long) -> Boolean = { true },
        deleteSubscription: suspend (VideoSubscription) -> Boolean = { error("Unexpected subscription deletion") },
    ): Harness {
        return Harness(
            initialState = initialState,
            fetchSubscriptions = fetchSubscriptions,
            fetchVideos = fetchVideos,
            subscribeVideo = subscribeVideo,
            unsubscribeVideo = unsubscribeVideo,
            deleteSubscription = deleteSubscription,
        )
    }

    private class Harness(
        initialState: YummyDroidUiState,
        fetchSubscriptions: suspend (Long) -> List<VideoSubscription>,
        fetchVideos: suspend (Long) -> List<VideoVariant>,
        subscribeVideo: suspend (Long) -> Boolean,
        unsubscribeVideo: suspend (Long) -> Boolean,
        deleteSubscription: suspend (VideoSubscription) -> Boolean,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var state = initialState
        val states = mutableListOf<YummyDroidUiState>()
        val cachedAnimeIds = mutableListOf<Long>()
        val notices = mutableListOf<Boolean>()
        val errorNotices = mutableListOf<String>()
        var cacheCurrentCalls = 0
        var captchaThrowable: Throwable? = null
        var captchaRetry: (suspend () -> Unit)? = null

        private val backend = VideoSubscriptionCoordinator(
            fetchSubscriptions = fetchSubscriptions,
            fetchVideos = fetchVideos,
            subscribeVideo = subscribeVideo,
            unsubscribeVideo = unsubscribeVideo,
            deleteSubscription = deleteSubscription,
        )
        val coordinator = VideoSubscriptionStateCoordinator(
            scope = scope,
            subscriptions = backend,
            currentState = { state },
            updateState = { transform ->
                state = transform(state)
                states += state
            },
            requestCaptchaRetry = { throwable, retry ->
                captchaThrowable = throwable
                captchaRetry = retry
                true
            },
            cacheDetailsRouteState = cachedAnimeIds::add,
            cacheCurrentDetailsRouteState = { cacheCurrentCalls += 1 },
            showToggleNotice = notices::add,
            showErrorNotice = errorNotices::add,
        )

        fun close() {
            scope.cancel()
        }
    }

    private companion object {
        fun detailsState(
            videos: List<VideoVariant> = listOf(video(1)),
            detailsSubscriptions: List<VideoSubscription> = emptyList(),
        ): YummyDroidUiState {
            return YummyDroidUiState(
                route = AppRoute.Details(10),
                auth = AuthUiState(profile = UserProfile(id = 42, nickname = "User", avatarUrl = "")),
                details = LoadState.Ready(details()),
                detailsExtras = LoadState.Ready(AnimeDetailsExtras()),
                videos = LoadState.Ready(videos),
                globalSubscriptions = SubscriptionInboxState(LoadState.Ready(detailsSubscriptions)),
            )
        }

        fun subscription(
            videoId: Long,
            voice: String = "Voice",
        ): VideoSubscription {
            return VideoSubscription(
                animeId = 10,
                title = "Anime 10",
                posterUrl = "poster.jpg",
                player = if (videoId == 2L) "CVH" else "Alloha",
                dubbing = voice,
                playerId = videoId + 6,
                videoId = videoId,
            )
        }

        fun video(
            id: Long,
            player: String = "Alloha",
            playerId: Long = id + 6,
            voice: String = "Voice",
            subscribed: Boolean = false,
        ): VideoVariant {
            return VideoVariant(
                id = id,
                animeId = 10,
                player = player,
                playerId = playerId,
                dubbing = voice,
                episode = "1",
                url = "https://video.test/$id",
                index = id.toInt(),
                durationSeconds = null,
                views = 0,
                subscribed = subscribed,
            )
        }

        fun details(): AnimeDetails {
            return AnimeDetails(
                id = 10,
                title = "Anime 10",
                otherTitles = emptyList(),
                description = "",
                posterUrl = "poster.jpg",
                backdropUrl = null,
                year = 2026,
                rating = null,
                views = 0,
                status = "ongoing",
                type = "Series",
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
    }
}
