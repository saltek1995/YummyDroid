package me.yummydroid.app.data

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.net.ProtocolException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class VoteKind(internal val path: String) {
    Comment("comments"), Post("posts"), Review("reviews"), Collection("collection"), BloggerVideo("bloggers/videos"),
}

@Serializable
data class VoteTarget(val kind: VoteKind, val id: Long)

@Serializable
private data class PendingVote(val target: VoteTarget, val value: Int)

// Only in-process snapshots can outlive a hidden row. Keep their order separate from
// wall time, JSON and structural equality of the server models.
private val voteRevision = AtomicLong()
internal fun nextVoteRevision(): Long = voteRevision.incrementAndGet()

class VoteConfirmation internal constructor(val result: ReadingVotes, val replayed: Boolean)

data class CommunityVoteState(
    val profileId: Long? = null,
    val pending: Map<VoteTarget, Int> = emptyMap(),
    val rejected: Set<VoteTarget> = emptySet(),
    private val confirmations: Map<VoteTarget, VoteConfirmation> = emptyMap(),
) {
    fun confirmation(target: VoteTarget, serverRevision: Long = 0L): VoteConfirmation? =
        confirmations[target]?.takeIf { it.result.voteRevision > serverRevision }

    fun selection(target: VoteTarget, server: Int, serverRevision: Long = 0L): Int =
        pending[target] ?: confirmation(target, serverRevision)?.result?.vote ?: server

    internal fun confirmed(target: VoteTarget, result: ReadingVotes, replayed: Boolean): CommunityVoteState {
        val latest = LinkedHashMap(confirmations)
        latest.remove(target)
        latest[target] = VoteConfirmation(result, replayed)
        if (latest.size > 256) latest.remove(latest.keys.first())
        return copy(rejected = rejected - target, confirmations = latest)
    }
}

interface CommunityVoteSync {
    val state: StateFlow<CommunityVoteState>
    suspend fun restore(profileId: Long?)
    suspend fun flush(profileId: Long)
}

/** The host cancels this job when the viewer changes or delivery is suspended. */
suspend fun CommunityVoteSync.deliverPendingVotes(owner: Long, waitToRetry: suspend (Long) -> Unit) {
    var interval = 15_000L
    while (state.value.profileId == owner) {
        if (state.value.pending.isNotEmpty()) flush(owner)
        if (state.value.pending.isEmpty()) interval = 15_000L
        // New submissions try the network first. Sleep only while unconfirmed votes remain.
        val current = state.first { it.profileId != owner || it.pending.isNotEmpty() }
        if (current.profileId != owner) return
        waitToRetry(interval)
        interval = (interval * 2).coerceAtMost(300_000L)
    }
}

class CommunityVotes(
    private val api: YummyAnimeApi,
    private val directory: File?,
    private val token: (Long) -> String?,
    private val isNetworkAvailable: () -> Boolean = { true },
) : CommunityVoteSync {
    private val current = MutableStateFlow(CommunityVoteState())
    override val state = current.asStateFlow()

    override suspend fun restore(profileId: Long?) = withContext(Dispatchers.IO) {
        synchronized(fileLock) {
            if (profileId == null || token(profileId) == null) current.value = CommunityVoteState()
            else publish(profileId, read(profileId))
        }
    }

    /** A null result means the choice was saved locally. Only a response supplies new totals. */
    suspend fun submit(profileId: Long, target: VoteTarget, value: Int): ReadingVotes? =
        withContext(Dispatchers.IO) {
            require(profileId > 0 && target.id > 0 && value in -1..1)
            val session = checkNotNull(token(profileId))
            val edit = PendingVote(target, value)
            synchronized(fileLock) {
                val pending = read(profileId)
                check(token(profileId) == session)
                val queued = pending.firstOrNull { it.target == target }
                if (queued != null || !isNetworkAvailable() || !sender.tryLock()) {
                    // Another handle may already have stored this choice. Preserve its order and refresh ours.
                    if (queued == edit) publish(profileId, pending, target)
                    else save(profileId, pending.filterNot { it.target == target } + edit, target)
                    return@withContext null
                }
            }
            try {
                val result = sendOrDefer(profileId, session, edit) ?: return@withContext null
                confirmDirectVote(profileId, session, edit, result)
                result
            } finally {
                sender.unlock()
            }
        }

    private fun confirmDirectVote(owner: Long, session: String, edit: PendingVote, result: ReadingVotes) {
        synchronized(fileLock) {
            // Any handle can queue a duplicate or a replacement while the request is in flight.
            val latest = read(owner)
            check(token(owner) == session)
            val remaining = if (edit in latest) {
                val updated = latest - edit
                write(owner, updated)
                check(token(owner) == session)
                updated
            } else latest
            publish(owner, remaining, edit.target, result = result)
        }
    }

    private suspend fun sendOrDefer(profileId: Long, session: String, edit: PendingVote): ReadingVotes? = try {
        send(session, edit)
    } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        if (!error.isConnectionFailure()) throw error
        synchronized(fileLock) {
            check(token(profileId) == session)
            val latest = read(profileId)
            // A newer choice can arrive while this request is waiting for its response.
            if (latest.none { it.target == edit.target }) save(profileId, latest + edit, edit.target)
        }
        null
    }

    override suspend fun flush(profileId: Long) = withContext(Dispatchers.IO) {
        val session = token(profileId) ?: return@withContext
        val file = directory?.resolve("$profileId.json") ?: return@withContext
        val queue = ReplayQueue(file, fileLock, ::decodeVotes) { it.encodeAppJson() }
        for (edit in queue.snapshot()) {
            sender.withLock {
                currentCoroutineContext().ensureActive()
                if (!isNetworkAvailable() || token(profileId) != session) return@withContext
                if (edit !in queue.snapshot()) return@withLock
                if (!replayVote(profileId, session, edit, queue)) return@withContext
            }
        }
    }

    /** Stop replay on a connection or session change. Terminal rejections consume only this edit. */
    private suspend fun replayVote(
        profileId: Long,
        session: String,
        edit: PendingVote,
        queue: ReplayQueue<PendingVote>,
    ): Boolean {
        val result = try {
            send(session, edit)
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (error.isConnectionFailure() || token(profileId) != session) return false
            null
        }
        queue.acknowledge(edit, requireHead = false) { remaining ->
            // A replacement session may own the same profile. Never publish to it.
            if (token(profileId) == session) {
                publish(profileId, remaining, edit.target, replayed = true, result = result)
            }
        }
        return true
    }

    private fun read(owner: Long): List<PendingVote> {
        val file = directory?.resolve("$owner.json") ?: return emptyList()
        return if (file.exists()) decodeVotes(file.readText()) else emptyList()
    }

    private fun decodeVotes(text: String): List<PendingVote> {
        val entries = AppJson.decodeFromString<List<PendingVote>>(text)
        check(entries.all { it.target.id > 0 && it.value in -1..1 } && entries.distinctBy { it.target }.size == entries.size)
        return entries
    }

    private fun write(owner: Long, entries: List<PendingVote>) {
        checkNotNull(directory).resolve("$owner.json").writeJson(entries)
    }

    private fun save(owner: Long, entries: List<PendingVote>, target: VoteTarget) {
        write(owner, entries)
        if (token(owner) == null) return
        publish(owner, entries, target)
    }

    private fun publish(
        owner: Long, entries: List<PendingVote>, target: VoteTarget? = null,
        replayed: Boolean = false, result: ReadingVotes? = null,
    ) {
        val previous = current.value.takeIf { it.profileId == owner } ?: CommunityVoteState(owner)
        val state = previous.copy(
            pending = entries.associate { it.target to it.value },
            rejected = when {
                target == null -> previous.rejected
                replayed && result == null -> previous.rejected + target
                else -> previous.rejected - target
            },
        )
        // Removal from pending and the response become visible together.
        current.value = if (result != null && target != null) state.confirmed(target, result, replayed) else state
    }

    // Neither a foreground request nor a reconnect may overtake another write. New taps can
    // still replace queued choices while a previous request is in flight.
    private companion object {
        val sender = Mutex()
        val fileLock = Any()
    }

    private suspend fun send(session: String, edit: PendingVote): ReadingVotes =
        api.sendCommunityVote(session, edit.target, edit.value)
}

internal suspend fun YummyAnimeApi.sendCommunityVote(session: String, target: VoteTarget, value: Int): ReadingVotes {
    val kind = target.kind
    val path = "/${kind.path}/${target.id}/vote"
    // All five APIs expose an absolute PUT and a separate DELETE. Never replay a UI toggle.
    val result = if (value == 0) {
        transport.delete<VoteResponse>(path, session)
    } else {
        val body = buildJsonObject {
            if (kind == VoteKind.BloggerVideo) put("action", value.toString()) else put("action", value)
        }
        transport.put<VoteResponse, JsonObject>(path, body, session)
    }
    return result.confirmedVotes(kind, value)
}

@Serializable
private data class VoteResponse(
    val likes: Long,
    val dislikes: Long,
    val success: Boolean? = null,
    val vote: Int? = null,
) {
    fun confirmedVotes(kind: VoteKind, value: Int): ReadingVotes {
        check(likes >= 0 && dislikes >= 0 && success != false)
        if (kind == VoteKind.Comment || kind == VoteKind.Review) check(success == true)
        if (kind == VoteKind.BloggerVideo && value != 0) check(vote == value)
        return ReadingVotes(likes, dislikes, value)
    }
}

private fun Exception.isConnectionFailure(): Boolean {
    val causes = generateSequence<Throwable>(this) { it.cause }.take(8)
    for (error in causes) {
        if (error is CancellationException) throw error
        if (error is ApiHttpException || error is CaptchaRequiredException || error is ProtocolException ||
            error is SSLException) return false
    }
    return this is IOException
}
