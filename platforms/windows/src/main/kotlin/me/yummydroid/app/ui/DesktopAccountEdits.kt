package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import me.yummydroid.app.AccountEditSession
import me.yummydroid.app.AccountEditState
import me.yummydroid.app.ClientAccountEditRuntime
import me.yummydroid.app.ClientTitleMarkController
import me.yummydroid.app.ClientTitleMarkPhase
import me.yummydroid.app.ClientTitleMarkUpdate
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.ClientAuthSession
import me.yummydroid.app.data.ClientOfflineAccountActions
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.TitleMarkActions
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.offlineAction
import me.yummydroid.app.data.overlayMark
import me.yummydroid.app.readyDataOrNull

/** A login owns the controller even when the title UI is unmounted for playback. */
internal class DesktopAccountEdits(
    scope: CoroutineScope,
    directory: File,
    api: YummyAnimeApi,
    login: ClientAuthSession,
    private val revision: Long,
    val active: () -> Boolean,
    private val online: () -> Boolean,
    private val connected: () -> Boolean,
    val cached: (Long) -> UserAnimeMark?,
    private val markChanged: (Long, UserAnimeMark, UserAnimeMark) -> Unit,
    private val ratingChanged: (Long, Int?) -> Unit,
    private val invalidate: () -> Unit,
    saveFailed: () -> Unit,
) {
    private val owner = login.profile.id
    private fun currentSession() = if (active()) AccountEditSession(owner, revision, online()) else null
    private val sessions = MutableStateFlow(currentSession())
    fun canSend() = active() && online() && connected()

    var state by mutableStateOf(AccountEditState())
        private set
    val pending get() = state.pending
    var editor: DesktopTitleMarks? = null

    private val storage = ClientOfflineAccountActions(directory, { login.takeIf { active() } }, api, connected = ::canSend)
    private val runtime: ClientAccountEditRuntime = ClientAccountEditRuntime(
        scope = scope,
        sessions = sessions,
        currentSession = ::currentSession,
        edits = { state },
        update = { if (active()) state = it(state) },
        storage = storage,
        connected = connected,
        applied = { _, action, confirmed -> applied(action, confirmed) },
        awaitDirectEdits = { awaitDirectEdits() },
        uiDispatcher = scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher ?: Dispatchers.Main,
        saveFailed = saveFailed,
    )
    val marks: ClientTitleMarkController<Unit> = ClientTitleMarkController(
        actions = TitleMarkActions(api, login.token),
        currentOwner = { Unit.takeIf { active() } },
        online = ::canSend,
        initial = { id -> cached(id)?.let { LoadState.Ready(it) } ?: LoadState.Loading },
        errorMessage = { it.message.orEmpty() },
        defer = { _, id, intent, error -> deferFailure(intent.offlineAction(id), error) },
        publish = ::publish,
    )

    suspend fun observe() = runtime.observe()
    fun onNetworkChanged() {
        sessions.value = currentSession()
        runtime.onNetworkChanged()
    }

    fun retry() { if (state.canRetry && canSend()) runtime.retry() }
    fun close() {
        sessions.value = null
        editor = null
        marks.clear()
    }

    private suspend fun awaitDirectEdits() {
        marks.awaitPendingMutations()
        editor?.awaitRating()
    }

    fun defer(
        id: Long, baseline: UserAnimeMark, offline: Boolean,
        action: (Long, UserAnimeMark) -> OfflineAccountAction,
    ) = runtime.deferIfNeeded(id, baseline, force = offline, create = action)

    fun deferFailure(action: OfflineAccountAction, error: Throwable?) =
        runtime.deferFailure(owner, action, error)

    suspend fun awaitWrites() = runtime.awaitWrites()

    suspend fun hasPendingEdits(profileId: Long): Boolean {
        awaitWrites()
        return profileId != owner || !active() || storage.pending(owner).isNotEmpty()
    }

    private fun publish(update: ClientTitleMarkUpdate<Unit>) {
        editor?.takeIf { it.animeId == update.animeId }?.applyMark(update)
        if (!update.updatesCards || (update.phase == ClientTitleMarkPhase.Loaded && update.failure != null)) return
        val confirmed = update.confirmed.readyDataOrNull() ?: return
        if (update.phase == ClientTitleMarkPhase.Committed) invalidate()
        markChanged(update.animeId, update.projected.readyDataOrNull() ?: confirmed, confirmed)
    }

    private suspend fun applied(action: OfflineAccountAction, confirmed: UserAnimeMark?) {
        val id = action.animeId
        if (action is OfflineAccountAction.Rating) {
            editor?.takeIf { it.animeId == id }?.applyRating(action.rating)
            ratingChanged(id, action.rating)
        } else {
            // A successful write can be followed by a failed refresh.
            val value = confirmed ?: listOf(action).overlayMark(id, cached(id)) ?: return
            marks.acceptExternalMark(Unit, id, value)
        }
        invalidate()
    }
}
