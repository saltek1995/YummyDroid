package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.ClientSubscriptionInbox
import me.yummydroid.app.R
import me.yummydroid.app.SubscriptionInboxState
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.YummyAnimeApi

internal class DesktopSubscriptionInbox(
    private val api: YummyAnimeApi,
    private val token: String,
    private val viewerId: Long,
    val language: ContentLanguage = ContentLanguage.Russian,
    val browser: SubscriptionBrowser = SubscriptionBrowser(),
) {
    var state by mutableStateOf(SubscriptionInboxState())
        private set
    private var notice by mutableStateOf<String?>(null)
    private val inbox = ClientSubscriptionInbox(
        subscriptions = api.voiceSubscriptions(token),
        viewer = { viewerId.takeIf { it > 0 && token.isNotBlank() } },
        state = { state },
        publish = { state = it },
        loadError = { desktopText(language, R.string.voice_subscriptions_load_failed) },
        onRemoved = { confirmed, row, _ ->
            state = confirmed
            notice = desktopText(language, R.string.subscriptions_removed,
                row.title.ifBlank { desktopText(language, R.string.reading_anime_id, row.animeId) },
                row.profileSubscriptionMetaText().ifBlank { desktopText(language, R.string.voice_subscriptions_player, row.playerId) },
            )
        },
        onRemoveFailure = { _, _ -> notice = desktopText(language, R.string.ui_subscription_disable_failed) },
        onLoadFailure = { _, _ -> notice = null },
        removalContext = Dispatchers.IO,
    )
    val rows get() = state.rows
    val busy get() = state.busy
    val feedback get() = notice ?: state.error

    fun belongsTo(api: YummyAnimeApi, token: String, viewerId: Long) =
        this.api === api && this.token == token && this.viewerId == viewerId

    suspend fun refresh() = coroutineScope {
        notice = null
        inbox.refresh(this)
    }

    suspend fun unsubscribe(row: VideoSubscription) = coroutineScope {
        notice = null
        inbox.unsubscribe(this, row)
    }
}

@Composable
internal fun DesktopSubscriptions(
    inbox: DesktopSubscriptionInbox,
    onAnime: (Long) -> Unit,
) = key(inbox) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(inbox) { inbox.refresh() }
    SubscriptionsScreen(
        browser = inbox.browser,
        pageWidth = currentWindowSizeDp().width,
        state = inbox.state,
        busy = inbox.busy,
        feedback = inbox.feedback,
        onOpenAnime = onAnime,
        onUnsubscribe = { row -> scope.launch { inbox.unsubscribe(row) } },
        onRefresh = { scope.launch { inbox.refresh() } },
    )
}
