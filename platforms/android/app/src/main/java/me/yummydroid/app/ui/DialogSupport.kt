package me.yummydroid.app.ui

import me.yummydroid.app.contentContext

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import me.yummydroid.app.R
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.UpdateDownloadService
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppUpdateInfo

internal enum class AppModalInputOwner {
    ProfileDialog,
    SettingsDialog,
}

internal class YummyDroidAppDialogRuntime(
    val context: Context,
    val actions: YummyDroidAppActions,
    val openProfileNotificationsRequest: Long,
    val loginDialogOpen: Boolean,
    val profileDialogOpen: Boolean,
    val hasSubscriptionReturn: Boolean,
    val profileEntry: ProfileArea? = null,
    val onOpenSubscribedAnime: (Long) -> Unit,
    val settingsDialogOpen: Boolean,
    val pendingUpdate: AppUpdateInfo?,
    val onLoginDialogOpenChange: (Boolean) -> Unit,
    val onProfileDialogOpenChange: (Boolean) -> Unit,
    val onSettingsDialogOpenChange: (Boolean) -> Unit,
    val onAutoUpdatePromptDismissed: () -> Unit,
    val profileVisit: String = "",
)

@Composable
internal fun YummyDroidAppDialogHost(
    state: YummyDroidUiState,
    runtime: YummyDroidAppDialogRuntime,
) {
    AppLoginDialog(state, runtime)
    AppProfileDialog(state, runtime)
    AppSettingsDialog(state, runtime)
}

@Composable
private fun AppLoginDialog(
    state: YummyDroidUiState,
    runtime: YummyDroidAppDialogRuntime,
) {
    if (!runtime.loginDialogOpen) return
    AndroidLoginDialog(state, runtime.actions, onDismiss = { runtime.onLoginDialogOpenChange(false) })
}

@Composable
internal fun AndroidLoginDialog(
    state: YummyDroidUiState,
    actions: YummyDroidAppActions,
    onDismiss: () -> Unit,
    onPhoneLogin: ((Boolean) -> Unit)? = null,
) {
    // A remote Back command or a new intent can close the modal without calling LoginDialog.onDismiss.
    DisposableEffect(Unit) {
        onDispose { actions.onCancelLogin() }
    }
    val originalSession = rememberSaveable { state.contentSessionRevision }
    val originalViewer = rememberSaveable { state.auth.profile?.id ?: 0L }
    LoginDialog(
        auth = if (originalViewer != 0L && originalSession == state.contentSessionRevision &&
            state.auth.profile?.id == originalViewer
        ) state.auth.copy(profile = null) else state.auth,
        siteBaseUrl = state.siteBaseUrl,
        onLogin = actions.onLogin,
        onPasskeyLogin = actions.onPasskeyLogin.takeUnless { state.forcedOfflineMode },
        onDismiss = onDismiss,
        onPhoneLogin = onPhoneLogin,
    )
}

@Composable
private fun AppProfileDialog(
    state: YummyDroidUiState,
    runtime: YummyDroidAppDialogRuntime,
) {
    val profileKey = state.auth.profile?.id ?: 0L
    val savedState = androidx.compose.runtime.key(profileKey) { rememberSaveableStateHolder() }
    val stack = LocalCatalogNavigation.current?.stack
    val current = runtime.profileVisit.takeIf { runtime.profileDialogOpen || runtime.hasSubscriptionReturn }
    var kept by rememberSaveable(profileKey) { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(stack, current, profileKey) {
        val live = stack.orEmpty().mapNotNullTo(arrayListOf()) { it.sourceVisit }
        if (current != null) live.add(current)
        kept.filterNot { it in live }.forEach { savedState.removeState(it) }
        kept = live
    }
    if (!runtime.profileDialogOpen) return
    savedState.SaveableStateProvider(runtime.profileVisit) {
        if (state.forcedOfflineMode) {
            OfflineProfileDialog(state, runtime)
        } else {
            YummyIdBrowserReturn(state.contentSessionRevision, runtime.actions.onYummyIdReturn) {
                OnlineProfileDialog(state, runtime)
            }
        }
    }
}

internal val LocalYummyIdBrowserOpened = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
internal fun YummyIdBrowserReturn(revision: Long, verify: () -> Unit, content: @Composable () -> Unit) {
    // The browser owns its cookies. Returning to the app only rechecks the original API session.
    var pending by rememberSaveable { mutableStateOf<Long?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val expected = pending
        pending = null
        if (expected == revision) verify()
    }
    val opened = remember(revision) { { pending = revision } }
    CompositionLocalProvider(LocalYummyIdBrowserOpened provides opened, content = content)
}

@Composable
private fun OnlineProfileDialog(
    state: YummyDroidUiState,
    runtime: YummyDroidAppDialogRuntime,
) {
    val actions = runtime.actions
    val menuReturn = LocalSiteMenuReturn.current
    val viewer = state.auth.profile?.id
    val entry = runtime.profileEntry
    val navigation = rememberAccountVisit(
        viewer, entry?.takeIf { it.availableFor(viewer) }?.accountPage(viewer),
        if (entry == null) CatalogOrigin.Profile else CatalogOrigin.Menu,
    ) {
        if (entry != null) {
            runtime.onProfileDialogOpenChange(false)
            menuReturn?.value = entry.siteEntry
        }
    }
    ProfileDialog(
        navigation = navigation,
        state = ProfileDialogState(
            auth = state.auth,
            siteBaseUrl = state.siteBaseUrl,
            subscriptions = state.globalSubscriptions,
            notifications = state.profileNotifications,
            notificationPaging = state.profileNotificationPaging,
            openNotificationsRequest = runtime.openProfileNotificationsRequest,
        ),
        callbacks = ProfileDialogCallbacks(
            onOpenAnime = runtime.onOpenSubscribedAnime,
            onOpenAnimeTarget = { target ->
                runtime.onProfileDialogOpenChange(false)
                actions.onOpenAnimeTarget(target)
            },
            onUnsubscribeVideoSubscription = actions.onUnsubscribeVideoSubscription,
            onRefreshVideoSubscriptions = actions.onRefreshVideoSubscriptions,
            onRefreshProfileNotifications = actions.onRefreshProfileNotifications,
            onLoadMoreProfileNotifications = actions.onLoadMoreProfileNotifications,
            onMarkProfileNotificationRead = actions.onMarkProfileNotificationRead,
            onMarkAllProfileNotificationsRead = actions.onMarkAllProfileNotificationsRead,
            onDeleteProfileNotification = actions.onDeleteProfileNotification,
            onOpenNotificationsRequestConsumed = actions.onProfileNotificationsRequestConsumed,
            onLogout = {
                runtime.onProfileDialogOpenChange(false)
                actions.onLogout()
            },
            onRegisterModalInputActionHandler = rememberModalInputRegistration(AppModalInputOwner.ProfileDialog),
            onDismiss = { runtime.onProfileDialogOpenChange(false) },
        ),
    ) { visit, page, visible, dismiss ->
        CompositionLocalProvider(LocalOpenCommunityAnime provides runtime.onOpenSubscribedAnime) {
            AndroidProfilePage(page, visit, visible, state, actions, runtime.onOpenSubscribedAnime, dismiss)
        }
    }
}

@Composable
private fun AppSettingsDialog(
    state: YummyDroidUiState,
    runtime: YummyDroidAppDialogRuntime,
) {
    if (!runtime.settingsDialogOpen) return
    val actions = runtime.actions
    val owner = state.contentContext()
    SettingsDialog(
        siteBaseUrl = state.siteBaseUrl,
        history = SettingsMenu.History(
            signedIn = owner.profileId != null,
            mode = state.historyMode,
            onChange = { actions.onHistoryModeChange(owner, it) },
            onClear = { actions.onClearHistory(owner) },
        ),
        settings = state.settings,
        offlineEntries = state.offlineEntries,
        appContentCacheSizeBytes = state.appContentCacheSizeBytes,
        updateState = state.updateState,
        onSettingsChange = actions.onSettingsChange,
        onClearAppContentCache = actions.onClearAppContentCache,
        onCheckForUpdates = actions.onCheckForUpdates.takeUnless { state.forcedOfflineMode },
        onCloseUpdateCheck = actions.onCloseUpdateCheck,
        onRegisterModalInputActionHandler = rememberModalInputRegistration(AppModalInputOwner.SettingsDialog),
        onDismiss = { runtime.onSettingsDialogOpenChange(false) },
    )
}

@Composable
internal fun AppUpdateDialog(runtime: YummyDroidAppDialogRuntime) {
    val pendingUpdate = runtime.pendingUpdate ?: return
    AndroidUpdateCheckDialog(
        context = runtime.context,
        updateState = UpdateCheck.Available(pendingUpdate, automatic = true),
        onDismiss = runtime.onAutoUpdatePromptDismissed,
    )
}

@Composable
internal fun AndroidUpdateCheckDialog(
    context: Context,
    updateState: UpdateCheck,
    onRetry: (() -> Unit)? = null,
    onCloseManual: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    var failed by remember(updateState) { mutableStateOf(false) }
    UpdateCheckDialog(
        updateState = updateState,
        onCloseManual = onCloseManual,
        formatNotes = String::releaseNotesDisplayText,
        installation = if (failed) UpdateInstallation.Failed(uiText(R.string.ui_update_download_failed)) else null,
        onInstallUpdate = { info ->
            val started = try {
                UpdateDownloadService.start(context, info)
                true
            } catch (_: IllegalStateException) {
                false
            } catch (_: SecurityException) {
                false
            }
            if (started) onDismiss() else failed = true
        },
        onRetry = onRetry,
        onDismiss = onDismiss,
    )
}
