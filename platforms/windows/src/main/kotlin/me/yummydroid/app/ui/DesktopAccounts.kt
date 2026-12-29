package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import me.yummydroid.app.data.UserProfile

@Composable
internal fun DesktopAccounts(
    state: DesktopState, onDismiss: () -> Unit, onPage: (ClientAccountPage) -> Unit,
) = key(state, state.sessionRevision) {
    val revision = state.sessionRevision
    ClientSavedAccounts(
        profile = state.profile,
        accounts = state.savedAccounts.map { UserProfile(it.id, it.nickname, avatarUrl = "") },
        // A temporary session can have a separate, older credential for the same viewer.
        remembered = state.rememberSession,
        onDismiss = onDismiss,
        onRefresh = state::refreshAccounts,
        accountNotice = state.accountNotice,
        onRemember = { state.rememberCurrent(revision) },
        onForget = { id -> state.forgetAccount(id, revision) },
        onSwitch = { id, keep -> state.switchAccount(id, revision, keep) },
        onEnterGuest = { keep -> state.enterGuest(revision, keep) },
        onAddAccount = { onPage(it) },
        legacy = if (state.hasLegacyLogin) LegacyAccountLogin(
            restore = { state.restoreLegacy(revision) },
            forget = { state.forgetLegacy(revision) },
        ) else null,
        errorMessage = { (it as? DesktopAccountProblem)?.message },
    )
}
