package me.yummydroid.app

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineAccountActionQueue
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.overlayMark
import me.yummydroid.app.data.overlayMarks

internal fun YummyDroidUiState.accountMark(animeId: Long): UserAnimeMark {
    val live = if (!forcedOfflineMode && details.readyDataOrNull()?.id == animeId) animeMark.readyDataOrNull() else null
    return accountEdits.pending.overlayMark(animeId, live ?: cardAnimeMarks[animeId]) ?: UserAnimeMark()
}

internal class EditedCards(
    edits: List<OfflineAccountAction>,
    baseMarks: Map<Long, UserAnimeMark>,
    baseRatings: Map<Long, Int?>,
) {
    val marks = if (edits.any { it !is OfflineAccountAction.Rating }) edits.overlayMarks(baseMarks) else baseMarks
    val ratings = if (edits.none { it is OfflineAccountAction.Rating }) baseRatings else
        baseRatings + edits.filterIsInstance<OfflineAccountAction.Rating>().associate { it.animeId to it.rating }
}

internal fun YummyDroidUiState.withAccountEdits(
    cards: EditedCards = EditedCards(accountEdits.pending, cardAnimeMarks, cardAnimeRatings),
): YummyDroidUiState {
    if (auth.profile == null) return this
    val edits = accountEdits.pending
    if (edits.isEmpty() && !forcedOfflineMode) return this
    val id = details.readyDataOrNull()?.id
    val showMark = id != null && (forcedOfflineMode || edits.any { it.animeId == id && it !is OfflineAccountAction.Rating })
    if (!showMark && edits.isEmpty()) return this
    return copy(
        animeMark = if (id != null && showMark) LoadState.Ready(accountMark(id)) else animeMark,
        cardAnimeMarks = cards.marks,
        cardAnimeRatings = cards.ratings,
    )
}

private fun YummyDroidUiState.editSession() = auth.profile?.let {
    AccountEditSession(it.id, contentSessionRevision, !auth.loading && !forcedOfflineMode && !networkUnavailable)
}

internal class AccountEditRuntime(
    scope: CoroutineScope,
    private val state: StateFlow<YummyDroidUiState>,
    update: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    storage: OfflineAccountActionQueue,
    connected: () -> Boolean,
    applied: suspend (Long, OfflineAccountAction, UserAnimeMark?) -> Unit,
    saveFailed: () -> Unit,
    awaitDirectEdits: suspend () -> Unit = {},
    uiDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    onReplayFinished: () -> Unit = {},
) {
    private val runtime = ClientAccountEditRuntime(
        scope = scope,
        sessions = state.map { it.editSession() },
        currentSession = { state.value.editSession() },
        edits = { state.value.accountEdits },
        update = { transform -> update { it.copy(accountEdits = transform(it.accountEdits)) } },
        storage = storage,
        connected = connected,
        applied = applied,
        saveFailed = saveFailed,
        awaitDirectEdits = awaitDirectEdits,
        uiDispatcher = uiDispatcher,
        onReplayFinished = onReplayFinished,
    )

    suspend fun observe() = runtime.observe()

    fun retry() = runtime.retry()

    fun onNetworkChanged() = runtime.onNetworkChanged()

    fun deferIfNeeded(create: (Long, UserAnimeMark) -> OfflineAccountAction): Boolean {
        val current = state.value
        val id = (current.route as? AppRoute.Details)?.animeId ?: return false
        return runtime.deferIfNeeded(id, current.accountMark(id), create = create)
    }

    fun deferFailure(owner: Long, action: OfflineAccountAction, error: Throwable?): Boolean =
        runtime.deferFailure(owner, action, error)
}
