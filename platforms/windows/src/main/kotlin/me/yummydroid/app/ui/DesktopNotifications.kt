package me.yummydroid.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import java.util.prefs.Preferences
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.NotificationCategory
import me.yummydroid.app.data.SiteNotification

@Composable
internal fun DesktopNotifications(
    inbox: DesktopNotificationInbox,
    onUser: (Long) -> Unit,
    onMessage: (Long) -> Unit,
    onAnime: (Long) -> Unit,
    onCollection: (Long) -> Unit,
    active: Boolean,
    onDismiss: () -> Unit,
) {
    if (!inbox.available) {
        ShelfDialog(uiText(R.string.ui_notifications), onDismiss) { Text(uiText(R.string.notification_sign_in)) }
        return
    }
    val scope = rememberCoroutineScope()
    LaunchedEffect(inbox) { inbox.loadIfNeeded() }

    val preferences = remember { Preferences.userRoot().node("me/yummydroid/app/notifications") }
    val filterKey = "hidden.${inbox.viewerId}"
    var hidden by remember(filterKey) {
        val stored = preferences.get(filterKey, "").split(',')
        mutableStateOf(NotificationCategory.entries.filter { it.name in stored }.toSet())
    }
    var detail by remember(inbox) { mutableStateOf<SiteNotification?>(null) }
    val opened = detail
    if (opened != null) {
        NotificationDetail(opened, backButton = true) { detail = null }
        return
    }
    NotificationInboxScreen(
        profileId = inbox.viewerId,
        state = inbox.state,
        hidden = hidden,
        onCategoriesChanged = { categories ->
            hidden = categories
            preferences.put(filterKey, categories.joinToString(",") { it.name })
        },
        onOpenNotification = { item ->
            scope.launch {
                inbox.read(item) { target ->
                    if (!openLinkedObject(target, inbox.viewerId, onUser, onMessage, onAnime, onCollection)) {
                        detail = copy(viewed = true)
                    }
                }
            }
        },
        onMarkRead = { item -> scope.launch { inbox.read(item) } },
        onMarkAllRead = { scope.launch { inbox.readAll() } },
        onDelete = { item -> scope.launch { inbox.delete(setOf(item.id)) } },
        onDeleteSelected = { ids, remaining -> scope.launch { inbox.delete(ids, remaining) } },
        onRefresh = {
            scope.launch {
                inbox.load()
                if (inbox.error == null) inbox.scroll.requestScrollToItem(0)
            }
        },
        onLoadMore = { scope.launch { inbox.load(more = true) } },
        onDismiss = onDismiss,
        scroll = inbox.scroll,
        active = active,
        returnId = inbox.lastOpened,
        onReturned = { inbox.lastOpened = null },
    )
}
