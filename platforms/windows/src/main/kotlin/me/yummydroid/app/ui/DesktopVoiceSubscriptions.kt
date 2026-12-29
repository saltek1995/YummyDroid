package me.yummydroid.app.ui

import me.yummydroid.app.LoadedAnimeDetails
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.yummydroid.app.VideoSubscriptionCoordinator
import me.yummydroid.app.VoiceSubscriptionEdit
import me.yummydroid.app.VoiceSubscriptionEdits
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.resolvedVideoSubscriptions

internal fun YummyAnimeApi.voiceSubscriptions(token: String) = VideoSubscriptionCoordinator(
    fetchSubscriptions = { owner -> withContext(Dispatchers.IO) { resolvedVideoSubscriptions(owner, token) } },
    fetchVideos = { getVideos(it, token) },
    subscribeVideo = { subscribeVideo(it, token) },
    unsubscribeVideo = { unsubscribeVideo(it, token) },
    deleteSubscription = { deleteVideoSubscription(it.animeId, it.subscriptionId, token) },
)

internal fun LoadedAnimeDetails.canManageVoiceSubscriptions(token: String?): Boolean =
    info.canManageVoiceSubscriptions(videos, !token.isNullOrBlank())

internal class DesktopVoiceSubscriptions(
    private val api: YummyAnimeApi,
    private val token: String,
    private val animeId: Long,
) {
    private val subscriptions = api.voiceSubscriptions(token)
    private var loading = false
    var rows by mutableStateOf<List<VideoVariant>?>(null)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    private var edit by mutableStateOf(VoiceSubscriptionEdit())
    private val edits = VoiceSubscriptionEdits { edit = it }
    val pending get() = edit.pending
    val failed get() = edit.failed

    suspend fun refresh() {
        if (loading || pending != null || token.isBlank() || animeId <= 0) return
        loading = true
        loadFailed = false
        rows = null
        edits.clear()
        try {
            // Returning from another title or the inbox can restore an older details snapshot.
            rows = withContext(Dispatchers.IO) {
                val (info, videos) = api.getAnimeWithVideos(animeId, token)
                check(info.id == animeId)
                if (info.canManageVoiceSubscriptions(videos, signedIn = true)) {
                    videos.detailsSubscriptionSourceGroups(animeId)
                } else emptyList()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            loadFailed = true
        } finally {
            loading = false
        }
    }

    suspend fun toggle(row: VideoVariant) {
        val current = rows ?: return
        // A callback from an earlier account, refresh or toggle must never reverse a newer choice.
        if (current.none { it === row }) return
        val attempt = edits.begin(row) ?: return
        try {
            val change = withContext(Dispatchers.IO) { subscriptions.toggle(row, current) }
            currentCoroutineContext().ensureActive()
            rows = change.applyTo(current)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            attempt.finish(failed = true)
        } finally {
            attempt.finish()
        }
    }
}

@Composable
internal fun BindVoiceSubscriptions(
    api: YummyAnimeApi,
    token: String,
    animeId: Long,
    onDismiss: () -> Unit,
) = key(api, token, animeId) {
    val subscriptions = remember { DesktopVoiceSubscriptions(api, token, animeId) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(subscriptions) { subscriptions.refresh() }
    VoiceSubscriptionsDialog(
        rows = subscriptions.rows,
        onToggle = { row -> scope.launch { subscriptions.toggle(row) } },
        onDismiss = onDismiss,
        pending = subscriptions.pending,
        failed = subscriptions.failed,
        onRetryLoad = if (subscriptions.loadFailed) ({ scope.launch { subscriptions.refresh() } }) else null,
    )
}
