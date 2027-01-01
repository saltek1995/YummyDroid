package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.AnimeRatingSummary
import me.yummydroid.app.data.TitleRatingActions
import me.yummydroid.app.data.normalizedRating

data class AnimeCardRatingsSnapshot(
    val userId: Long? = null,
    val ratings: Map<Long, Int?> = emptyMap(),
)

data class StagedAnimeRating(
    val animeId: Long,
    val requestedRating: Int?,
    val optimisticRating: Int?,
    internal val accountGeneration: Long,
    internal val userId: Long?,
    internal val mutationId: Long,
)

data class AnimeRatingUpdate(
    val summary: AnimeRatingSummary,
    val userRating: Int?,
    val accepted: Boolean = true,
)

class AnimeRatingCoordinator(
    private val readRatings: (Long) -> Map<Long, Int?> = { emptyMap() },
    private val saveRatings: (Long, Map<Long, Int?>) -> Unit = { _, _ -> },
    private val ratings: TitleRatingActions,
    private val fetchUserRating: suspend (Long) -> Int?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    initialRatings: Map<Long, Int?> = emptyMap(),
) {
    private val knownRatings = initialRatings.toMutableMap()
    private val confirmedRatings = initialRatings.toMutableMap()
    private val confirmedRatingMutationIds = mutableMapOf<Long, Long>()
    private val pendingRatings = mutableMapOf<Long, StagedAnimeRating>()
    private val latestMutationIds = mutableMapOf<Long, Long>()
    private var activeUserId: Long? = null
    private var accountGeneration = 0L
    private var mutationSequence = 0L
    private val mutableCardRatings = MutableStateFlow(AnimeCardRatingsSnapshot(ratings = initialRatings.toMap()))
    val cardRatings = mutableCardRatings.asStateFlow()

    fun hasPendingMutation(animeId: Long): Boolean = pendingRatings.values.any { it.animeId == animeId }

    suspend fun restore(userId: Long?) {
        val generation = ++accountGeneration
        knownRatings.clear()
        confirmedRatings.clear()
        confirmedRatingMutationIds.clear()
        pendingRatings.clear()
        latestMutationIds.clear()
        val validUserId = userId?.takeIf { it > 0L }
        activeUserId = validUserId
        publishCardRatings()
        if (validUserId == null) return

        val restored = try {
            withContext(ioDispatcher) { readRatings(validUserId) }
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
            emptyMap()
        }
        if (generation != accountGeneration || activeUserId != validUserId) return
        // An edit or a trusted detail response can overtake a slow disk read.
        val untouched = restored.filterKeys { it !in confirmedRatings }
        confirmedRatings.putAll(untouched)
        knownRatings.putAll(untouched.filterKeys { !hasPendingMutation(it) })
        publishCardRatings()
    }

    fun clear() {
        accountGeneration += 1L
        activeUserId = null
        knownRatings.clear()
        confirmedRatings.clear()
        confirmedRatingMutationIds.clear()
        pendingRatings.clear()
        latestMutationIds.clear()
        publishCardRatings()
    }

    suspend fun effectiveRating(
        animeId: Long,
        remoteRating: Int?,
        trustRemote: Boolean,
    ): Int? {
        val normalized = remoteRating.normalizedRating()
        if (!trustRemote) return if (activeUserId != null) knownRatings[animeId] else null

        if (pendingRatings.values.any { it.animeId == animeId }) return knownRatings[animeId]
        val confirmedChanged = !confirmedRatings.containsKey(animeId) || confirmedRatings[animeId] != normalized
        confirmedRatings[animeId] = normalized
        val changed = if (normalized != null) {
            knownRatings.put(animeId, normalized) != normalized
        } else {
            knownRatings.remove(animeId) != null
        }
        publishCardRatings()
        if (changed || confirmedChanged) persistBestEffort()
        return normalized
    }

    fun stage(animeId: Long, rating: Int?): StagedAnimeRating {
        val mutationId = ++mutationSequence
        val staged = StagedAnimeRating(
            animeId = animeId,
            requestedRating = rating,
            optimisticRating = rating.normalizedRating(),
            accountGeneration = accountGeneration,
            userId = activeUserId,
            mutationId = mutationId,
        )
        latestMutationIds[animeId] = mutationId
        if (pendingRatings.values.none { it.animeId == animeId } && knownRatings.containsKey(animeId)) {
            confirmedRatings[animeId] = knownRatings[animeId]
        }
        pendingRatings[mutationId] = staged
        knownRatings[animeId] = staged.optimisticRating
        publishCardRatings()
        return staged
    }

    /** Only the latest intent in this session may update a visible route. */
    suspend fun deliver(
        staged: StagedAnimeRating,
        active: () -> Boolean,
        onSuccess: (AnimeRatingUpdate) -> Unit,
        onFailure: (Throwable, Int?) -> Unit,
    ) {
        if (!sameAccount(staged)) return
        val result = try {
            submit(staged)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (canPublish(staged, active)) onFailure(failure, knownRatings[staged.animeId])
            return
        }
        currentCoroutineContext().ensureActive()
        if (result.accepted && canPublish(staged, active)) onSuccess(result)
    }

    private fun canPublish(staged: StagedAnimeRating, active: () -> Boolean): Boolean =
        isCurrent(staged) && active()

    suspend fun submit(staged: StagedAnimeRating): AnimeRatingUpdate {
        val result = try {
            ratings.commit(staged.animeId, staged.requestedRating, fetchUserRating)
        } catch (failure: Throwable) {
            if (sameAccount(staged)) settleRating(staged)
            throw failure
        }
        val accepted = isCurrent(staged)
        if (sameAccount(staged)) {
            confirmRating(staged, result.value.userRating)
            settleRating(staged)
        }
        result.refreshFailure?.let { throw it }
        return AnimeRatingUpdate(result.value, result.value.userRating, accepted)
    }

    private suspend fun settleRating(staged: StagedAnimeRating) {
        pendingRatings.remove(staged.mutationId)
        projectRating(staged.animeId)
        persistBestEffort()
    }

    fun isCurrent(staged: StagedAnimeRating): Boolean {
        return sameAccount(staged) &&
            latestMutationIds[staged.animeId] == staged.mutationId
    }

    private fun sameAccount(staged: StagedAnimeRating): Boolean =
        staged.accountGeneration == accountGeneration && staged.userId == activeUserId

    private fun confirmRating(staged: StagedAnimeRating, value: Int?) {
        if (staged.mutationId < (confirmedRatingMutationIds[staged.animeId] ?: 0L)) return
        confirmedRatingMutationIds[staged.animeId] = staged.mutationId
        confirmedRatings[staged.animeId] = value
    }

    private fun projectRating(animeId: Long) {
        val pending = pendingRatings.values.lastOrNull {
            it.animeId == animeId && it.mutationId > (confirmedRatingMutationIds[animeId] ?: 0L)
        }
        if (pending != null) knownRatings[animeId] = pending.optimisticRating
        else if (confirmedRatings.containsKey(animeId)) knownRatings[animeId] = confirmedRatings[animeId]
        else knownRatings.remove(animeId)
        publishCardRatings()
    }

    private fun publishCardRatings() {
        mutableCardRatings.value = AnimeCardRatingsSnapshot(activeUserId, confirmedRatings + knownRatings)
    }

    fun snapshot(): Map<Long, Int?> = knownRatings.toMap()

    suspend fun acceptQueuedRating(profileId: Long, animeId: Long, rating: Int?) {
        if (activeUserId != profileId || hasPendingMutation(animeId)) return
        confirmedRatings[animeId] = rating
        projectRating(animeId)
        persistBestEffort()
    }

    private suspend fun persistBestEffort() {
        val userId = activeUserId ?: return
        val snapshot = confirmedRatings.toMap()
        try {
            withContext(ioDispatcher) { saveRatings(userId, snapshot) }
        } catch (throwable: Throwable) {
            if (throwable is CancellationException) throw throwable
        }
    }
}
