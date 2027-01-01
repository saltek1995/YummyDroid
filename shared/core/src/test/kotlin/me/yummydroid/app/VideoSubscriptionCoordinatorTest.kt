package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.detailsSubscriptionSourceGroups

class VideoSubscriptionCoordinatorTest {
    @Test
    fun aDuplicateTapCannotUndoAnInFlightEditOrCompleteANewSessionsEdit() {
        val states = mutableListOf<VoiceSubscriptionEdit>()
        val edits = VoiceSubscriptionEdits { states += it }
        val row = video(8, "Kodik", 3, "Studio")
        val first = checkNotNull(edits.begin(row))
        assertEquals(null, edits.begin(row.copy()))
        assertEquals(1, states.size)
        edits.clear()
        val second = checkNotNull(edits.begin(row))
        first.finish(failed = true)
        assertSame(row, states.last().pending)
        second.finish(failed = true)
        assertSame(row, states.last().failed)
        checkNotNull(edits.begin(row)).finish()
        assertEquals(VoiceSubscriptionEdit(), states.last())
    }

    @Test
    fun titleUsesFirstEpisodeAndProjectsTheConfirmationOnlyToItsPlayerAndVoice() = runBlocking {
        val first = video(8, "Kodik", 3, "Studio")
        val later = first.copy(id = 9, index = 2, subscribed = true)
        val subtitles = first.copy(id = 6, dubbing = "Субтитры Studio", subscribed = true)
        val otherPlayer = first.copy(id = 5, playerId = 4, player = "Sibnet", subscribed = true)
        val otherTitle = first.copy(animeId = 11, subscribed = true)
        val episodes = listOf(later, first, subtitles, otherPlayer, otherTitle)
        val rows = episodes.detailsSubscriptionSourceGroups(animeId = 10)
        val selected = rows.single { it.id == 8L }
        assertEquals(3, rows.size)
        assertEquals(true, selected.subscribed)
        val calls = mutableListOf<Pair<Long, Boolean>>()
        val controller = coordinator(
            subscribeVideo = { calls.add(it to true) },
            unsubscribeVideo = { calls.add(it to false) },
        )

        val removed = controller.toggle(selected, episodes)
        val confirmed = removed.applyTo(episodes)
        assertEquals(listOf(false, false, true, true, true), confirmed.map { it.subscribed })
        assertSame(subtitles, removed.applyTo(subtitles))
        // A queued action must see the latest confirmation, even when its original row is stale.
        val restored = controller.toggle(selected, confirmed)
        assertEquals(true, restored.subscribed)
        assertEquals(listOf(8L to false, 8L to true), calls)
    }

    @Test
    fun invalidTargetAndUnconfirmedRemovalNeverProduceAChange() = runBlocking {
        val calls = mutableListOf<Long>()
        val controller = coordinator(unsubscribeVideo = {
            calls += it
            false
        })
        val selected = video(8, "Kodik", 3, "Studio").copy(subscribed = true)
        val invalid = assertFailsWith<IllegalStateException> {
            controller.toggle(selected.copy(id = 0), emptyList())
        }
        assertEquals(SUBSCRIPTION_TARGET_NOT_FOUND_KEY, invalid.message)
        val rejected = assertFailsWith<IllegalStateException> { controller.toggle(selected, emptyList()) }
        assertEquals(SUBSCRIPTION_DISABLE_FAILED_KEY, rejected.message)
        assertEquals(listOf(8L), calls)
    }

    @Test
    fun legacyRemovalWithAKnownVideoDoesNotFetchOrGuessAReplacement() = runBlocking {
        val removed = mutableListOf<Long>()
        val coordinator = coordinator(
            fetchVideos = { error("The subscription already identifies the video") },
            unsubscribeVideo = { removed.add(it) },
        )
        val target = subscription(10, "Alloha", 7).copy(videoId = 42)
        assertEquals(42L, coordinator.removeSubscription(target))
        assertEquals(listOf(42L), removed)
    }

    @Test
    fun profileRemovalUsesServerSubscriptionIdWithoutGuessingAnEpisode() = runBlocking {
        val target = subscription(10, "Alloha", 7).copy(subscriptionId = 456)
        val deleted = mutableListOf<VideoSubscription>()
        val coordinator = coordinator(
            fetchVideos = { error("No episode lookup needed") },
            unsubscribeVideo = { error("Wrong endpoint") },
            deleteSubscription = { deleted.add(it) },
        )
        coordinator.removeSubscription(target, emptyList())
        assertEquals(listOf(target), deleted)
    }

    @Test
    fun legacyRemovalRejectsAmbiguousVoicesAndConflictingPlayerIds() = runBlocking {
        val videos = listOf("Voice A", "Voice B").mapIndexed { index, voice ->
            video(10L + index, "Alloha", 7, voice).copy(subscribed = true)
        }
        val coordinator = coordinator(fetchVideos = { videos }, unsubscribeVideo = { error("Wrong target") })
        for (target in listOf(subscription(10, "Alloha", 7), subscription(10, "Alloha", 8).copy(dubbing = "Voice A"))) {
            val failure = assertFailsWith<IllegalStateException> {
                coordinator.removeSubscription(target, videos)
            }
            assertEquals(SUBSCRIPTION_TARGET_NOT_FOUND_KEY, failure.message)
        }
    }

    @Test
    fun subscriptionLoadingUsesActiveProfileId() = runBlocking {
        var requestedProfileId: Long? = null
        val coordinator = coordinator(
            fetchSubscriptions = { profileId ->
                requestedProfileId = profileId
                emptyList()
            },
        )

        coordinator.loadSubscriptions(profileId = 42)

        assertEquals(42L, requestedProfileId)
    }

    @Test
    fun subscriptionLoadingReturnsServerResponseWithoutLocalResolution() = runBlocking {
        val serverSubscription = subscription(animeId = 10, player = "Alloha", playerId = 7)
        val coordinator = coordinator(
            fetchSubscriptions = { listOf(serverSubscription) },
        )

        val subscriptions = coordinator.loadSubscriptions(profileId = 42)

        assertEquals(listOf(serverSubscription), subscriptions)
    }

    @Test
    fun mutationUpdatesOneSelectedVideoAndReturnsServerState() = runBlocking {
        val serverSubscriptions = listOf(
            subscription(10, "Alloha", 7).copy(dubbing = "MiraiDUB", videoId = 1),
        )
        val subscribedIds = mutableListOf<Long>()
        val coordinator = coordinator(
            fetchSubscriptions = { serverSubscriptions },
            subscribeVideo = {
                subscribedIds += it
                true
            },
        )

        coordinator.setSubscription(videoId = 1, subscribed = true)
        val subscriptions = coordinator.loadSubscriptions(profileId = 42)

        assertEquals(listOf(1L), subscribedIds)
        assertEquals(serverSubscriptions, subscriptions)
    }

    @Test
    fun profileRefreshFailureDoesNotChangeConfirmedMutationResult() = runBlocking {
        val subscribedIds = mutableListOf<Long>()
        val coordinator = coordinator(
            fetchSubscriptions = { error("subscription refresh failed") },
            subscribeVideo = {
                subscribedIds += it
                true
            },
        )

        coordinator.setSubscription(videoId = 1, subscribed = true)

        assertEquals(listOf(1L), subscribedIds)
        assertFailsWith<IllegalStateException> {
            coordinator.loadSubscriptions(profileId = 42)
        }
        Unit
    }

    @Test
    fun removalFailureIsPropagatedWithoutPublishingLocalState() = runBlocking {
        val coordinator = coordinator(unsubscribeVideo = { error("captcha required") })

        assertFailsWith<IllegalStateException> {
            coordinator.setSubscription(videoId = 1, subscribed = false)
        }
        Unit
    }

    @Test
    fun falseMutationResponseIsRejected() = runBlocking {
        val coordinator = coordinator(subscribeVideo = { false })

        val error = assertFailsWith<IllegalStateException> {
            coordinator.setSubscription(videoId = 1, subscribed = true)
        }

        assertEquals(SUBSCRIPTION_ENABLE_FAILED_KEY, error.message)
    }

    @Test
    fun subscriptionLoadingDoesNotPerformAutomaticUnsubscribe() = runBlocking {
        val removedVideoIds = mutableListOf<Long>()
        val serverSubscriptions = listOf(
            subscription(10, "Alloha", 7).copy(dubbing = "MiraiDUB", videoId = 1),
            subscription(11, "CVH", 8).copy(dubbing = "AniDUB", videoId = 2),
        )
        val coordinator = coordinator(
            fetchSubscriptions = { serverSubscriptions },
            unsubscribeVideo = {
                removedVideoIds += it
                true
            },
        )

        val subscriptions = coordinator.loadSubscriptions(profileId = 42)

        assertEquals(emptyList(), removedVideoIds)
        assertEquals(serverSubscriptions, subscriptions)
    }

    @Test
    fun removalResolvesMissingServerVideoIdFromCurrentAnimeVideos() = runBlocking {
        val fetchedAnimeIds = mutableListOf<Long>()
        val unsubscribedIds = mutableListOf<Long>()
        val coordinator = coordinator(
            fetchSubscriptions = { emptyList() },
            fetchVideos = { animeId ->
                fetchedAnimeIds += animeId
                listOf(video(id = 42, player = "Alloha", playerId = 7, voice = "Voice"))
            },
            unsubscribeVideo = { videoId ->
                unsubscribedIds += videoId
                true
            },
        )

        val removedVideoId = coordinator.removeSubscription(
            subscription = subscription(10, "Alloha", 7).copy(dubbing = "Voice"),
            fallbackVideos = emptyList(),
        )

        assertEquals(listOf(10L), fetchedAnimeIds)
        assertEquals(listOf(42L), unsubscribedIds)
        assertEquals(42L, removedVideoId)
    }

    @Test
    fun removalUsesAlreadyLoadedAnimeVideosWithoutAnotherRequest() = runBlocking {
        val fetchedAnimeIds = mutableListOf<Long>()
        val unsubscribedIds = mutableListOf<Long>()
        val coordinator = coordinator(
            fetchVideos = { animeId ->
                fetchedAnimeIds += animeId
                emptyList()
            },
            unsubscribeVideo = { videoId ->
                unsubscribedIds += videoId
                true
            },
        )

        coordinator.removeSubscription(
            subscription = subscription(10, "Alloha", 7).copy(dubbing = "Voice"),
            fallbackVideos = listOf(video(id = 41, player = "Alloha", playerId = 7, voice = "Voice")),
        )

        assertEquals(emptyList(), fetchedAnimeIds)
        assertEquals(listOf(41L), unsubscribedIds)
    }

    @Test
    fun removalDoesNotGuessFromAnotherSourceOrVoice() = runBlocking {
        val unsubscribedIds = mutableListOf<Long>()
        val coordinator = coordinator(
            fetchVideos = {
                listOf(video(id = 50, player = "CVH", playerId = 8, voice = "Other"))
            },
            unsubscribeVideo = { videoId ->
                unsubscribedIds += videoId
                true
            },
        )

        assertFailsWith<IllegalStateException> {
            coordinator.removeSubscription(
                subscription = subscription(10, "Alloha", 7).copy(dubbing = "Voice"),
                fallbackVideos = emptyList(),
            )
        }

        assertEquals(emptyList(), unsubscribedIds)
    }

    @Test
    fun refreshFailureKeepsTheOtherSubscriptionWithoutRevivingAConfirmedRemoval() = runBlocking {
        val removed = subscription(10, "Kodik", 3).copy(subscriptionId = 7)
        val kept = removed.copy(subscriptionId = 8)
        val initial = SubscriptionInboxState(LoadState.Ready(listOf(removed, kept)))
        val states = mutableListOf<SubscriptionInboxState>()
        val failed = coordinator(fetchSubscriptions = { error("offline") })
        failed.refreshInbox(42, initial.removed(removed), { it.message.orEmpty() }, states::add)
        assertEquals(listOf(true, false), states.map { it.busy })
        assertEquals(listOf(listOf(kept), listOf(kept)), states.map { it.rows })
        assertEquals("offline", states.last().error)
        coordinator().refreshInbox(42, states.last(), { "error" }, states::add)
        assertEquals(emptyList(), states.last().rows)
        assertEquals(null, states.last().error)
    }

    @Test
    fun switchingViewerDuringRefreshCannotExposeThePreviousListWhenOffline() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var viewer = 42L
        var current = SubscriptionInboxState(LoadState.Ready(listOf(subscription(10, "Kodik", 3))))
        val secondViewerStates = mutableListOf<SubscriptionInboxState>()
        val inbox = ClientSubscriptionInbox(
            subscriptions = coordinator(fetchSubscriptions = { owner ->
                if (owner == 42L) {
                    started.complete(Unit)
                    awaitCancellation()
                }
                error("offline")
            }),
            viewer = { viewer },
            state = { current },
            publish = { current = it; if (viewer == 43L) secondViewerStates += it },
            loadError = { it.message.orEmpty() },
            onRemoved = { _, _, _ -> error("Unexpected removal") },
            onRemoveFailure = { _, _ -> error("Unexpected removal") },
        )
        coroutineScope {
            inbox.refresh(this)
            started.await()
            assertEquals(1, current.rows?.size)
            viewer = 43L
            inbox.refresh(this)
        }
        assertEquals(listOf(true, false), secondViewerStates.map { it.busy })
        assertEquals(listOf(null, null), secondViewerStates.map { it.rows })
        assertEquals("offline", current.error)
    }

    @Test
    fun leavingDuringRefreshRestoresThePreviousInboxAndAllowsRetry() = runBlocking {
        val original = SubscriptionInboxState(LoadState.Ready(listOf(subscription(10, "Kodik", 3))))
        var current = original
        val controller = coordinator(fetchSubscriptions = { throw CancellationException() })
        assertFailsWith<CancellationException> {
            controller.refreshInbox(42, current, { "failed" }, { current = it })
        }
        assertSame(original, current)
        assertEquals(false, current.busy)
        coordinator().refreshInbox(42, current, { "failed" }, { current = it })
        assertEquals(emptyList(), current.rows)
    }

    @Test
    fun cancellationFromSubscriptionRequestIsPropagated() {
        val coordinator = coordinator(
            fetchSubscriptions = { throw CancellationException("cancelled") },
        )

        assertFailsWith<CancellationException> {
            runBlocking { coordinator.loadSubscriptions(profileId = 42) }
        }
    }

    private fun coordinator(
        fetchSubscriptions: suspend (Long) -> List<VideoSubscription> = { emptyList() },
        fetchVideos: suspend (Long) -> List<VideoVariant> = { emptyList() },
        subscribeVideo: suspend (Long) -> Boolean = { true },
        unsubscribeVideo: suspend (Long) -> Boolean = { true },
        deleteSubscription: suspend (VideoSubscription) -> Boolean = { error("Unexpected subscription deletion") },
    ) = VideoSubscriptionCoordinator(
        fetchSubscriptions, fetchVideos,
        subscribeVideo = subscribeVideo,
        unsubscribeVideo = unsubscribeVideo,
        deleteSubscription = deleteSubscription,
    )

    private fun subscription(animeId: Long, player: String, playerId: Long): VideoSubscription {
        return VideoSubscription(
            animeId = animeId,
            title = "Anime $animeId",
            posterUrl = "poster-$animeId.jpg",
            player = player,
            dubbing = "",
            playerId = playerId,
        )
    }

    private fun video(id: Long, player: String, playerId: Long, voice: String) =
        episodeFixture(1, animeId = 10, player = player, dubbing = voice)
            .copy(id = id, playerId = playerId, url = "https://video.test/$id")
}
