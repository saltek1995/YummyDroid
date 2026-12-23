package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.data.profileDisplayKey
import me.yummydroid.app.data.profilePlayerTitle
import me.yummydroid.app.data.profileVoiceTitle
import me.yummydroid.app.formatNotificationTimestamp
import me.yummydroid.app.readyDataOrNull
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummyActionBorder
import me.yummydroid.app.ui.theme.yummyActionContentColor
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceBorder
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

// ProfileNotificationDialogs
@Composable
internal fun ProfileNotificationsDialog(
    notificationsState: LoadState<List<SiteNotification>>,
    onOpenNotification: (SiteNotification) -> Unit,
    onMarkRead: (SiteNotification) -> Unit,
    onMarkAllRead: () -> Unit,
    onDelete: (SiteNotification) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    ShelfDialog(
        icon = Icons.Default.Notifications,
        maxPanelWidth = 600.dp,
        onDismissRequest = onDismiss,
        title = { Text(uiText(UiStringKey.Notifications)) },
        text = {
            ProfileNotificationsDialogContent(
                notificationsState = notificationsState,
                onOpenNotification = onOpenNotification,
                onMarkRead = onMarkRead,
                onMarkAllRead = onMarkAllRead,
                onDelete = onDelete,
            )
        },
        confirmButton = null,
        headerActions = {
            DialogHeaderAction(
                Icons.Default.Refresh, uiText(UiStringKey.Refresh), onRefresh,
                Modifier.navigationEntryFocus(notificationsState is LoadState.Error),
            )
        },
        focusClose = notificationsState.readyDataOrNull()?.isEmpty() == true,
    )
}

// ProfileNotificationRow
@Composable
internal fun ProfileNotificationRow(
    notification: SiteNotification,
    onOpen: () -> Unit,
    onMarkRead: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    var removing by remember(notification.id) { mutableStateOf(false) }
    if (removing) ConfirmActionDialog(
        uiText(R.string.ux_delete_notice), notification.title.ifBlank { notification.text },
        uiText(UiStringKey.Delete), { removing = false }, onDelete,
    )
    val unread = !notification.viewed
    val unreadAccent = MaterialTheme.colorScheme.secondary
    Surface(
        modifier = Modifier
            .dpadClickable(shape, onOpen)
            .notificationUnreadBorder(unread, unreadAccent, shape),
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Row),
        shape = shape,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ProfileNotificationUnreadIndicator(unread, unreadAccent)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                ProfileNotificationHeader(notification, unread, unreadAccent)
                ProfileNotificationBody(notification, unread)
                ProfileNotificationActions(unread, onMarkRead) { removing = true }
            }
        }
    }
}

private fun Modifier.notificationUnreadBorder(
    unread: Boolean,
    accent: Color,
    shape: RoundedCornerShape,
): Modifier {
    return if (unread) border(1.dp, accent.copy(alpha = 0.28f), shape) else this
}

@Composable
private fun ProfileNotificationUnreadIndicator(unread: Boolean, accent: Color) {
    Box(
        modifier = Modifier
            .width(3.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(50))
            .background(if (unread) accent.copy(alpha = 0.85f) else Color.Transparent),
    )
}

@Composable
private fun ProfileNotificationHeader(
    notification: SiteNotification,
    unread: Boolean,
    unreadAccent: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = formatNotificationTimestamp(notification.dateSeconds),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (unread) ProfileNotificationUnreadBadge()
    }
}

@Composable
private fun ProfileNotificationUnreadBadge() {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.78f),
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = uiText(UiStringKey.New),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun ProfileNotificationBody(notification: SiteNotification, unread: Boolean) {
    Text(
        text = notification.title.ifBlank { uiText(UiStringKey.Notifications) },
        style = MaterialTheme.typography.titleSmall,
        fontWeight = if (unread) FontWeight.Black else FontWeight.Bold,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth(),
    )
    if (notification.text.isNotBlank()) {
        Text(
            text = notification.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ProfileNotificationActions(
    unread: Boolean,
    onMarkRead: () -> Unit,
    onDelete: () -> Unit,
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (unread) {
            ProfileNotificationActionChip(
                text = uiText(UiStringKey.MarkRead),
                onClick = onMarkRead,
            )
        }
        ProfileNotificationActionChip(
            text = uiText(UiStringKey.Delete),
            onClick = onDelete,
            destructive = true,
        )
    }
}

@Composable
private fun ProfileNotificationActionChip(
    text: String,
    onClick: () -> Unit,
    destructive: Boolean = false,
) {
    val shape = YummyRadii.actionShape
    Surface(
        modifier = Modifier.dpadClickable(shape, onClick),
        color = yummyActionSurfaceColor(),
        contentColor = yummyActionContentColor(destructive = destructive),
        border = yummyActionBorder(),
        shape = shape,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 11.dp),
        )
    }
}

@Composable
private fun statusPaneHeight() = if (currentWindowSizeDp().height < 420.dp) 96.dp else 160.dp

// ProfileNotificationsDialogContent
@Composable
internal fun ProfileNotificationsDialogContent(
    notificationsState: LoadState<List<SiteNotification>>,
    onOpenNotification: (SiteNotification) -> Unit,
    onMarkRead: (SiteNotification) -> Unit,
    onMarkAllRead: () -> Unit,
    onDelete: (SiteNotification) -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        when (notificationsState) {
            LoadState.Loading -> ProfileNotificationMessageBox(contentAlignment = Alignment.Center) {
                LoadingPane(
                    Modifier
                        .fillMaxWidth()
                        .height(statusPaneHeight()),
                )
            }
            is LoadState.Error -> ProfileNotificationMessageBox {
                InlineErrorMessage(message = notificationsState.message)
            }
            is LoadState.Ready -> ProfileNotificationsReadyContent(
                notifications = notificationsState.data,
                onOpenNotification = onOpenNotification,
                onMarkRead = onMarkRead,
                onMarkAllRead = onMarkAllRead,
                onDelete = onDelete,
            )
        }
    }
}

// Keep the next row under the remote after a confirmed deletion. Wait for the
// collection to change so a failed operation leaves the original target alone.
@Composable
private fun <T> rememberRemovalFocus(items: List<T>): Pair<(T) -> Modifier, (T) -> Unit> {
    val input = LocalInputModeManager.current
    val target = remember { FocusRequester() }
    var removed by remember { mutableStateOf<Pair<T, Int>?>(null) }
    val pending = removed
    val restore = pending != null && pending.first !in items
    UiControlEffect(restore, enabled = restore) {
        if (input.inputMode != InputMode.Touch && items.isNotEmpty()) {
            repeat(6) {
                withFrameNanos { }
                if (target.requestFocusSafely()) {
                    removed = null
                    return@UiControlEffect
                }
            }
        }
        removed = null
    }
    val next = if (restore) items.getOrNull(pending.second.coerceAtMost(items.lastIndex)) else null
    return { item: T -> if (item == next) Modifier.focusRequester(target) else Modifier } to { item: T ->
        removed = item to items.indexOf(item)
    }
}

@Composable
private fun ProfileNotificationsReadyContent(
    notifications: List<SiteNotification>,
    onOpenNotification: (SiteNotification) -> Unit,
    onMarkRead: (SiteNotification) -> Unit,
    onMarkAllRead: () -> Unit,
    onDelete: (SiteNotification) -> Unit,
) {
    if (notifications.isEmpty()) {
        ProfileNotificationMessageBox(contentAlignment = Alignment.Center) {
            ProfileEmptyState(
                title = uiText(UiStringKey.NoNotifications),
                icon = Icons.Default.Notifications,
            )
        }
        return
    }
    val (target, deleting) = rememberRemovalFocus(notifications)
    val navigationScrollState = androidx.compose.foundation.lazy.rememberLazyListState()
    LazyColumn(
        state = navigationScrollState,
        modifier = Modifier.navigationScrollRegion(navigationScrollState)
            .fillMaxWidth()
            .heightIn(max = 460.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (notifications.any { !it.viewed }) {
            item(key = "mark-all-read") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    TextButton(
                        shape = YummyRadii.actionShape,
                        onClick = onMarkAllRead,
                        modifier = Modifier.navigationFocusTarget().focusRing(YummyRadii.actionShape),
                    ) { Text(uiText(UiStringKey.MarkAllRead)) }
                }
            }
        }
        items(
            notifications,
            key = { notification -> "profile-notification:${notification.id}" },
        ) { notification ->
            Box(target(notification)) {
                ProfileNotificationRow(
                    notification = notification,
                    onOpen = { onOpenNotification(notification) },
                    onMarkRead = { onMarkRead(notification) },
                    onDelete = { deleting(notification); onDelete(notification) },
                )
            }
        }
    }
}

@Composable
private fun ProfileNotificationMessageBox(
    contentAlignment: Alignment = Alignment.CenterStart,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = statusPaneHeight(), max = 460.dp)
            .navigationVerticalScroll(rememberScrollState()),
        contentAlignment = contentAlignment,
        content = content,
    )
}

@Composable
internal fun ProfileSubscriptionsDialog(
    subscriptionsState: LoadState<List<VideoSubscription>>,
    onOpenAnime: (Long) -> Unit,
    onUnsubscribe: (VideoSubscription) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    ShelfDialog(
        icon = Icons.Default.Subscriptions,
        maxPanelWidth = if ((subscriptionsState.readyDataOrNull()?.size ?: 0) <= 2) 460.dp else 760.dp,
        onDismissRequest = onDismiss,
        title = { Text(uiText(UiStringKey.Subscriptions)) },
        text = {
            ProfileSubscriptionsContent(subscriptionsState, onOpenAnime, onUnsubscribe)
        },
        confirmButton = null,
        headerActions = {
            DialogHeaderAction(
                Icons.Default.Refresh, uiText(UiStringKey.Refresh), onRefresh,
                Modifier.navigationEntryFocus(subscriptionsState is LoadState.Error),
            )
        },
        focusClose = subscriptionsState.readyDataOrNull()?.isEmpty() == true,
    )
}

@Composable
private fun ProfileSubscriptionsContent(
    subscriptionsState: LoadState<List<VideoSubscription>>,
    onOpenAnime: (Long) -> Unit,
    onUnsubscribe: (VideoSubscription) -> Unit,
) {
    when (subscriptionsState) {
        LoadState.Loading -> ProfileSubscriptionsStatusPane(Alignment.Center) {
            LoadingPane(
                Modifier
                    .fillMaxWidth()
                    .height(statusPaneHeight()),
            )
        }
        is LoadState.Error -> ProfileSubscriptionsStatusPane(Alignment.CenterStart) {
            InlineErrorMessage(message = subscriptionsState.message)
        }
        is LoadState.Ready -> ProfileSubscriptionsReadyContent(
            subscriptions = remember(subscriptionsState.data) {
                subscriptionsState.data.profileSubscriptionsForManagement()
            },
            onOpenAnime = onOpenAnime,
            onUnsubscribe = onUnsubscribe,
        )
    }
}

@Composable
private fun ProfileSubscriptionsStatusPane(
    contentAlignment: Alignment,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = statusPaneHeight(), max = 420.dp)
            .navigationVerticalScroll(rememberScrollState()),
        contentAlignment = contentAlignment,
    ) {
        content()
    }
}

@Composable
private fun ProfileSubscriptionsReadyContent(
    subscriptions: List<VideoSubscription>,
    onOpenAnime: (Long) -> Unit,
    onUnsubscribe: (VideoSubscription) -> Unit,
) {
    if (subscriptions.isEmpty()) {
        ProfileSubscriptionsStatusPane(Alignment.Center) {
            ProfileEmptyState(
                title = uiText(UiStringKey.NoSubscriptions),
                icon = Icons.Default.Subscriptions,
            )
        }
        return
    }
    val (target, deleting) = rememberRemovalFocus(subscriptions)
    val navigationScrollState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val window = currentWindowSizeDp()
    val minCardWidth = 116.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val useRows = subscriptions.size <= 2 || window.width < 310.dp || window.height < 360.dp ||
        window.width < minCardWidth * 2 + 70.dp
    LazyVerticalGrid(
        state = navigationScrollState,
        columns = if (useRows) GridCells.Fixed(1) else GridCells.Adaptive(minSize = minCardWidth),
        modifier = Modifier.navigationScrollRegion(navigationScrollState).fillMaxWidth().heightIn(max = 520.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(
            subscriptions,
            key = { _, subscription -> "profile-subscription:${subscription.profileDisplayKey}" },
        ) { _, subscription ->
            Box(target(subscription)) {
                ProfileSubscriptionCard(
                    subscription = subscription,
                    useRow = useRows,
                    onOpenAnime = { onOpenAnime(subscription.animeId) },
                    onUnsubscribe = { deleting(subscription); onUnsubscribe(subscription) },
                )
            }
        }
    }
}

internal fun List<VideoSubscription>.profileSubscriptionsForManagement(): List<VideoSubscription> =
    distinctBy { it.profileDisplayKey }
        .sortedWith(
            compareBy<VideoSubscription> { it.title.lowercase(Locale.ROOT) }
                .thenBy { it.profileVoiceTitle.lowercase(Locale.ROOT) },
        )

@Composable
private fun ProfileSubscriptionCard(
    subscription: VideoSubscription,
    useRow: Boolean,
    onOpenAnime: () -> Unit,
    onUnsubscribe: () -> Unit,
) {
    var removing by remember(subscription) { mutableStateOf(false) }
    if (removing) ConfirmActionDialog(
        uiText(R.string.ux_unsubscribe),
        uiText(R.string.ux_unsubscribe_body, subscription.title, subscription.profileSubscriptionMetaText()),
        uiText(R.string.ux_unsubscribe), { removing = false }, onUnsubscribe,
    )
    val unsubscribe = uiText(R.string.ux_unsubscribe)
    if (useRow) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f).dpadClickable(YummyRadii.actionShape, onOpenAnime).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (subscription.posterUrl.isNotBlank()) {
                    PosterImage(
                        url = subscription.posterUrl,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp, 66.dp).clip(YummyRadii.smallShape),
                    )
                }
                Column(Modifier.weight(1f).heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
                    Text(
                        subscription.title.ifBlank { uiText(UiStringKey.Anime) },
                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        subscription.profileSubscriptionMetaText(),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            DialogHeaderAction(Icons.Default.NotificationsOff, unsubscribe, { removing = true })
        }
        return
    }
    AnimeCard(
        anime = subscription.profileAnimeCardData(uiText(UiStringKey.Anime)),
        metaText = subscription.profileSubscriptionMetaText(),
        onClick = onOpenAnime,
        topEndContent = {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = YummyRadii.actionShape,
            ) {
                IconButton(
                    shape = YummyRadii.actionShape,
                    onClick = { removing = true },
                    modifier = Modifier.size(48.dp).navigationFocusTarget(),
                ) {
                    Icon(
                        imageVector = Icons.Default.NotificationsOff,
                        contentDescription = unsubscribe,
                    )
                }
            }
        },
    )
}

internal fun VideoSubscription.profileSubscriptionMetaText(): String =
    listOf(profileVoiceTitle, profilePlayerTitle)
        .filter(String::isNotBlank)
        .joinToString(" \u2022 ")

private fun VideoSubscription.profileAnimeCardData(fallbackTitle: String): Anime = Anime(
    id = animeId,
    title = title.ifBlank { fallbackTitle },
    description = "",
    posterUrl = posterUrl,
    animeUrl = "",
    year = null,
    rating = null,
    views = 0L,
    status = "",
    type = "",
    genres = emptyList(),
    blockedIn = emptyList(),
)

@Composable
private fun ProfileEmptyState(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(YummyRadii.mediumShape)
            .background(yummySurfaceColor(YummySurfaceRole.Panel))
            .border(yummySurfaceBorder(YummySurfaceRole.Panel), YummyRadii.mediumShape)
            .padding(horizontal = YummySpacing.xl, vertical = YummySpacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(YummySpacing.md),
    ) {
        Surface(
            modifier = Modifier.size(56.dp),
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.52f),
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shape = CircleShape,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
