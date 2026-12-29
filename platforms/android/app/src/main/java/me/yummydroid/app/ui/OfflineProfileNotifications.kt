package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.ProfileNotificationCategory
import me.yummydroid.app.SubscriptionNotificationStore
import me.yummydroid.app.data.CachedProfileNotifications
import me.yummydroid.app.data.ProfileNotificationCache

@Composable
internal fun OfflineProfileNotificationsDialog(profileId: Long, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val cache = remember(context) { ProfileNotificationCache(context) }
    val disabled = remember(context, profileId) {
        SubscriptionNotificationStore(context, profileId).disabledCategories()
    }
    OfflineNotificationInbox(profileId, disabled, cache::read, onDismiss)
}

@Composable
internal fun OfflineNotificationInbox(
    profileId: Long,
    disabled: Set<ProfileNotificationCategory>,
    read: suspend (Long) -> CachedProfileNotifications?,
    onDismiss: () -> Unit,
) {
    SavedNotificationInbox(profileId, disabled, read, LocalAppNavigationController.current::scrollFocusedRegion, onDismiss)
}
