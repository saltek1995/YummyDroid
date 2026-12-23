package me.yummydroid.app.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material3.Badge
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.AnimeOpenTarget
import me.yummydroid.app.animeTargetForOpen
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

// ProfileChildDialogs
@Composable
internal fun ProfileChildDialogs(
    profileAvailable: Boolean,
    subscriptionsOpen: Boolean,
    notificationsOpen: Boolean,
    subscriptionsState: LoadState<List<VideoSubscription>>,
    notificationsState: LoadState<List<SiteNotification>>,
    context: Context,
    openSiteError: String,
    onOpenAnime: (Long) -> Unit,
    onOpenAnimeTarget: (AnimeOpenTarget) -> Unit,
    onUnsubscribe: (VideoSubscription) -> Unit,
    onRefreshSubscriptions: () -> Unit,
    onMarkNotificationRead: (SiteNotification) -> Unit,
    onMarkAllNotificationsRead: () -> Unit,
    onDeleteNotification: (SiteNotification) -> Unit,
    onRefreshNotifications: () -> Unit,
    onCloseSubscriptions: () -> Unit,
    onCloseNotifications: () -> Unit,
    onDismissProfile: () -> Unit,
) {
    if (subscriptionsOpen && profileAvailable) {
        ProfileSubscriptionsDialog(
            subscriptionsState = subscriptionsState,
            onOpenAnime = onOpenAnime,
            onUnsubscribe = onUnsubscribe,
            onRefresh = onRefreshSubscriptions,
            onDismiss = onCloseSubscriptions,
        )
    }
    if (notificationsOpen && profileAvailable) {
        ProfileNotificationsDialog(
            notificationsState = notificationsState,
            onOpenNotification = { notification ->
                onMarkNotificationRead(notification)
                val animeTarget = notification.animeTargetForOpen()
                if (animeTarget != null) {
                    onCloseNotifications()
                    onDismissProfile()
                    onOpenAnimeTarget(animeTarget)
                } else if (notification.clickUrl.isNotBlank()) {
                    openExternalUrl(context, notification.clickUrl, openSiteError)
                }
            },
            onMarkRead = onMarkNotificationRead,
            onMarkAllRead = onMarkAllNotificationsRead,
            onDelete = onDeleteNotification,
            onRefresh = onRefreshNotifications,
            onDismiss = onCloseNotifications,
        )
    }
}

internal fun openExternalUrl(
    context: Context,
    url: String,
    errorMessage: String,
) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    }.onFailure {
        Toast.makeText(context, errorMessage, Toast.LENGTH_SHORT).show()
    }
}

// ProfileDialog
internal enum class ProfileChildDialog {
    Subscriptions,
    Notifications,
}

internal fun profileChildDialogForBack(
    subscriptionsOpen: Boolean,
    notificationsOpen: Boolean,
): ProfileChildDialog? = when {
    notificationsOpen -> ProfileChildDialog.Notifications
    subscriptionsOpen -> ProfileChildDialog.Subscriptions
    else -> null
}

internal data class ProfileDialogState(
    val auth: AuthUiState,
    val siteBaseUrl: String,
    val subscriptions: LoadState<List<VideoSubscription>>,
    val notifications: LoadState<List<SiteNotification>>,
    val openNotificationsRequest: Long = 0L,
)

internal data class ProfileDialogCallbacks(
    val onOpenLogin: () -> Unit,
    val onOpenLibrary: () -> Unit,
    val onOpenAnime: (Long) -> Unit,
    val onOpenAnimeTarget: (AnimeOpenTarget) -> Unit,
    val onUnsubscribeVideoSubscription: (VideoSubscription) -> Unit,
    val onRefreshVideoSubscriptions: () -> Unit,
    val onRefreshProfileNotifications: () -> Unit,
    val onMarkProfileNotificationRead: (SiteNotification) -> Unit,
    val onMarkAllProfileNotificationsRead: () -> Unit,
    val onDeleteProfileNotification: (SiteNotification) -> Unit,
    val onOpenNotificationsRequestConsumed: () -> Unit = {},
    val onLogout: () -> Unit,
    val onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    val onDismiss: () -> Unit,
)

@Composable
internal fun ProfileDialog(
    state: ProfileDialogState,
    callbacks: ProfileDialogCallbacks,
) {
    val profile = state.auth.profile
    val context = LocalContext.current
    val openSiteError = uiText(UiStringKey.CouldNotOpenTheSite)
    var subscriptionsDialogOpen by rememberSaveable { mutableStateOf(false) }
    var notificationsDialogOpen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.openNotificationsRequest, profile?.id) {
        if (state.openNotificationsRequest > 0L && profile != null) {
            callbacks.onRefreshProfileNotifications()
            subscriptionsDialogOpen = false
            notificationsDialogOpen = true
            callbacks.onOpenNotificationsRequestConsumed()
        }
    }
    ProfileModalInputEffect(
        subscriptionsOpen = subscriptionsDialogOpen,
        notificationsOpen = notificationsDialogOpen,
        onCloseSubscriptions = { subscriptionsDialogOpen = false },
        onCloseNotifications = { notificationsDialogOpen = false },
        onRegisterModalInputActionHandler = callbacks.onRegisterModalInputActionHandler,
    )

    ProfileRootDialogHost(
        state = state,
        callbacks = callbacks,
        profile = profile,
        context = context,
        openSiteError = openSiteError,
        onOpenSubscriptions = {
            callbacks.onRefreshVideoSubscriptions()
            notificationsDialogOpen = false
            subscriptionsDialogOpen = true
        },
        onOpenNotifications = {
            callbacks.onRefreshProfileNotifications()
            subscriptionsDialogOpen = false
            notificationsDialogOpen = true
        },
    )
    ProfileChildDialogs(
        profileAvailable = profile != null,
        subscriptionsOpen = subscriptionsDialogOpen,
        notificationsOpen = notificationsDialogOpen,
        subscriptionsState = state.subscriptions,
        notificationsState = state.notifications,
        context = context,
        openSiteError = openSiteError,
        onOpenAnime = callbacks.onOpenAnime,
        onOpenAnimeTarget = callbacks.onOpenAnimeTarget,
        onUnsubscribe = callbacks.onUnsubscribeVideoSubscription,
        onRefreshSubscriptions = callbacks.onRefreshVideoSubscriptions,
        onMarkNotificationRead = callbacks.onMarkProfileNotificationRead,
        onMarkAllNotificationsRead = callbacks.onMarkAllProfileNotificationsRead,
        onDeleteNotification = callbacks.onDeleteProfileNotification,
        onRefreshNotifications = callbacks.onRefreshProfileNotifications,
        onCloseSubscriptions = { subscriptionsDialogOpen = false },
        onCloseNotifications = { notificationsDialogOpen = false },
        onDismissProfile = callbacks.onDismiss,
    )
}

@Composable
private fun ProfileRootDialogHost(
    state: ProfileDialogState,
    callbacks: ProfileDialogCallbacks,
    profile: UserProfile?,
    context: Context,
    openSiteError: String,
    onOpenSubscriptions: () -> Unit,
    onOpenNotifications: () -> Unit,
) {
    ProfileRootDialog(
        auth = state.auth,
        onOpenLogin = callbacks.onOpenLogin,
        onOpenLibrary = callbacks.onOpenLibrary,
        onOpenSubscriptions = onOpenSubscriptions,
        onOpenNotifications = onOpenNotifications,
        onOpenSite = {
            profile?.let { currentProfile ->
                openExternalUrl(
                    context = context,
                    url = currentProfile.siteProfileUrl(state.siteBaseUrl),
                    errorMessage = openSiteError,
                )
            }
        },
        onLogout = callbacks.onLogout,
        onDismiss = callbacks.onDismiss,
    )
}

@Composable
private fun ProfileModalInputEffect(
    subscriptionsOpen: Boolean,
    notificationsOpen: Boolean,
    onCloseSubscriptions: () -> Unit,
    onCloseNotifications: () -> Unit,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
) {
    val inputActionHandler by rememberUpdatedState { action: InputAction ->
        if (action != InputAction.Back) {
            false
        } else {
            when (profileChildDialogForBack(subscriptionsOpen, notificationsOpen)) {
                ProfileChildDialog.Subscriptions -> {
                    onCloseSubscriptions()
                    true
                }
                ProfileChildDialog.Notifications -> {
                    onCloseNotifications()
                    true
                }
                null -> false
            }
        }
    }
    DisposableEffect(subscriptionsOpen, notificationsOpen, onRegisterModalInputActionHandler) {
        if (subscriptionsOpen || notificationsOpen) {
            onRegisterModalInputActionHandler { action -> inputActionHandler(action) }
        } else {
            onRegisterModalInputActionHandler(null)
        }
        onDispose { onRegisterModalInputActionHandler(null) }
    }
}

@Composable
private fun ProfileRootDialog(
    auth: AuthUiState,
    onOpenLogin: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenSubscriptions: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenSite: () -> Unit,
    onLogout: () -> Unit,
    onDismiss: () -> Unit,
) {
    val profile = auth.profile
    ShelfDialog(
        icon = Icons.Default.AccountCircle,
        maxPanelWidth = 400.dp,
        onDismissRequest = onDismiss,
        scrollBody = true,
        title = { Text(if (profile == null) uiText(UiStringKey.Account) else uiText(UiStringKey.ProfileEb0b9b)) },
        text = {
            Column {
                if (profile == null) {
                    Text(uiText(UiStringKey.YouAreNotSignedIn))
                    auth.error?.let { InlineErrorMessage(message = it, modifier = Modifier.padding(top = YummySpacing.sm)) }
                    return@Column
                }
                ProfileSummary(profile)
                if (profile.banned) {
                    InlineErrorMessage(
                        message = uiText(UiStringKey.TheAccountIsBlockedOnTheSite),
                        modifier = Modifier.padding(top = YummySpacing.sm),
                    )
                }
                ProfileDivider()
                ProfileAction(Icons.Default.Bookmarks, uiText(UiStringKey.Library), onOpenLibrary)
                ProfileAction(Icons.Default.Subscriptions, uiText(UiStringKey.Subscriptions), onOpenSubscriptions)
                ProfileAction(
                    Icons.Default.Notifications, uiText(UiStringKey.Notifications), onOpenNotifications,
                    badge = profile.unreadNotifications.notificationBadgeText(),
                )
                ProfileAction(Icons.AutoMirrored.Filled.OpenInNew, uiText(UiStringKey.Profile), onOpenSite)
                if (profile.about.isNotBlank()) {
                    ProfileDivider()
                    ProfileProperty(label = uiText(UiStringKey.About312416), value = profile.about)
                }
                ProfileDivider()
                ProfileAction(Icons.AutoMirrored.Filled.Logout, uiText(UiStringKey.SignOut), onLogout)
            }
        },
        confirmButton = if (profile != null) null else ({
            DialogActionRow {
                DialogActionButton(text = uiText(UiStringKey.Close), onClick = onDismiss)
                DialogActionButton(text = uiText(UiStringKey.SignIn), primary = true, onClick = onOpenLogin)
            }
        }),
    )
}

@Composable
private fun ProfileDivider() {
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
}

@Composable
private fun ProfileAction(icon: ImageVector, label: String, onClick: () -> Unit, badge: String? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = YummySizes.actionSize)
            .dpadClickable(YummyRadii.actionShape, onClick)
            .padding(YummySpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(21.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (badge != null) Badge { Text(badge) }
    }
}

@Composable
internal fun ProfileProperty(
    label: String,
    value: String,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun ProfileSummary(profile: UserProfile) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (profile.avatarUrl.isBlank()) {
                Icon(
                    Icons.Default.AccountCircle,
                    contentDescription = null,
                    modifier = Modifier.size(44.dp),
                )
            } else {
                PosterImage(
                    url = profile.avatarUrl,
                    contentDescription = profile.nickname,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = profile.nickname.ifBlank { uiText(UiStringKey.User) },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "ID: ${profile.id}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
