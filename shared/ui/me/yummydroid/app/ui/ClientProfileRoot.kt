package me.yummydroid.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.UserProfile

internal fun UserProfile.siteProfileUrl(siteBaseUrl: String) = sitePageUrl(siteBaseUrl, "/users/id$id")

internal fun sitePageUrl(siteBaseUrl: String, path: String): String {
    val base = siteBaseUrl.trim().ifBlank { DEFAULT_SITE_BASE_URL }.trimEnd('/')
    return "$base/" + path.trim().trimStart('/')
}

@Composable
internal fun ClientProfileRoot(
    menu: ProfileMenuModel,
    scroll: ScrollState,
    preferred: ProfileMenuEntry?,
    onOpenPage: (ClientAccountPage) -> Unit,
    onOpenSite: () -> Unit,
    onYummyId: (String) -> Unit,
    onLogout: () -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean = true,
    signInNotice: String? = null,
    error: String? = null,
    preferYummyId: Boolean = false,
    accountNotice: @Composable () -> Unit = {},
    showError: @Composable (String) -> Unit = { ProfileError(it) },
) {
    val profile = menu.profile
    val current by rememberUpdatedState(menu)
    var confirming by rememberSaveable(profile?.id) { mutableStateOf(false) }
    val focus = preferred ?: ProfileMenuEntry.Library.takeIf { profile != null && !preferYummyId }
    fun openEntry(entry: ProfileMenuEntry) {
        if (!enabled || confirming) return
        if (current.profile?.id != profile?.id || !current.available(entry)) return
        when (entry) {
            ProfileMenuEntry.Subscriptions -> onOpenPage(ClientAccountPage.Subscriptions())
            ProfileMenuEntry.Notifications -> onOpenPage(ClientAccountPage.Alerts)
            ProfileMenuEntry.SignIn -> onOpenPage(ClientAccountPage.SignIn())
            ProfileMenuEntry.SignOut -> confirming = profile != null
            else -> entry.area?.takeIf { it.availableFor(current.profile?.id) }?.let { onOpenPage(it.accountPage(current.profile?.id)) }
        }
    }

    ShelfDialog(
        maxPanelWidth = if (profile != null) 520.dp else 452.dp,
        onDismissRequest = onDismiss,
        paneTitle = profileMenuTitle(profile),
        text = {
            Column(Modifier.fillMaxWidth().dialogVerticalScroll(scroll)) {
                ProfileMenuSections(
                    menu = menu, preferred = focus, onOpen = ::openEntry,
                    enabled = enabled, signInNotice = signInNotice,
                    error = error, onOpenSite = onOpenSite, onYummyId = onYummyId,
                    preferYummyId = preferYummyId, accountNotice = accountNotice, showError = showError,
                )
            }
        },
        confirmButton = null,
    )
    if (confirming && profile != null) ConfirmSignOut({ confirming = false }, onLogout)
}

@Composable
internal fun ConfirmSignOut(dismiss: () -> Unit, onLogout: () -> Unit) {
    ConfirmActionDialog(
        title = uiText(R.string.sign_out_confirm_title),
        message = uiText(R.string.sign_out_confirm_message),
        confirmText = uiText(R.string.ui_sign_out),
        dismiss = dismiss,
        confirm = onLogout,
    )
}
