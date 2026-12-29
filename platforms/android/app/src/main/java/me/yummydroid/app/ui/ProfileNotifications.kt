package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.LoadState
import me.yummydroid.app.SubscriptionInboxState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.R
import me.yummydroid.app.SubscriptionNotificationScheduler
import me.yummydroid.app.SubscriptionNotificationStore
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.inboxSnapshot
import me.yummydroid.app.readyDataOrNull

internal val LocalDeleteProfileNotifications =
    compositionLocalOf<((Long, Set<Long>, (Set<Long>) -> Unit) -> Unit)?> { null }

@Composable
internal fun ProfileNotificationsDialog(
    notificationsState: LoadState<List<SiteNotification>>,
    onOpenNotification: (SiteNotification) -> Unit,
    onMarkRead: (SiteNotification) -> Unit,
    onMarkAllRead: () -> Unit,
    onDelete: (SiteNotification) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    profileId: Long? = LocalCommunity.current?.profile?.id,
    paging: PagingUiState = PagingUiState(canLoadMore = false),
    onLoadMore: () -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val store = remember(context, profileId) {
        profileId?.takeIf { it > 0L }?.let { SubscriptionNotificationStore(context, it) }
    }
    var hidden by remember(store) { mutableStateOf(store?.disabledCategories().orEmpty()) }
    val delete = LocalDeleteProfileNotifications.current
    NotificationInboxScreen(
        profileId = profileId,
        state = notificationsState.inboxSnapshot(
            paging = paging,
            // Do not offer "read all" based on a cached profile before the inbox has loaded.
            unread = LocalCommunity.current?.profile?.takeIf {
                it.id == profileId && (paging.canLoadMore || !notificationsState.readyDataOrNull().isNullOrEmpty())
            }?.unreadNotifications,
        ),
        hidden = hidden,
        onCategoriesChanged = if (store != null && profileId != null) { categories ->
            store.setDisabledCategories(categories)
            hidden = categories
            SubscriptionNotificationScheduler.refreshCategoriesAsync(context, profileId)
        } else null,
        onOpenNotification = onOpenNotification,
        onMarkRead = onMarkRead,
        onMarkAllRead = onMarkAllRead,
        onDelete = onDelete,
        onDeleteSelected = if (delete != null && profileId != null && profileId > 0) { ids, remaining ->
            delete(profileId, ids, remaining)
        } else null,
        onRefresh = onRefresh,
        onLoadMore = onLoadMore,
        onDismiss = onDismiss,
    )
}

@Composable
internal fun ProfileSubscriptionsDialog(
    subscriptionsState: SubscriptionInboxState,
    onOpenAnime: (Long) -> Unit,
    onUnsubscribe: (VideoSubscription) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val browser = rememberSaveable(LocalCommunity.current?.profile?.id, saver = SubscriptionBrowser.Saver) {
        SubscriptionBrowser()
    }
    CatalogPage(
        title = uiText(R.string.ui_subscriptions),
        onBack = { if (!browser.searchField.close()) onDismiss() },
    ) { pageWidth ->
        SubscriptionsScreen(
            browser = browser,
            pageWidth = pageWidth,
            state = subscriptionsState,
            onOpenAnime = onOpenAnime,
            onUnsubscribe = onUnsubscribe,
            onRefresh = onRefresh,
        )
    }
}
