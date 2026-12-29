package me.yummydroid.app

import me.yummydroid.app.data.SimilarTitlesResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.AnimeRatingBucket
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.RatingDetails
import me.yummydroid.app.data.TitleRatingActions
import me.yummydroid.app.data.UserProfile

class AnimeDetailsExtrasCoordinatorTest {
    @Test
    fun localTitleDoesNotSendACommentEvenWhenTheViewerIsLoggedIn() = runBlocking {
        val state = YummyDroidUiState(
            route = AppRoute.Details(10), savedTitleId = 10, auth = AuthUiState(profile = UserProfile(1, "User", "")),
        )
        val coordinator = AnimeCommentSubmissionCoordinator(
            this, SerialStateOperationCoordinator(), { state }, { error("Unexpected submission") },
            send = { _, _, _ -> error("Local title") }, onSent = { _, _ -> }, onFailure = { _, _ -> },
        )
        coordinator.submit(10, 1, "Draft")
        assertNull(state.commentSubmission)
    }

    @Test
    fun delayedExtrasCannotRestoreFailedOptimisticRatingOrEraseLoggedInRating() = runBlocking {
        val ratings = AnimeRatingCoordinator({ mapOf(10L to 7) }, { _, _ -> },
            TitleRatingActions { _, _ -> error("write failed") }, { null }, kotlinx.coroutines.Dispatchers.Unconfined)
        ratings.restore(42)
        val pending = ratings.stage(10, 9)
        val extras = coordinator(
            fetchRatingSummary = { runCatching { ratings.submit(pending) }; AnimeRatingSummary() },
            resolveEffectiveRating = ratings::effectiveRating,
        )
        val loaded = extras.load(request(isAuthenticated = true))
        assertEquals(7, loaded.rating.userRating)
        assertEquals(7, ratings.snapshot()[10L])
    }

    @Test
    fun completedCommentAcknowledgesItsDraftAfterNavigationWithoutUpdatingAnotherAnime() = runBlocking {
        val state = MutableStateFlow(YummyDroidUiState(route = AppRoute.Details(10), auth = AuthUiState(profile = UserProfile(1, "User", ""))))
        val response = CompletableDeferred<AnimeComment?>()
        val coordinator = AnimeCommentSubmissionCoordinator(
            this, SerialStateOperationCoordinator(), { state.value }, { state.update(it) },
            send = { _, _, _ -> response.await() },
            onSent = { _, _ -> error("Must not insert into the newly opened anime") },
            onFailure = { _, _ -> error("Must not show an error on another anime") },
        )
        coordinator.submit(10, 1, "Draft")
        yield()
        state.update { it.copy(route = AppRoute.Details(20)) }
        response.complete(comment(1))
        withTimeout(2_000) { state.first { it.commentSubmission?.status == CommentSubmissionStatus.Sent } }
        assertEquals(10, state.value.commentSubmission!!.animeId)
        assertEquals("", state.value.commentSubmission!!.confirmedDraft("Draft"))
    }

    @Test
    fun commentDraftSurvivesFailureAndDuplicatePressUntilSuccessfulRetry() = runBlocking {
        val state = MutableStateFlow(YummyDroidUiState(route = AppRoute.Details(10), auth = AuthUiState(profile = UserProfile(1, "User", ""))))
        val response = CompletableDeferred<AnimeComment?>()
        var attempts = 0
        var successes = 0
        var failures = 0
        val coordinator = AnimeCommentSubmissionCoordinator(
            this, SerialStateOperationCoordinator(), { state.value }, { state.update(it) },
            send = { _, _, _ -> attempts++; if (attempts == 1) response.await() else comment(2) },
            onSent = { _, _ -> successes++ },
            onFailure = { _, _ -> failures++ },
        )
        coordinator.submit(10, 1, " Draft ")
        coordinator.submit(10, 1, " Draft ")
        yield()
        assertEquals(1, attempts)
        assertEquals(" Draft ", state.value.commentSubmission!!.confirmedDraft(" Draft "))
        response.completeExceptionally(IllegalStateException("network"))
        withTimeout(2_000) { state.first { it.commentSubmission?.status == CommentSubmissionStatus.Failed } }
        assertEquals(" Draft ", state.value.commentSubmission!!.confirmedDraft(" Draft "))
        assertEquals(1, failures)

        coordinator.submit(10, 1, " Draft ")
        withTimeout(2_000) { state.first { it.commentSubmission?.status == CommentSubmissionStatus.Sent } }
        assertEquals("", state.value.commentSubmission!!.confirmedDraft(" Draft "))
        assertEquals("New text", state.value.commentSubmission!!.confirmedDraft("New text"))
        assertEquals(2, attempts)
        assertEquals(1, successes)
    }

    @Test
    fun oldAccountCompletionCannotClearNewSubmissionAndStaleCaptchaCannotSendToAnotherAnime() = runBlocking {
        val state = MutableStateFlow(YummyDroidUiState(route = AppRoute.Details(10), auth = AuthUiState(profile = UserProfile(1, "First", ""))))
        val operations = SerialStateOperationCoordinator()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val successes = mutableListOf<Long>()
        var attempts = 0
        val coordinator = AnimeCommentSubmissionCoordinator(
            this, operations, { state.value }, { state.update(it) },
            send = { _, _, _ ->
                attempts++
                if (attempts == 1) {
                    firstStarted.complete(Unit)
                    withContext(NonCancellable) { releaseFirst.await() }
                }
                comment(attempts.toLong())
            },
            onSent = { _, sent -> successes += sent!!.id },
            onFailure = { _, failure -> throw AssertionError(failure) },
        )
        coordinator.submit(10, 1, "First")
        firstStarted.await()
        operations.cancel()
        state.update { it.withEndedProfileSession(it.settings).copy(auth = AuthUiState(profile = UserProfile(2, "Second", ""))) }
        coordinator.submit(10, 2, "Second")
        releaseFirst.complete(Unit)
        withTimeout(2_000) { state.first { it.commentSubmission?.status == CommentSubmissionStatus.Sent } }
        assertEquals(listOf(2L), successes)
        assertEquals("Second", state.value.commentSubmission!!.text)
        state.update { it.copy(route = AppRoute.Details(20)) }
        coordinator.submit(10, 2, "Stale captcha retry")
        coordinator.submit(20, 1, "Old account retry")
        yield()
        assertEquals(2, attempts)
        assertTrue(state.value.commentSubmission?.status != CommentSubmissionStatus.Sending)
    }

    @Test
    fun retryOnlyLoadsSimilarTitlesAndFiltersInvalidAndDuplicateRecords() = runBlocking {
        var requests = 0
        var ratings = 0
        val coordinator = coordinator(
            fetchRecommendations = { id ->
                if (++requests == 1) error("temporary")
                listOf(anime(id), anime(0), anime(21).copy(title = " "), anime(20), anime(20))
            },
            fetchRatingSummary = { ratings++; AnimeRatingSummary() },
        )
        val input = request()
        assertEquals(true, coordinator.load(input).similar?.failed)
        val retry = coordinator.similar(input.animeId)
        assertEquals(false, retry.failed)
        assertEquals(listOf(20L), retry.titles.map(Anime::id))
        assertEquals(2, requests)
        assertEquals(1, ratings)
    }

    @Test
    fun recommendationsAndRatingLoadIndependentlyOfComments() = runBlocking {
        val ratingStarted = CompletableDeferred<Unit>()
        val coordinator = coordinator(
            fetchRecommendations = { ratingStarted.await(); listOf(anime(20)) },
            fetchRatingSummary = { ratingStarted.complete(Unit); AnimeRatingSummary() },
        )
        val result = withTimeout(2_000) { coordinator.load(request()) }
        assertTrue(result.comments.isEmpty())
        assertEquals(20L, result.recommendations.single().id)
    }

    @Test
    fun loadPreservesOptionalSourceOrder() = runBlocking {
        val events = mutableListOf<String>()
        val coordinator = coordinator(
            fetchRecommendations = {
                events += "recommendations"
                listOf(anime(20))
            },
            resolveEffectiveRating = { animeId, remoteRating, trustRemote ->
                events += "effective:$animeId:$remoteRating:$trustRemote"
                8
            },
            fetchRatingSummary = {
                events += "rating"
                AnimeRatingSummary(buckets = listOf(AnimeRatingBucket(rating = 9, count = 3)))
            },
        )

        val result = coordinator.load(request(isAuthenticated = true))

        assertEquals(
            listOf(
                "recommendations",
                "rating",
                "effective:10:6:false",
            ),
            events,
        )
        assertEquals(listOf(20L), result.recommendations.map(Anime::id))
        assertEquals(8, result.rating.userRating)
    }

    @Test
    fun optionalSourceFailuresFallBackIndependently() = runBlocking {
        val coordinator = coordinator(
            fetchRecommendations = { error("recommendations") },
            fetchRatingSummary = { error("rating") },
        )

        val result = coordinator.load(request(isAuthenticated = true))

        assertEquals(emptyList(), result.comments)
        assertEquals(emptyList(), result.recommendations)
        assertEquals(true, result.similar?.failed)
        assertEquals(AnimeRatingSummary(userRating = 6), result.rating)
    }

    @Test
    fun cancellationIsNeverConvertedIntoEmptyExtras() = runBlocking {
        val coordinator = coordinator(
            fetchRecommendations = { throw CancellationException("cancelled") },
        )

        assertFailsWith<CancellationException> {
            coordinator.load(request())
        }
        Unit
    }

    @Test
    fun acknowledgedPostWithoutARowConfirmsOnlyTheSignedInViewersDraft() = runBlocking {
        val state = MutableStateFlow(YummyDroidUiState(route = AppRoute.Details(10)))
        val confirmed = mutableListOf<AnimeCommentSubmission>()
        val coordinator = AnimeCommentSubmissionCoordinator(
            this, SerialStateOperationCoordinator(), { state.value }, { state.update(it) },
            send = { profileId, animeId, text ->
                assertEquals(42L, profileId)
                assertEquals(10L, animeId)
                assertEquals("[spoiler]Draft[/spoiler]", text)
                null
            },
            onSent = { _, created -> assertNull(created) },
            onFailure = { _, failure -> throw AssertionError(failure) },
            onConfirmed = { confirmed += it },
        )
        coordinator.submit(10, 42, "Guest")
        assertNull(state.value.commentSubmission)
        state.update { it.copy(auth = AuthUiState(profile = UserProfile(42, "User", ""))) }
        coordinator.submit(10, 42, " [spoiler]Draft[/spoiler] ")
        val sent = withTimeout(2_000) {
            state.first { it.commentSubmission?.status == CommentSubmissionStatus.Sent }.commentSubmission!!
        }
        assertNull(sent.created)
        assertEquals("Draft", confirmed.single().draftText)
        assertEquals("", sent.confirmedDraft("Draft"))
        assertEquals("New draft", sent.confirmedDraft("New draft"))
    }

    @Test
    fun postedCommentUpdatesItsOwnCardOnceAndPreservesTheOtherSections() {
        val initial = YummyDroidUiState(
            route = AppRoute.Details(10),
            details = LoadState.Ready(animeDetails().copy(commentsCount = 8)),
            detailsExtras = LoadState.Ready(AnimeDetailsExtras(
                comments = listOf(comment(1)), similar = SimilarTitlesResult(listOf(anime(27))),
            )),
        )
        val updated = initial.withPostedComment(10, comment(2)).withPostedComment(10, comment(2, "edited"))
        assertEquals(9L, updated.details.readyDataOrNull()?.commentsCount)
        val extras = requireNotNull(updated.detailsExtras.readyDataOrNull())
        assertEquals(listOf(comment(2, "edited"), comment(1)), extras.comments)
        assertEquals(listOf(anime(27)), extras.recommendations)
        assertEquals(initial, initial.withPostedComment(11, comment(2)))
        val acknowledged = initial.withPostedComment(10, null)
        assertEquals(9L, acknowledged.details.readyDataOrNull()?.commentsCount)
        assertEquals(initial.detailsExtras, acknowledged.detailsExtras)
        assertEquals(initial, initial.withPostedComment(11, null))
    }

    @Test
    fun addedCommentReplacesSameIdAtTheFront() {
        val existing = comment(id = 1, text = "old")
        val updated = comment(id = 1, text = "new")

        val result = AnimeDetailsExtras(comments = listOf(existing, comment(2)))
            .withAddedAnimeComment(updated)

        assertEquals(listOf(1L, 2L), result.comments.map(AnimeComment::id))
        assertEquals("new", result.comments.first().text)
    }

    private fun coordinator(
        fetchRecommendations: suspend (Long) -> List<Anime> = { emptyList() },
        fetchRatingSummary: suspend (Long) -> AnimeRatingSummary = { AnimeRatingSummary() },
        resolveEffectiveRating: suspend (Long, Int?, Boolean) -> Int? = { _, remote, _ -> remote },
    ): AnimeDetailsExtrasCoordinator {
        return AnimeDetailsExtrasCoordinator(
            fetchRecommendations = fetchRecommendations,
            fetchRatingSummary = fetchRatingSummary,
            resolveEffectiveRating = resolveEffectiveRating,
        )
    }

    private fun request(
        isAuthenticated: Boolean = false,
    ): AnimeDetailsExtrasLoadRequest {
        return AnimeDetailsExtrasLoadRequest(
            animeId = 10,
            details = animeDetails(),
            isAuthenticated = isAuthenticated,
        )
    }

    private fun animeDetails(): AnimeDetails {
        return AnimeDetails(
            id = 10,
            title = "Anime 10",
            otherTitles = emptyList(),
            description = "",
            posterUrl = "poster-10",
            backdropUrl = null,
            year = 2026,
            rating = null,
            userRating = 6,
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

    private fun anime(id: Long): Anime {
        return Anime(
            id = id,
            title = "Anime $id",
            description = "",
            posterUrl = "",
            animeUrl = "",
            year = 2026,
            rating = null,
            views = 0,
            status = "",
            type = "",
            genres = emptyList(),
            blockedIn = emptyList(),
        )
    }

    private fun comment(id: Long, text: String = "Comment $id"): AnimeComment {
        return AnimeComment(
            id = id,
            userId = 1,
            userName = "User",
            avatarUrl = "",
            text = text,
            createdAtSeconds = 0,
            likes = 0,
            dislikes = 0,
            childrenCount = 0,
        )
    }

}
