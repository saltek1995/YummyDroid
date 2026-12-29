package me.yummydroid.app.ui

import me.yummydroid.app.data.deliverPendingVotes
import androidx.compose.runtime.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.R
import me.yummydroid.app.data.CommunityVoteState
import me.yummydroid.app.data.CommunityVotes
import me.yummydroid.app.data.ReadingVotes
import me.yummydroid.app.data.VoteTarget
import me.yummydroid.app.data.YummyAnimeApi

internal val LocalDesktopVotes = staticCompositionLocalOf<DesktopVoteSession?> { null }

/** One signed-in session. Only votes are saved to disk. The current credential is read at send time. */
internal class DesktopVoteSession(
    val owner: Long,
    api: YummyAnimeApi,
    directory: File,
    private val token: () -> String?,
    private val waitToRetry: suspend (Long) -> Unit = { delay(it) },
) {
    init { require(owner > 0) }

    private val queue = CommunityVotes(api, directory, token = { id ->
        if (id == owner) token()?.takeIf(String::isNotBlank) else null
    })
    private val restoreLock = Mutex()
    private val status = mutableStateOf(CommunityVoteState())
    val voteStatus = ClientVoteStatus(owner, status) { !token().isNullOrBlank() }

    fun selection(target: VoteTarget, serverValue: Int, revision: Long = 0L) = voteStatus.selection(target, serverValue, revision)
    fun totals(target: VoteTarget): ReadingVotes? = status.value.confirmation(target)?.result
    fun pending(target: VoteTarget) = target in status.value.pending
    fun rejected(target: VoteTarget) = target in status.value.rejected

    suspend fun awaitRestored() {
        restoreLock.withLock {
            if (queue.state.value.profileId != owner) queue.restore(owner)
            status.value = queue.state.value
        }
    }

    suspend fun submit(target: VoteTarget, value: Int): ReadingVotes? {
        awaitRestored()
        val result = queue.submit(owner, target, value)
        currentCoroutineContext().ensureActive()
        check(!token().isNullOrBlank())
        status.value = queue.state.value
        return result
    }

    suspend fun observe(): Unit = coroutineScope {
        awaitRestored()
        if (queue.state.value.profileId != owner) return@coroutineScope
        launch(start = CoroutineStart.UNDISPATCHED) {
            queue.state.collect { status.value = it }
        }
        queue.deliverPendingVotes(owner, waitToRetry)
    }
}

@Composable
internal fun DesktopCommunityProvider(state: DesktopState, content: @Composable () -> Unit) {
    val language = LocalUiLanguage.current
    val revision = state.sessionRevision
    val session = remember(state, revision) { state.voteSession() }
    LaunchedEffect(session) {
        try {
            session?.observe()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (state.sessionRevision == revision) state.message = desktopText(language, R.string.desktop_saved_votes_open_failed)
        }
    }
    val reviews = remember(state, revision) { state.reviewSession() }
    val posts = remember(state, revision) { state.postSession() }
    val copies = remember(state, revision) { state.socialCopies() }
    CompositionLocalProvider(
        LocalSocialCopies provides copies,
        LocalSocialDrafts provides state.socialDrafts,
        LocalDesktopVotes provides session, LocalReviewSession provides reviews, LocalPostSession provides posts,
        content = content,
    )
}
