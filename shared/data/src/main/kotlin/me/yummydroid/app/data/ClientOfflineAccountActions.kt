package me.yummydroid.app.data

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Absolute target values make a retry safe even when the previous response was lost. */
@Serializable
sealed interface OfflineAccountAction {
    val animeId: Long

    @Serializable
    @SerialName("list")
    data class ListMark(override val animeId: Long, val mark: UserAnimeListMark?) : OfflineAccountAction

    @Serializable
    @SerialName("favorite")
    data class Favorite(override val animeId: Long, val isFavorite: Boolean) : OfflineAccountAction

    @Serializable
    @SerialName("rating")
    data class Rating(override val animeId: Long, val rating: Int?) : OfflineAccountAction
}

fun MarkIntent.offlineAction(animeId: Long): OfflineAccountAction = when (this) {
    is MarkIntent.Favorite -> OfflineAccountAction.Favorite(animeId, value)
    is MarkIntent.ListMark -> OfflineAccountAction.ListMark(animeId, value)
}

fun OfflineAccountAction.sameFieldAs(other: OfflineAccountAction): Boolean =
    animeId == other.animeId && this::class == other::class

private fun OfflineAccountAction.markIntent(): MarkIntent? = when (this) {
    is OfflineAccountAction.ListMark -> MarkIntent.ListMark(mark)
    is OfflineAccountAction.Favorite -> MarkIntent.Favorite(isFavorite)
    is OfflineAccountAction.Rating -> null
}

private fun OfflineAccountAction.applyTo(mark: UserAnimeMark?): UserAnimeMark? =
    markIntent()?.applyTo(mark ?: UserAnimeMark()) ?: mark

fun List<OfflineAccountAction>.overlayMark(animeId: Long, mark: UserAnimeMark?): UserAnimeMark? =
    fold(mark) { value, action -> if (action.animeId == animeId) action.applyTo(value) else value }

fun List<OfflineAccountAction>.overlayMarks(marks: Map<Long, UserAnimeMark>): Map<Long, UserAnimeMark> {
    if (isEmpty()) return marks
    val result = marks.toMutableMap()
    for (action in this) {
        if (action is OfflineAccountAction.Rating) continue
        val mark = action.applyTo(result[action.animeId]) ?: continue
        if (mark.list == null && !mark.isFavorite) result.remove(action.animeId)
        else result[action.animeId] = mark
    }
    return result
}

fun List<OfflineAccountAction>.overlayRating(animeId: Long, rating: Int?): Int? {
    for (action in asReversed()) {
        if (action is OfflineAccountAction.Rating && action.animeId == animeId) return action.rating
    }
    return rating
}

interface OfflineAccountActionQueue {
    /** True only when the most recent replay stopped at an unconfirmed transport failure. */
    val waitingForNetwork: Boolean get() = false

    suspend fun pending(profileId: Long): List<OfflineAccountAction>
    suspend fun enqueue(profileId: Long, action: OfflineAccountAction): Int

    suspend fun enqueueList(profileId: Long, animeId: Long, mark: UserAnimeListMark?): Int =
        enqueue(profileId, OfflineAccountAction.ListMark(animeId, mark))

    suspend fun enqueueFavorite(profileId: Long, animeId: Long, isFavorite: Boolean): Int =
        enqueue(profileId, OfflineAccountAction.Favorite(animeId, isFavorite))

    suspend fun enqueueRating(profileId: Long, animeId: Long, rating: Int?): Int =
        enqueue(profileId, OfflineAccountAction.Rating(animeId, rating))

    suspend fun flush(
        profileId: Long,
        onApplied: suspend (OfflineAccountAction, UserAnimeMark?) -> Unit = { _, _ -> },
    ): Int
}

/** An offline host can also defer a failed attempt before the transport reports a specific network error. */
fun Throwable.canDeferAccountEdit(connected: Boolean = true): Boolean = isOfflineTransportFailure(connected)

fun Throwable.isOfflineTransportFailure(connected: Boolean = true): Boolean {
    val causes = generateSequence(this) { it.cause }.take(8)
    if (causes.any {
        it is CommittedMutationRefreshException || it is CaptchaRequiredException ||
            it is ApiHttpException || it is CancellationException
    }) return false
    return !connected || causes.any {
        it is UnknownHostException || it is SocketException || it is SocketTimeoutException || it is EOFException
    }
}

/** Hosts can bracket writes with cache invalidation and recheck the session before supplying a token. */
class ClientOfflineAccountActions(
    private val directory: File,
    private val activeSession: () -> ClientAuthSession?,
    private val api: YummyAnimeApi,
    private val connected: () -> Boolean = { true },
    private val mutate: suspend (
        session: ClientAuthSession,
        action: OfflineAccountAction,
        write: suspend (String) -> UserAnimeMark?,
    ) -> UserAnimeMark? = { session, _, write -> write(session.token) },
) : OfflineAccountActionQueue {
    @Volatile
    override var waitingForNetwork = false
        private set

    override suspend fun pending(profileId: Long): List<OfflineAccountAction> = withContext(Dispatchers.IO) {
        synchronized(fileLock) {
            if (sessionFor(profileId) == null) emptyList() else file(profileId).readActions()
        }
    }

    override suspend fun enqueue(profileId: Long, action: OfflineAccountAction): Int = withContext(Dispatchers.IO) {
        require(action.isValid())
        synchronized(fileLock) {
            if (sessionFor(profileId) == null) throw IOException("Account session changed. Please retry.")
            val file = file(profileId)
            val current = file.readActions()
            // Moving an identical in-flight edit behind its tail would cause a second write.
            if (action in current) return@synchronized current.size
            val updated = current.filterNot(action::sameFieldAs) + action
            file.writeJson(updated)
            updated.size
        }
    }

    /** Return the number still pending. Stop at the first unconfirmed write and keep the remaining order. */
    override suspend fun flush(
        profileId: Long,
        onApplied: suspend (OfflineAccountAction, UserAnimeMark?) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        replayLock.withLock {
            waitingForNetwork = false
            val session = sessionFor(profileId) ?: return@withLock 0
            val file = file(profileId)
            while (true) {
                currentCoroutineContext().ensureActive()
                // A callback can suspend while another screen replaces the next edit.
                val action = synchronized(fileLock) { file.readActions().firstOrNull() } ?: break
                if (!connected() || sessionFor(profileId)?.token != session.token) break
                var refreshFailure: Throwable? = null
                val confirmedMark = try {
                    send(session, action)
                } catch (committed: CommittedMutationRefreshException) {
                    // The PUT/DELETE succeeded. Only the subsequent GET failed.
                    refreshFailure = committed.cause
                    null
                } catch (failure: Exception) {
                    failure.propagateCancellation()
                    currentCoroutineContext().ensureActive()
                    waitingForNetwork = failure.isOfflineTransportFailure()
                    return@withLock synchronized(fileLock) { file.readActions().size }
                }
                val acknowledged = synchronized(fileLock) {
                    // An edit can supersede an in-flight write. Only acknowledge the exact head we sent.
                    val latest = file.readActions()
                    if (latest.firstOrNull() != action) return@synchronized false
                    file.writeJson(latest.drop(1))
                    true
                }
                currentCoroutineContext().ensureActive()
                if (acknowledged && sessionFor(profileId)?.token == session.token) onApplied(action, confirmedMark)
                refreshFailure?.propagateCancellation()
            }
            synchronized(fileLock) { file.readActions().size }
        }
    }

    // Coroutine stack-trace recovery can wrap the original refresh exception at a dispatcher boundary.
    private fun Throwable.propagateCancellation() {
        generateSequence(this) { it.cause }.take(12).forEach { it.throwIfCancellation() }
    }

    private suspend fun send(session: ClientAuthSession, action: OfflineAccountAction): UserAnimeMark? =
        mutate(session, action) { token ->
            if (token != session.token || sessionFor(session.profile.id)?.token != token) {
                throw IOException("Account session changed. Please retry.")
            }
            if (action is OfflineAccountAction.Rating) {
                api.writeTitleRating(action.animeId, action.rating, token)
                null
            } else {
                api.writeTitleMark(action.animeId, requireNotNull(action.markIntent()), token)
            }
        }

    private fun sessionFor(profileId: Long) = activeSession()?.takeIf { it.profile.id == profileId }

    private fun file(profileId: Long) = File(directory, "$profileId.json")

    private fun OfflineAccountAction.isValid() =
        animeId > 0 && (this !is OfflineAccountAction.Rating || rating == rating.normalizedRating())

    // Fail closed on damaged or newer data. Treating an unreadable queue as empty would erase pending edits.
    private fun File.readActions(): List<OfflineAccountAction> {
        if (!exists()) return emptyList()
        val actions = try {
            AppJson.decodeFromString<List<OfflineAccountAction>>(readText())
        } catch (error: IllegalArgumentException) {
            throw IOException("Cannot read pending account changes.", error)
        }
        if (actions.any { !it.isValid() }) throw IOException("Invalid pending account changes.")
        return actions
    }

    private companion object {
        // Different screens can create separate handles to the same files. No file lock is held over a request.
        val fileLock = Any()
        val replayLock = Mutex()
    }
}
