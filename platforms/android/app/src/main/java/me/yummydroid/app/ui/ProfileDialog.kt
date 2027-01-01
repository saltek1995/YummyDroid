package me.yummydroid.app.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.R
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.SubscriptionInboxState
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.AnimeOpenTarget
import me.yummydroid.app.isTelevisionDevice
import me.yummydroid.app.readyDataOrNull
import me.yummydroid.app.data.SiteNotification
import me.yummydroid.app.data.VideoSubscription
import me.yummydroid.app.ui.theme.YummySpacing

internal fun openExternalUrl(
    context: Context,
    url: String,
    errorMessage: String,
    excludeApp: Boolean = false,
): Boolean {
    return runCatching {
        val view = Intent(Intent.ACTION_VIEW, url.toUri())
        context.startActivity(if (excludeApp) me.yummydroid.app.externalSiteChooser(context, view) else view)
    }.onFailure {
        Toast.makeText(context, errorMessage, Toast.LENGTH_SHORT).show()
    }.isSuccess
}

internal data class ProfileDialogState(
    val auth: AuthUiState,
    val siteBaseUrl: String,
    val subscriptions: SubscriptionInboxState,
    val notifications: LoadState<List<SiteNotification>>,
    val openNotificationsRequest: Long = 0L,
    val notificationPaging: PagingUiState = PagingUiState(canLoadMore = false),
)

internal data class ProfileDialogCallbacks(
    val onOpenAnime: (Long) -> Unit,
    val onOpenAnimeTarget: (AnimeOpenTarget) -> Unit,
    val onUnsubscribeVideoSubscription: (VideoSubscription) -> Unit,
    val onRefreshVideoSubscriptions: () -> Unit,
    val onRefreshProfileNotifications: () -> Unit,
    val onLoadMoreProfileNotifications: () -> Unit = {},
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
    navigation: ClientAccountNavigation = rememberAccountVisit(state.auth.profile?.id),
    content: @Composable (ClientAccountNavigation, ClientAccountPage, Boolean, () -> Unit) -> Unit,
) = key(state.auth.profile?.id) {
    val profile = state.auth.profile
    val context = LocalContext.current
    val openSiteError = uiText(UiStringKey.CouldNotOpenTheSite)
    val scroll = rememberScrollState()
    val top = navigation.current
    var noticeId by rememberSaveable { mutableStateOf<Long?>(null) }
    val notice = noticeId?.let { id -> state.notifications.readyDataOrNull()?.firstOrNull { it.id == id } }
    fun closeNotice() {
        noticeId = null
        if (notice == null) navigation.dismiss(ClientAccountPage.Alerts)
    }
    fun open(page: ClientAccountPage) {
        when (page) {
            is ClientAccountPage.Subscriptions -> callbacks.onRefreshVideoSubscriptions()
            ClientAccountPage.Alerts -> {
                noticeId = null
                callbacks.onRefreshProfileNotifications()
            }
            else -> Unit
        }
        navigation.show(page)
    }
    LaunchedEffect(state.openNotificationsRequest, profile?.id) {
        if (state.openNotificationsRequest > 0L && profile != null) {
            open(ClientAccountPage.Alerts)
            callbacks.onOpenNotificationsRequestConsumed()
        }
    }
    val inboxOpen = ClientAccountPage.Alerts in navigation.pages
    ProfileBackHandler(navigation, top, inboxOpen, callbacks.onRegisterModalInputActionHandler, ::closeNotice)
    if (top == null || inboxOpen) ProfileRootDialog(
        auth = state.auth,
        scroll = scroll,
        navigation = navigation,
        onOpenPage = ::open,
        onOpenSite = {
            profile?.let { currentProfile ->
                openExternalUrl(context, currentProfile.siteProfileUrl(state.siteBaseUrl), openSiteError, excludeApp = true)
            }
        },
        onLogout = callbacks.onLogout,
        onDismiss = callbacks.onDismiss,
    )
    ProfilePageDialogs(
        state, callbacks, navigation, notice, ::closeNotice, { noticeId = it },
        openSite = { url, excludeApp -> openExternalUrl(context, url, openSiteError, excludeApp) },
        content = content,
    )
}

@Composable
private fun ProfileBackHandler(
    navigation: ClientAccountNavigation,
    top: ClientAccountPage?,
    inboxOpen: Boolean,
    register: (((InputAction) -> Boolean)?) -> Unit,
    closeNotice: () -> Unit,
) {
    val handlesBack = inboxOpen || top is ClientAccountPage.Subscriptions
    val back by rememberUpdatedState { action: InputAction ->
        when {
            action != InputAction.Back || navigation.current !== top -> false
            top === ClientAccountPage.Alerts -> {
                closeNotice()
                true
            }
            top != null && handlesBack -> {
                navigation.dismiss(top)
                true
            }
            else -> false
        }
    }
    DisposableEffect(top, inboxOpen, register) {
        if (handlesBack) {
            register { back(it) }
        } else register(null)
        onDispose { register(null) }
    }
}

@Composable
private fun ProfilePageDialogs(
    state: ProfileDialogState,
    callbacks: ProfileDialogCallbacks,
    navigation: ClientAccountNavigation,
    notice: SiteNotification?,
    closeNotice: () -> Unit,
    openNotice: (Long) -> Unit,
    openSite: (String, Boolean) -> Boolean,
    content: @Composable (ClientAccountNavigation, ClientAccountPage, Boolean, () -> Unit) -> Unit,
) {
    val profile = state.auth.profile
    ClientAccountDialogs(navigation, includeCatalogPages = true) { page, visible, dismiss ->
        when (page) {
            is ClientAccountPage.Subscriptions -> if (profile != null) ProfileSubscriptionsDialog(
                subscriptionsState = state.subscriptions,
                onOpenAnime = callbacks.onOpenAnime,
                onUnsubscribe = callbacks.onUnsubscribeVideoSubscription,
                onRefresh = callbacks.onRefreshVideoSubscriptions,
                onDismiss = dismiss,
            )
            ClientAccountPage.Alerts -> if (profile != null) {
                val pages = LocalCatalogNavigation.current?.takeUnless { it.owner == AppScreenKey.Player }
                val community = LocalCommunity.current?.takeIf { it.profile?.id == profile.id }
                ProfileNotificationsDialog(
                    profileId = profile.id,
                    notificationsState = state.notifications,
                    paging = state.notificationPaging,
                    onLoadMore = callbacks.onLoadMoreProfileNotifications,
                    onOpenNotification = { notification ->
                        callbacks.onMarkProfileNotificationRead(notification)
                        notification.openFromInbox(
                            viewerId = profile.id,
                            openAnime = { target ->
                                closeNotice()
                                callbacks.onDismiss()
                                callbacks.onOpenAnimeTarget(target)
                            },
                            openCollection = pages?.let { catalog ->
                                { id -> catalog.open(ClientCatalogRoute.collection(id), CatalogOrigin.Profile) }
                            },
                            openSite = openSite,
                            openDialog = openNotice,
                            navigation = navigation.takeIf { community != null },
                        )
                    },
                    onMarkRead = callbacks.onMarkProfileNotificationRead,
                    onMarkAllRead = callbacks.onMarkAllProfileNotificationsRead,
                    onDelete = callbacks.onDeleteProfileNotification,
                    onRefresh = callbacks.onRefreshProfileNotifications,
                    onDismiss = closeNotice,
                )
                if (notice != null) NotificationDetail(
                    notice, scrollKey = LocalAppNavigationController.current::scrollFocusedRegion, onDismiss = closeNotice,
                )
            }
            else -> content(navigation, page, visible, dismiss)
        }
    }
}

@Composable
private fun ProfileRootDialog(
    auth: AuthUiState,
    scroll: ScrollState,
    navigation: ClientAccountNavigation,
    onOpenPage: (ClientAccountPage) -> Unit,
    onOpenSite: () -> Unit,
    onLogout: () -> Unit,
    onDismiss: () -> Unit,
) {
    val profile = auth.profile
    val context = LocalContext.current
    val isTv = context.isTelevisionDevice()
    val openSiteError = uiText(UiStringKey.CouldNotOpenTheSite)
    val onBrowserOpened = LocalYummyIdBrowserOpened.current
    ClientProfileRoot(
        menu = ProfileMenuModel(profile, pairing = if (isTv) ProfilePairing.ShowCode else ProfilePairing.ScanCode),
        scroll = scroll,
        preferred = navigation.preferredProfileEntry.takeUnless { navigation.preferYummyId },
        onOpenPage = onOpenPage,
        error = auth.error.takeIf { profile == null },
        onOpenSite = onOpenSite,
        onYummyId = { url ->
            if (isTv) onOpenPage(ClientAccountPage.YummyId)
            else if (openExternalUrl(context, url, openSiteError)) onBrowserOpened()
        },
        preferYummyId = navigation.preferYummyId,
        accountNotice = { AccountEditNotice() },
        showError = { InlineErrorMessage(it, Modifier.padding(top = YummySpacing.sm)) },
        onLogout = onLogout,
        onDismiss = onDismiss,
    )
}

@Composable
internal fun OfflineProfileDialog(state: YummyDroidUiState, runtime: YummyDroidAppDialogRuntime) {
    val viewer = state.auth.profile
    val pages = LocalCatalogNavigation.current
    var section by rememberSaveable(viewer?.id) { mutableStateOf<ProfileMenuEntry?>(null) }
    val scroll = rememberScrollState()
    var returnSection by rememberSaveable(viewer?.id) { mutableStateOf<ProfileMenuEntry?>(null) }
    val back = { section = null }
    val signedIn = !state.auth.loading && viewer != null
    if (signedIn) when (section) {
        ProfileMenuEntry.Library -> {
            LibraryDialog(state = state, onOpenAnime = runtime.onOpenSubscribedAnime, onDismiss = back)
            return
        }
        ProfileMenuEntry.Notifications -> {
            OfflineProfileNotificationsDialog(viewer.id, back)
            return
        }
        else -> Unit
    }

    ShelfDialog(
        maxPanelWidth = 400.dp,
        onDismissRequest = { runtime.onProfileDialogOpenChange(false) },
        paneTitle = uiText(UiStringKey.AvailableOffline),
        text = {
            Column(Modifier.navigationVerticalScroll(scroll)) {
                if (state.auth.loading) {
                    Text(uiText(UiStringKey.Loading))
                } else {
                    ProfileMenuSections(
                        menu = ProfileMenuModel(viewer, offline = true),
                        preferred = returnSection,
                        onOpen = { target ->
                            returnSection = target
                            pages.openOrDialog(ClientCatalogRoute.profile(target.area), CatalogOrigin.Profile) {
                                section = target
                            }
                        },
                        accountNotice = { AccountEditNotice(offline = true) },
                    )
                }
            }
        },
        confirmButton = null,
    )
    if (section == ProfileMenuEntry.SignOut && signedIn) {
        ConfirmSignOut(back) {
            runtime.onProfileDialogOpenChange(false)
            runtime.actions.onLogout()
        }
    }
}
