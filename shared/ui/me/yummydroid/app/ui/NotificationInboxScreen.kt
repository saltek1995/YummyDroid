package me.yummydroid.app.ui

import me.yummydroid.app.data.CachedProfileNotifications
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.NotificationInboxSnapshot
import me.yummydroid.app.R
import me.yummydroid.app.data.NotificationCategory
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.notificationCategory
import me.yummydroid.app.formatNotificationTimestamp
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

private fun List<SiteNotification>.shownNotifications(hidden: Set<NotificationCategory>) =
    if (hidden.isEmpty()) this else filterNot { it.notificationCategory() in hidden }

internal typealias DeleteNotifications = (Set<Long>, (Set<Long>) -> Unit) -> Unit

@Composable
internal fun NotificationInboxScreen(
    profileId: Long?,
    state: NotificationInboxSnapshot,
    hidden: Set<NotificationCategory>,
    onCategoriesChanged: ((Set<NotificationCategory>) -> Unit)?,
    onOpenNotification: (SiteNotification) -> Unit,
    onMarkRead: (SiteNotification) -> Unit,
    onMarkAllRead: () -> Unit,
    onDelete: (SiteNotification) -> Unit,
    onDeleteSelected: DeleteNotifications?,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onDismiss: () -> Unit,
    scroll: LazyListState? = null,
    active: Boolean = true,
    returnId: Long? = null,
    onReturned: () -> Unit = {},
) = key(profileId) {
    // IDs may repeat across viewers. Pending actions belong to this inbox only.
    val list = scroll ?: rememberLazyListState()
    val dialogs = remember { InboxDialogsState() }
    val selection = remember(onDeleteSelected != null) { NotificationSelection() }
    val visible = remember(state.rows, hidden) {
        state.rows.shownNotifications(hidden)
    }
    val projection = InboxProjection(state, hidden, visible)
    val canSelect = onDeleteSelected != null && visible.isNotEmpty()
    if (canSelect && selection.open) {
        NotificationSelectionDialog(visible, selection, onDeleteSelected)
    } else {
        val focusFilter = remember(active) { active && returnId == null }
        ShelfDialog(
            maxPanelWidth = 600.dp,
            onDismissRequest = onDismiss,
            paneTitle = uiText(R.string.ui_notifications),
            text = {
                NotificationList(
                    state = projection.displayed,
                    scroll = list,
                    returnId = returnId.takeIf { active && !state.loading },
                    onReturned = onReturned,
                    filteredEmpty = projection.filteredEmpty,
                    onLoadMore = onLoadMore,
                    onEditCategories = { dialogs.choosing = true },
                    onOpenNotification = onOpenNotification,
                    onMarkRead = onMarkRead,
                    onMarkAllRead = { dialogs.requestReadAll(projection, onMarkAllRead) },
                    onDelete = onDelete,
                    actions = {
                        InboxActions(
                            state, hidden, active, focusFilter, onRefresh,
                            select = if (canSelect) ({ selection.open = true }) else null,
                            filter = if (onCategoriesChanged != null) ({ dialogs.choosing = true }) else null,
                        )
                    },
                )
            },
            confirmButton = null,
        )
        InboxDialogs(dialogs, hidden, state.rows, onCategoriesChanged, onMarkAllRead) {
            onReturned()
            list.requestScrollToItem(0)
        }
    }
}

private class InboxProjection(
    private val source: NotificationInboxSnapshot,
    private val hidden: Set<NotificationCategory>,
    private val visible: List<SiteNotification>,
) {
    private val allHidden = hidden.size == NotificationCategory.entries.size
    val filteredEmpty get() = visible.isEmpty() && (source.rows.isNotEmpty() || allHidden && source.paging.canLoadMore)
    val requiresConfirmation get() = hidden.isNotEmpty() || source.paging.canLoadMore || source.unread != null
    val displayed get() = source.copy(
        rows = visible,
        paging = if (allHidden) source.paging.copy(canLoadMore = false) else source.paging,
    )
}

@Composable
private fun InboxActions(
    state: NotificationInboxSnapshot,
    hidden: Set<NotificationCategory>,
    active: Boolean,
    focusFilter: Boolean,
    onRefresh: () -> Unit,
    select: (() -> Unit)?,
    filter: (() -> Unit)?,
) {
    if (select != null) {
        DialogHeaderAction(
            Icons.Default.Checklist, uiText(R.string.notification_select), select,
            enabled = !state.loading,
        )
    }
    if (filter != null) {
        Box {
            val hiddenCount = uiText(R.string.profile_inbox_hidden_count, hidden.size)
            DialogHeaderAction(
                Icons.Default.FilterList, uiText(R.string.notification_filter_title), filter,
                Modifier.navigationEntryFocus(focusFilter && state.error == null)
                    .semantics { if (hidden.isNotEmpty()) stateDescription = hiddenCount },
                enabled = !state.loading,
            )
            if (hidden.isNotEmpty()) Box(
                Modifier.align(Alignment.TopEnd).padding(7.dp).size(7.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
    }
    DialogHeaderAction(
        Icons.Default.Refresh, uiText(R.string.ui_refresh), onRefresh,
        Modifier.navigationEntryFocus(active && state.error != null), enabled = !state.loading,
    )
}

private class InboxDialogsState {
    var choosing by mutableStateOf(false)
    var confirmReadAll by mutableStateOf(false)

    fun requestReadAll(projection: InboxProjection, markAllRead: () -> Unit) {
        if (projection.requiresConfirmation) confirmReadAll = true else markAllRead()
    }
}

@Composable
private fun InboxDialogs(
    dialogs: InboxDialogsState,
    hidden: Set<NotificationCategory>,
    rows: List<SiteNotification>,
    onCategoriesChanged: ((Set<NotificationCategory>) -> Unit)?,
    onMarkAllRead: () -> Unit,
    resetList: () -> Unit,
) {
    if (dialogs.choosing && onCategoriesChanged != null) {
        NotificationCategoriesDialog(
            disabled = hidden,
            notifications = rows,
            onDismiss = { dialogs.choosing = false },
            onApply = { draft ->
                if (draft != hidden) {
                    onCategoriesChanged(draft)
                    resetList()
                }
                dialogs.choosing = false
            },
        )
    }
    if (dialogs.confirmReadAll) {
        val scope = uiText(R.string.profile_inbox_read_account)
        ConfirmActionDialog(
            title = uiText(R.string.ui_mark_all_read),
            message = if (hidden.isEmpty()) scope else scope + "\n" + uiText(R.string.notification_filter_mark_all),
            confirmText = uiText(R.string.ui_mark_all_read),
            dismiss = { dialogs.confirmReadAll = false },
            confirm = onMarkAllRead,
        )
    }
}

@Composable
private fun NotificationToggle(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = YummySizes.actionSize)
            .semantics {
                role = Role.Checkbox
                toggleableState = ToggleableState(selected)
            }
            .dpadClickable(YummyRadii.actionShape, onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Checkbox(checked = selected, onCheckedChange = null)
        Text(
            text = title, style = MaterialTheme.typography.bodyMedium, maxLines = 3,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(vertical = YummySpacing.sm),
        )
    }
}

private class NotificationSelection {
    var open by mutableStateOf(false)
    var ids by mutableStateOf(emptySet<Long>())
    var busy by mutableStateOf(false)
    var failed by mutableStateOf(false)

    fun close() {
        open = false
        if (!busy) {
            ids = emptySet()
            failed = false
        }
    }
}

@Composable
private fun NotificationSelectionDialog(
    notifications: List<SiteNotification>,
    selection: NotificationSelection,
    delete: DeleteNotifications,
) {
    val available = remember(notifications) { notifications.mapTo(linkedSetOf(), SiteNotification::id) }
    val selected = selection.ids.intersect(available)
    var confirm by remember(selection, selected) { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    ShelfDialog(
        maxPanelWidth = 600.dp,
        onDismissRequest = selection::close,
        paneTitle = uiText(R.string.notification_selected_count, selected.size),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (selection.failed) {
                    ProfileError(uiText(R.string.notification_delete_failed, selected.size))
                }
                LazyColumn(
                    state = scroll,
                    modifier = Modifier.navigationScrollRegion(scroll).fillMaxWidth().heightIn(max = 680.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!selection.busy) item(key = "select-visible") {
                        Box(Modifier.navigationEntryFocus(true)) {
                            NotificationToggle(
                                title = uiText(R.string.notification_select_visible),
                                selected = selected == available,
                                onClick = {
                                    selection.failed = false
                                    selection.ids = if (selected == available) emptySet() else available
                                },
                            )
                        }
                    }
                    items(notifications, key = SiteNotification::id) { notification ->
                        val checked = notification.id in selected
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .semantics {
                                    role = Role.Checkbox
                                    toggleableState = ToggleableState(checked)
                                }
                                .dpadClickable(YummyRadii.actionShape, enabled = !selection.busy) {
                                    selection.failed = false
                                    selection.ids = if (checked) selected - notification.id else selected + notification.id
                                }
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Checkbox(checked, onCheckedChange = null, enabled = !selection.busy)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                ProfileNotificationHeader(notification, !notification.viewed, MaterialTheme.colorScheme.secondary)
                                ProfileNotificationBody(notification, !notification.viewed)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            DialogActionButton(
                uiText(R.string.notification_delete_selected) + " (${selected.size})", { confirm = true },
                modifier = Modifier.semantics(mergeDescendants = true) { if (selected.isEmpty() || selection.busy) disabled() },
                enabled = selected.isNotEmpty() && !selection.busy, loading = selection.busy, compact = true,
            )
        },
    )
    if (confirm && !selection.busy && selected.isNotEmpty()) ConfirmActionDialog(
        uiText(R.string.notification_delete_selected), uiText(R.string.notification_delete_confirm, selected.size),
        uiText(R.string.ui_delete), { confirm = false },
    ) {
        selection.busy = true
        selection.failed = false
        delete(selected) { remaining ->
            selection.busy = false
            selection.ids = remaining
            selection.failed = remaining.isNotEmpty()
            if (remaining.isEmpty()) selection.close()
        }
    }
}

@Composable
private fun NotificationCategoriesDialog(
    disabled: Set<NotificationCategory>,
    notifications: List<SiteNotification>,
    onDismiss: () -> Unit,
    onApply: (Set<NotificationCategory>) -> Unit,
) {
    var draft by remember(disabled) { mutableStateOf(disabled) }
    val unread = remember(notifications) {
        notifications.filterNot(SiteNotification::viewed).groupingBy { it.notificationCategory() }.eachCount()
    }
    ShelfDialog(
        maxPanelWidth = 460.dp,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.notification_filter_title),
        scrollBody = true,
        text = {
            Column {
                Text(
                    uiText(R.string.notification_filter_hint) + if (unread.isEmpty()) "" else
                        "\n" + uiText(R.string.notification_category_counts),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                for (category in NotificationCategory.entries) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).navigationEntryFocus(category == NotificationCategory.Episodes)) {
                            NotificationToggle(
                                title = uiText(category.label),
                                selected = category !in draft,
                                onClick = { draft = if (category in draft) draft - category else draft + category },
                            )
                        }
                        unread[category]?.let { count ->
                            Text(count.toString(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        },
        dismissButton = {
            DialogActionButton(uiText(R.string.ui_reset), { draft = emptySet() }, compact = true)
            DialogActionButton(uiText(R.string.ui_cancel), onDismiss, compact = true)
        },
        confirmButton = {
            DialogActionButton(uiText(R.string.ui_apply), { onApply(draft) }, primary = true, compact = true)
        },
    )
}

@Composable
private fun NotificationRow(
    notification: SiteNotification,
    enabled: Boolean,
    onOpen: () -> Unit,
    onMarkRead: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    var removing by remember(notification.id) { mutableStateOf(false) }
    if (removing) {
        val label = notification.title.ifBlank { notification.text }
        val warning = uiText(R.string.profile_inbox_delete_one)
        ConfirmActionDialog(
            title = uiText(R.string.ux_delete_notice),
            message = if (label.isBlank()) warning else "$warning\n\n$label",
            confirmText = uiText(R.string.profile_inbox_delete_permanently),
            dismiss = { removing = false },
            confirm = onDelete,
        )
    }
    val unread = !notification.viewed
    Surface(
        modifier = Modifier.dpadClickable(shape, enabled, onOpen),
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Row),
        shape = shape,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(
                    modifier = Modifier.weight(1f).padding(top = 4.dp, end = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    ProfileNotificationHeader(notification, unread, MaterialTheme.colorScheme.primary)
                    ProfileNotificationTitle(notification, unread)
                }
                if (unread) {
                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                        DialogHeaderAction(
                            Icons.Default.Check, uiText(R.string.ui_mark_read), onMarkRead, Modifier.size(YummySizes.actionSize), enabled = enabled,
                        )
                    }
                }
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                    DialogHeaderAction(
                        Icons.Default.DeleteOutline, uiText(R.string.ui_delete), { removing = true }, Modifier.size(YummySizes.actionSize), enabled = enabled,
                    )
                }
            }
            ProfileNotificationText(notification, modifier = Modifier.padding(end = 8.dp))
        }
    }
}

@Composable
private fun ProfileNotificationHeader(
    notification: SiteNotification,
    unread: Boolean,
    unreadAccent: Color,
) {
    val style = MaterialTheme.typography.labelSmall
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (unread) {
            val label = uiText(R.string.ui_sort_new)
            val lineHeight = with(LocalDensity.current) { style.lineHeight.toDp() }
            Box(Modifier.height(lineHeight), contentAlignment = Alignment.Center) {
                Box(Modifier.size(6.dp).background(unreadAccent, CircleShape).semantics { stateDescription = label })
            }
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            val date = formatNotificationTimestamp(notification.dateSeconds)
            val category = uiText(notification.notificationCategory().label)
            val inline = if (date.isBlank()) category else "$date · $category"
            val label = if (date.isNotBlank() &&
                rememberTextMeasurer().measure(inline, style, softWrap = false).size.width > constraints.maxWidth
            ) "$date\n$category" else inline
            Text(label, Modifier.fillMaxWidth(), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ProfileNotificationBody(notification: SiteNotification, unread: Boolean, fullText: Boolean = false) {
    ProfileNotificationTitle(notification, unread, fullText)
    ProfileNotificationText(notification, fullText = fullText)
}

@Composable
private fun ProfileNotificationTitle(notification: SiteNotification, unread: Boolean, fullText: Boolean = false) {
    Text(
        text = notification.title.ifBlank { uiText(R.string.ui_notifications) },
        style = MaterialTheme.typography.titleSmall,
        fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
        maxLines = if (fullText) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ProfileNotificationText(
    notification: SiteNotification,
    modifier: Modifier = Modifier,
    fullText: Boolean = false,
) {
    if (notification.text.isNotBlank()) {
        Text(
            text = notification.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (fullText) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun NotificationPanel(
    hasItems: Boolean,
    actions: @Composable () -> Unit,
    status: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    // Lists own their scrolling. Let a long error or filtered-empty message scroll with its actions.
    Column(
        modifier = Modifier.fillMaxWidth()
            .then(if (hasItems) Modifier else Modifier.navigationVerticalScroll(rememberScrollState())),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
        ) {
            Box(Modifier.weight(1f).align(Alignment.CenterVertically)) { status() }
            Row(Modifier.align(Alignment.CenterVertically)) { actions() }
        }
        content()
    }
}

@Composable
internal fun NotificationList(
    state: NotificationInboxSnapshot,
    onOpenNotification: (SiteNotification) -> Unit,
    onMarkRead: (SiteNotification) -> Unit,
    onMarkAllRead: () -> Unit,
    onDelete: (SiteNotification) -> Unit,
    filteredEmpty: Boolean,
    onLoadMore: () -> Unit,
    scroll: LazyListState = rememberLazyListState(),
    returnId: Long? = null,
    onReturned: () -> Unit = {},
    onEditCategories: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    val notifications = state.rows
    val error = state.error
    val hasUnread = state.unread?.let { it > 0 } ?: notifications.any { !it.viewed }
    NotificationPanel(
        hasItems = notifications.isNotEmpty(),
        actions = actions,
        status = {
            when {
                state.loading -> Box(
                    Modifier.fillMaxWidth().height(YummySizes.actionSize), contentAlignment = Alignment.Center,
                ) { LoadingIndicator() }
                error != null -> ProfileError(error)
                hasUnread -> DialogActionButton(
                    text = uiText(R.string.ui_mark_all_read),
                    onClick = onMarkAllRead,
                    compact = true,
                    badgeText = state.unread?.toString(),
                )
                else -> Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = YummySizes.actionSize),
                    horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Notifications, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = when {
                            notifications.isNotEmpty() -> "${notifications.size} ${uiText(R.string.ui_loaded)}"
                            filteredEmpty -> uiText(R.string.notification_filter_empty)
                            state.paging.canLoadMore -> uiText(R.string.notification_load_empty)
                            else -> uiText(R.string.ui_no_notifications)
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
    ) {
        if (notifications.isNotEmpty()) {
            NotificationRows(
                state, scroll, returnId, onReturned, onLoadMore, onOpenNotification, onMarkRead, onDelete,
            )
        } else if (!state.loading) {
            if (hasUnread && filteredEmpty) Text(uiText(R.string.notification_filter_empty))
            if (filteredEmpty && onEditCategories != null) {
                CenteredListAction(
                    uiText(R.string.profile_inbox_edit_categories), onEditCategories,
                    modifier = Modifier.navigationEntryFocus(!state.paging.canLoadMore),
                )
            }
            if (state.paging.canLoadMore) NotificationPagingActions(state, onLoadMore, preferFocus = true)
        }
    }
}

@Composable
private fun NotificationRows(
    state: NotificationInboxSnapshot,
    scroll: LazyListState,
    returnId: Long?,
    onReturned: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenNotification: (SiteNotification) -> Unit,
    onMarkRead: (SiteNotification) -> Unit,
    onDelete: (SiteNotification) -> Unit,
) {
    val rows = state.rows
    val entry = remember { FocusRequester() }
    var openedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var removed by remember { mutableStateOf<Pair<Long, Int>?>(null) }
    val removedIndex = removed?.takeIf { pending -> rows.none { it.id == pending.first } }?.second
    val restore = returnId ?: removedIndex?.let { rows[it.coerceAtMost(rows.lastIndex)].id }
    val input = LocalInputModeManager.current
    LaunchedEffect(restore) {
        if (restore == null) return@LaunchedEffect
        val index = rows.indexOfFirst { it.id == restore }
        // A resize while another object was open may have moved the row out of view.
        if (index >= 0 && (returnId != null || input.inputMode != InputMode.Touch)) {
            for (attempt in 0 until 6) {
                withFrameNanos { }
                if (scroll.layoutInfo.visibleItemsInfo.any { it.key == restore }) {
                    if (entry.requestFocusSafely()) break
                } else if (attempt == 0) scroll.scrollToItem(index)
            }
        }
        if (returnId != null) onReturned() else removed = null
    }
    LazyColumn(
        state = scroll,
        modifier = Modifier.navigationScrollRegion(scroll).fillMaxWidth().heightIn(max = 680.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(rows, key = SiteNotification::id) { notification ->
            val focus = if (notification.id == restore) Modifier.focusRequester(entry)
                else Modifier.navigationEntryFocus(openedId == notification.id && restore == null)
            Box(focus) {
                NotificationRow(
                    notification = notification,
                    enabled = !state.loading,
                    onOpen = {
                        openedId = notification.id
                        onOpenNotification(notification)
                    },
                    onMarkRead = { onMarkRead(notification) },
                    onDelete = {
                        removed = notification.id to rows.indexOf(notification)
                        onDelete(notification)
                    },
                )
            }
        }
        if (state.paging.canLoadMore) item(key = "more-notifications") {
            NotificationPagingActions(state, onLoadMore)
        }
    }
}

@Composable
private fun NotificationPagingActions(
    state: NotificationInboxSnapshot,
    onLoadMore: () -> Unit,
    preferFocus: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        state.paging.error?.let { ProfileError(it) }
        CenteredListAction(
            text = uiText(if (state.paging.error == null) R.string.notification_load_more else R.string.ui_retry),
            onClick = onLoadMore,
            loading = state.paging.isLoadingMore,
            enabled = !state.loading,
            modifier = Modifier.navigationEntryFocus(preferFocus),
        )
    }
}

@Composable
internal fun SavedNotificationInbox(
    profileId: Long,
    disabled: Set<NotificationCategory>,
    read: suspend (Long) -> CachedProfileNotifications?,
    scrollKey: (VisualGridDirection) -> Boolean,
    onDismiss: () -> Unit,
) {
    // Reset synchronously on a switch. A remembered result from another viewer must never flash.
    var snapshot by remember(profileId) { mutableStateOf<CachedProfileNotifications?>(null) }
    var loading by remember(profileId) { mutableStateOf(true) }
    LaunchedEffect(profileId) {
        if (profileId > 0) snapshot = read(profileId)?.takeIf { it.profileId == profileId }
        loading = false
    }
    SavedNotifications(
        profileId = profileId,
        rows = snapshot?.notifications.orEmpty(),
        hidden = disabled,
        loading = loading,
        savedAtMs = snapshot?.savedAtMs,
        scrollKey = scrollKey,
        onDismiss = onDismiss,
    )
}

@Composable
private fun SavedNotifications(
    profileId: Long,
    rows: List<SiteNotification>,
    hidden: Set<NotificationCategory>,
    loading: Boolean,
    savedAtMs: Long?,
    scrollKey: (VisualGridDirection) -> Boolean,
    onDismiss: () -> Unit,
) {
    val visible = remember(rows, hidden) { rows.shownNotifications(hidden) }
    var selectedId by remember(profileId, hidden) { mutableStateOf<Long?>(null) }
    var reading by remember(profileId, hidden) { mutableStateOf(false) }
    val selected = if (reading) visible.firstOrNull { it.id == selectedId } else null
    ShelfDialog(
        maxPanelWidth = 600.dp,
        onDismissRequest = { if (selected != null) reading = false else onDismiss() },
        paneTitle = uiText(R.string.ui_notifications),
        text = {
            when {
                loading -> Box(Modifier.fillMaxWidth().heightIn(min = 96.dp), contentAlignment = Alignment.Center) {
                    LoadingIndicator()
                }
                savedAtMs == null -> Text(uiText(R.string.notification_cache_missing))
                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        uiText(R.string.notification_cache_as_of, formatNotificationTimestamp(savedAtMs)),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    val scroll = rememberLazyListState()
                    if (selected != null) {
                        NotificationReader(selected, scrollKey)
                    } else if (visible.isEmpty()) {
                        Text(
                            if (rows.isEmpty()) uiText(R.string.ui_no_notifications)
                            else uiText(R.string.notification_filter_empty),
                        )
                    } else {
                        LazyColumn(
                            state = scroll,
                            modifier = Modifier.navigationScrollRegion(scroll).fillMaxWidth().heightIn(max = 460.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            itemsIndexed(visible, key = { _, notice -> notice.id }) { index, notice ->
                                Column(
                                    modifier = Modifier.fillMaxWidth()
                                        .navigationEntryFocus(if (selectedId == null) index == 0 else notice.id == selectedId)
                                        .dpadClickable(YummyRadii.actionShape) {
                                            selectedId = notice.id
                                            reading = true
                                        }.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    ProfileNotificationHeader(notice, !notice.viewed, MaterialTheme.colorScheme.secondary)
                                    ProfileNotificationBody(notice, !notice.viewed)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = null,
    )
}

@Composable
internal fun NotificationDetail(
    notice: SiteNotification,
    scrollKey: ((VisualGridDirection) -> Boolean)? = null,
    onDismiss: () -> Unit,
) {
    ShelfDialog(
        paneTitle = uiText(R.string.ui_notifications),
        onDismissRequest = onDismiss,
        maxPanelWidth = 600.dp,
        text = { NotificationReader(notice, scrollKey) },
        confirmButton = null,
    )
}

@Composable
internal fun NotificationReader(
    notice: SiteNotification,
    scrollKey: ((VisualGridDirection) -> Boolean)?,
) {
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp)
            .navigationScrollRegion(scroll)
            .navigationKeyPolicy { event ->
                scrollKey != null && event.type == KeyEventType.KeyDown &&
                    event.key.toVisualGridDirectionOrNull()?.let(scrollKey) == true
            }
            .navigationEntryFocus(true).focusRing(YummyRadii.actionShape).focusable()
            .verticalScroll(scroll).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ProfileNotificationHeader(notice, !notice.viewed, MaterialTheme.colorScheme.secondary)
        ProfileNotificationBody(notice, !notice.viewed, fullText = true)
    }
}
