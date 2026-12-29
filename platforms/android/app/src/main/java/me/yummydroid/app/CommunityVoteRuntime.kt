package me.yummydroid.app

import me.yummydroid.app.data.deliverPendingVotes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import me.yummydroid.app.data.CommunityVoteSync

internal class CommunityVoteRuntime(
    private val state: StateFlow<YummyDroidUiState>,
    private val foreground: StateFlow<Boolean>,
    private val votes: CommunityVoteSync,
    private val connected: () -> Boolean,
    private val storageError: () -> Unit,
    private val waitToRetry: suspend (Long) -> Unit = { delay(it) },
) {
    private val network = MutableStateFlow(connected())

    fun onNetworkChanged() { network.value = connected() }

    private data class Session(val owner: Long?, val revision: Long, val canSend: Boolean)

    suspend fun observe() {
        combine(state, foreground, network) { ui, visible, online ->
            Session(
                ui.auth.profile?.id, ui.contentSessionRevision,
                visible && online && !ui.auth.loading && !ui.forcedOfflineMode && !ui.networkUnavailable,
            )
        }.distinctUntilChanged().collectLatest { session ->
            try {
                votes.restore(session.owner)
                val owner = session.owner ?: return@collectLatest
                if (!session.canSend) return@collectLatest
                votes.deliverPendingVotes(owner, waitToRetry)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                storageError()
            }
        }
    }
}
