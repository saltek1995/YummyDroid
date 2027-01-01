package me.yummydroid.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.ProfileNotificationCache
import me.yummydroid.app.data.ProfileNotificationUpdate
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.decodeAppJsonOrNull
import me.yummydroid.app.data.encodeAppJson
import me.yummydroid.app.data.uiLanguage

// NotificationShadeItems
internal data class NotificationShadeItem(
    val id: Long,
    val title: String,
    val text: String,
    val dateSeconds: Long,
    val category: ProfileNotificationCategory? = null,
)

internal fun List<SiteNotification>.toNotificationShadeItems(): List<NotificationShadeItem> {
    return sortedByDescending { it.dateSeconds }
        .map { notification ->
            NotificationShadeItem(
                id = notification.id,
                title = notification.title.trim(),
                text = notification.text.trim(),
                dateSeconds = notification.dateSeconds,
                category = notification.category(),
            )
        }
}

internal fun List<SiteNotification>.unreadNotificationShadeItemsJson(maxItems: Int): String? {
    val storedItems = filterNot(SiteNotification::viewed)
        .toNotificationShadeItems()
        .take(maxItems)
        .map(StoredNotificationShadeItem::fromShadeItem)
    return storedItems.takeIf(List<StoredNotificationShadeItem>::isNotEmpty)?.encodeAppJson()
}

internal fun decodeNotificationShadeItems(json: String?): List<NotificationShadeItem> {
    return json?.decodeAppJsonOrNull<List<StoredNotificationShadeItem>>()
        .orEmpty()
        .map(StoredNotificationShadeItem::toShadeItem)
}

@Serializable
private data class StoredNotificationShadeItem(
    val id: Long,
    val title: String,
    val text: String,
    val dateSeconds: Long,
    val categoryKey: String? = null,
) {
    fun toShadeItem() = NotificationShadeItem(
        id, title, text, dateSeconds,
        categoryKey?.let { key ->
            ProfileNotificationCategory.entries.firstOrNull { it.key == key } ?: ProfileNotificationCategory.Other
        },
    )

    companion object {
        fun fromShadeItem(item: NotificationShadeItem) = StoredNotificationShadeItem(
            id = item.id,
            title = item.title,
            text = item.text,
            dateSeconds = item.dateSeconds,
            categoryKey = item.category?.key,
        )
    }
}

internal data class NotificationShadeSnapshot(val count: Int, val items: List<NotificationShadeItem>)

internal fun notificationShadeSnapshot(
    unreadCount: Int,
    items: List<NotificationShadeItem>,
    disabled: Set<ProfileNotificationCategory>,
): NotificationShadeSnapshot {
    val count = unreadCount.coerceAtLeast(0)
    if (disabled.isEmpty()) return NotificationShadeSnapshot(count, items)
    // Older cached entries have no kind. Wait for a fresh sync instead of showing a muted item.
    val visible = items.filter { it.category != null && it.category !in disabled }
    return NotificationShadeSnapshot(minOf(count, visible.size), visible)
}

// NotificationUpdateGate
internal class NotificationUpdateGate(
    private val minIntervalMs: Long,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private var lastPostedAtMs: Long? = null

    fun shouldPost(force: Boolean = false): Boolean = synchronized(lock) {
        val now = clockMs()
        val last = lastPostedAtMs
        if (!isPostDue(force, now, last)) return@synchronized false
        lastPostedAtMs = now
        true
    }

    fun reset() = synchronized(lock) {
        lastPostedAtMs = null
    }

    private fun isPostDue(force: Boolean, now: Long, last: Long?): Boolean {
        if (force || last == null) return true
        if (now < last) return true
        return now - last >= minIntervalMs
    }
}

internal fun ProfileNotificationUpdate.cancelledNotificationIds(notifications: List<SiteNotification>): List<Long> =
    when (this) {
        ProfileNotificationUpdate.Complete, ProfileNotificationUpdate.Partial -> emptyList()
        is ProfileNotificationUpdate.Delete -> ids.toList()
        is ProfileNotificationUpdate.MarkRead -> listOf(id)
        ProfileNotificationUpdate.MarkAllRead -> notifications.map(SiteNotification::id)
    }

internal class AndroidProfileNotificationRuntime(
    context: Context,
    private val authStorage: AuthStorage = AuthStorage(context.applicationContext),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ProfileNotificationRuntime {
    private val appContext = context.applicationContext
    private val inbox by lazy { ProfileNotificationCache(appContext, authStorage) }

    override suspend fun synchronize(
        profileId: Long,
        notifications: List<SiteNotification>,
        update: ProfileNotificationUpdate,
        unread: Int?,
    ) = withContext(ioDispatcher) {
        try {
            inbox.save(profileId, notifications, update)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Cache eviction or a temporarily unavailable Keystore must not undo a server edit.
        }
        synchronizeNow(profileId, notifications, unread, update.cancelledNotificationIds(notifications))
    }

    internal fun synchronizeNow(
        profileId: Long,
        notifications: List<SiteNotification>,
        unread: Int?,
        cancelledNotificationIds: List<Long> = emptyList(),
    ) {
        val unreadNotifications = notifications.filterNot(SiteNotification::viewed)
        val total = unread ?: unreadNotifications.size
        authStorage.updateUnreadNotifications(profileId, total) {
            cancelledNotificationIds.distinct().forEach { notificationId ->
                SubscriptionNotificationBadge.cancelNotification(appContext, notificationId)
            }
            SubscriptionNotificationBadge.updateFromInbox(appContext, unreadNotifications, total)
        }
    }

}

internal object SubscriptionNotificationBadge {
    private const val BADGE_NOTIFICATION_ID = 28042
    private const val MAX_INBOX_LINES = 5

    fun update(context: Context, unreadCount: Int) {
        val appContext = context.applicationContext
        if (unreadCount <= 0) {
            SubscriptionNotificationStore(appContext).clearUnreadShadeItems()
            appContext.getSystemService(NotificationManager::class.java).cancel(BADGE_NOTIFICATION_ID)
            return
        }
        update(
            context = appContext,
            unreadCount = unreadCount,
            shadeItems = SubscriptionNotificationStore(appContext).unreadShadeItems(),
        )
    }

    fun updateFromInbox(context: Context, unreadNotifications: List<SiteNotification>, total: Int) {
        val appContext = context.applicationContext
        val unread = unreadNotifications.filterNot(SiteNotification::viewed)
        val store = SubscriptionNotificationStore(appContext)
        if (unread.isEmpty()) store.clearUnreadShadeItems() else store.saveUnreadShadeItems(unread)
        update(
            context = appContext,
            unreadCount = total,
            shadeItems = unread.toNotificationShadeItems(),
        )
    }

    private fun update(
        context: Context,
        unreadCount: Int,
        shadeItems: List<NotificationShadeItem>,
    ) {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(NotificationManager::class.java)
        val profileId = AuthStorage(appContext).readProfile()?.id ?: 0L
        val store = SubscriptionNotificationStore(appContext, profileId)
        val (count, visible) = notificationShadeSnapshot(unreadCount, shadeItems, store.disabledCategories())
        val settings = AppSettingsStorage(appContext).read()
        val hasUnreadForProfile = count > 0 && profileId > 0L
        if (!hasUnreadForProfile || !appContext.canPostNotifications() || !settings.notificationsEnabled) {
            manager.cancel(BADGE_NOTIFICATION_ID)
            return
        }

        val notificationIds = visible.map(NotificationShadeItem::id).toLongArray()
        if (store.areUnreadShadeItemsDismissed(profileId, notificationIds)) {
            manager.cancel(BADGE_NOTIFICATION_ID)
            return
        }

        SubscriptionNotificationChannels.create(appContext, settings.uiLanguage)
        val localized = appContext.localizedConfigurationContext(settings.uiLanguage)
        val countText = localized.resources.getQuantityString(
            R.plurals.notification_unread_count,
            count,
            count,
        )
        val fallbackTitle = localized.getString(R.string.notification_unread_title)
        val content = notificationShadeContent(
            unreadCount = count,
            shadeItems = visible,
            fallbackTitle = fallbackTitle,
            countText = countText,
        )
        val inboxStyle = NotificationCompat.InboxStyle()
            .setBigContentTitle(countText)
            .setSummaryText(countText)
        content.inboxLines.forEach(inboxStyle::addLine)
        val notificationBuilder = NotificationCompat.Builder(appContext, SubscriptionNotificationChannels.BADGE_CHANNEL_ID)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSmallIcon(R.drawable.ic_notification_yummydroid)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setStyle(inboxStyle)
            .setContentIntent(profileNotificationsPendingIntent(appContext))
            .setOngoing(false)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setLocalOnly(true)
            .setNumber(count)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
        profileNotificationDismissPendingIntent(appContext, profileId, notificationIds)
            ?.let { deleteIntent -> notificationBuilder.setDeleteIntent(deleteIntent) }
        val notification = notificationBuilder.build()
        manager.notify(BADGE_NOTIFICATION_ID, notification)
    }

    fun clear(context: Context) {
        context.applicationContext
            .getSystemService(NotificationManager::class.java)
            .cancel(BADGE_NOTIFICATION_ID)
    }

    fun cancelNotification(context: Context, notificationId: Long) {
        context.applicationContext
            .getSystemService(NotificationManager::class.java)
            .cancel(notificationId.notificationId())
    }

    private fun profileNotificationsPendingIntent(context: Context): PendingIntent {
        return PendingIntent.getActivity(
            context,
            BADGE_NOTIFICATION_ID,
            profileNotificationsIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun profileNotificationDismissPendingIntent(
        context: Context,
        profileId: Long,
        notificationIds: LongArray,
    ): PendingIntent? {
        if (profileId <= 0L || notificationIds.isEmpty()) return null
        val intent = Intent(context, SubscriptionNotificationDismissReceiver::class.java)
            .setAction(SubscriptionNotificationDismissReceiver.ACTION_DISMISS_PROFILE_NOTIFICATIONS)
            .putExtra(SubscriptionNotificationDismissReceiver.EXTRA_PROFILE_ID, profileId)
            .putExtra(SubscriptionNotificationDismissReceiver.EXTRA_NOTIFICATION_IDS, notificationIds)
        return PendingIntent.getBroadcast(
            context,
            BADGE_NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    internal fun notificationShadeContent(
        unreadCount: Int,
        shadeItems: List<NotificationShadeItem>,
        fallbackTitle: String,
        countText: String,
    ): NotificationShadeContent {
        val titles = shadeItems.notificationShadeTitles(fallbackTitle).take(MAX_INBOX_LINES)
        val title = titles.firstOrNull() ?: fallbackTitle
        val text = when {
            titles.size >= 2 -> titles[1]
            unreadCount > 1 -> countText
            else -> shadeItems.firstOrNull()?.text?.takeIf(String::isNotBlank) ?: countText
        }
        return NotificationShadeContent(
            title = title,
            text = text,
            inboxLines = titles.ifEmpty { listOf(countText) },
        )
    }

    internal fun List<NotificationShadeItem>.notificationShadeTitles(fallbackTitle: String): List<String> {
        return sortedByDescending(NotificationShadeItem::dateSeconds)
            .map { item -> item.title.ifBlank { item.text }.ifBlank { fallbackTitle } }
            .distinct()
    }

    private fun Long.notificationId(): Int {
        return (this % Int.MAX_VALUE).toInt().coerceAtLeast(1)
    }
}

internal data class NotificationShadeContent(
    val title: String,
    val text: String,
    val inboxLines: List<String>,
)

internal fun profileNotificationsIntent(context: Context): Intent {
    return Intent(context, MainActivity::class.java)
        .setAction(ACTION_OPEN_PROFILE_NOTIFICATIONS)
        .putExtra(EXTRA_OPEN_PROFILE_NOTIFICATIONS, true)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
}

internal fun Intent.requestsProfileNotifications(): Boolean {
    return requestsProfileNotifications(
        action = action,
        openExtra = getBooleanExtra(EXTRA_OPEN_PROFILE_NOTIFICATIONS, false),
    )
}

internal fun requestsProfileNotifications(action: String?, openExtra: Boolean): Boolean {
    return action == ACTION_OPEN_PROFILE_NOTIFICATIONS || openExtra
}

internal const val ACTION_OPEN_PROFILE_NOTIFICATIONS =
    "me.yummydroid.app.action.OPEN_PROFILE_NOTIFICATIONS"
internal const val EXTRA_OPEN_PROFILE_NOTIFICATIONS = "open_profile_notifications"

internal object SubscriptionNotificationChannels {
    const val EPISODE_CHANNEL_ID = "anime_episode_notifications"
    const val BADGE_CHANNEL_ID = "profile_notification_badge"

    fun create(context: Context, language: ContentLanguage = AppSettingsStorage(context).read().uiLanguage) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.applicationContext.getSystemService(NotificationManager::class.java)
        val localized = context.localizedConfigurationContext(language)
        manager.createNotificationChannel(
            NotificationChannel(
                EPISODE_CHANNEL_ID,
                localized.getString(R.string.notification_episode_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = localized.getString(R.string.notification_episode_channel_description)
                setShowBadge(true)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                BADGE_CHANNEL_ID,
                localized.getString(R.string.notification_badge_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = localized.getString(R.string.notification_badge_channel_description)
                setShowBadge(true)
            },
        )
    }
}

internal fun Context.canPostNotifications(): Boolean {
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

// ProfileNotificationState
internal fun AuthUiState.withUnreadNotifications(count: Int): AuthUiState {
    val currentProfile = profile ?: return this
    return copy(profile = currentProfile.copy(unreadNotifications = count.coerceAtLeast(0)))
}

internal fun LoadState<List<SiteNotification>>.inboxSnapshot(
    paging: PagingUiState,
    unread: Int?,
) = NotificationInboxSnapshot(
    rows = readyDataOrNull().orEmpty(),
    unread = unread,
    loading = this == LoadState.Loading || paging.retainedRefresh && !paging.retryRefresh,
    error = (this as? LoadState.Error)?.message ?: paging.error.takeIf { paging.retryRefresh },
    paging = if (paging.retainedRefresh) paging.copy(retainedRefresh = false, error = null) else paging,
)

private fun YummyDroidUiState.inbox() =
    profileNotifications.inboxSnapshot(profileNotificationPaging, auth.profile?.unreadNotifications)

private fun YummyDroidUiState.withInbox(snapshot: NotificationInboxSnapshot): YummyDroidUiState {
    val retained = snapshot.rows.isNotEmpty() || snapshot.paging.canLoadMore
    val error = snapshot.error
    return copy(
        profileNotifications = when {
            retained -> LoadState.Ready(snapshot.rows)
            snapshot.loading -> LoadState.Loading
            error != null -> LoadState.Error(error)
            else -> LoadState.Ready(snapshot.rows)
        },
        profileNotificationPaging = if (retained && (snapshot.loading || error != null)) {
            snapshot.paging.copy(retainedRefresh = true, error = error)
        } else snapshot.paging,
        auth = snapshot.unread?.let(auth::withUnreadNotifications) ?: auth,
    )
}

internal fun YummyDroidUiState.withProfileNotificationRead(notificationId: Long): YummyDroidUiState =
    withInbox(inbox().read(notificationId))

internal fun YummyDroidUiState.withAllProfileNotificationsRead(): YummyDroidUiState =
    withInbox(inbox().readAll())

internal fun YummyDroidUiState.withoutProfileNotification(notification: SiteNotification): YummyDroidUiState =
    withInbox(inbox().deleted(setOf(notification.id)))

internal class ProfileNotificationStateRuntime(
    private val scope: CoroutineScope,
    coordinator: ProfileNotificationCoordinator,
    private val currentState: () -> YummyDroidUiState,
    private val updateState: ((YummyDroidUiState) -> YummyDroidUiState) -> Unit,
    requestCaptchaRetry: (Throwable, suspend () -> Unit) -> Boolean,
    showErrorNotice: (String) -> Unit,
) {
    private val inbox = NotificationInboxController(
        coordinator = coordinator,
        activeViewer = ::activeViewer,
        current = { currentState().inbox() },
        publish = { next -> updateState { it.withInbox(next) } },
        loadError = { failure, _ -> failure.userMessage() },
        onFailure = { request, failure, retry ->
            val pending = retry != null && requestCaptchaRetry(failure) { retry() }
            if (!pending && request != NotificationInboxCommand.Refresh && request != NotificationInboxCommand.Append) {
                showErrorNotice(failure.userMessage())
            }
        },
    )

    private fun activeViewer(): Long? = currentState().let { state ->
        state.auth.profile?.id?.takeIf { it > 0 && !state.forcedOfflineMode }
    }

    fun refresh() {
        if (activeViewer() == null) {
            cancel()
            updateState { it.copy(
                profileNotifications = LoadState.Ready(emptyList()),
                profileNotificationPaging = PagingUiState(canLoadMore = false),
            ) }
            return
        }
        inbox.submit(scope, NotificationInboxCommand.Refresh)
    }

    fun loadMore() = inbox.submit(scope, NotificationInboxCommand.Append)
    fun cancel() = inbox.cancel()

    fun markRead(notification: SiteNotification) =
        inbox.submit(scope, NotificationInboxCommand.Read(notification.id))

    fun markAllRead() = inbox.submit(scope, NotificationInboxCommand.ReadAll)

    fun delete(notification: SiteNotification) =
        inbox.submit(scope, NotificationInboxCommand.Delete(setOf(notification.id)))

    fun deleteSelected(profileId: Long, ids: Set<Long>, onRemaining: (Set<Long>) -> Unit) {
        if (activeViewer() == profileId) inbox.submit(scope, NotificationInboxCommand.Delete(ids, onRemaining))
    }
}
