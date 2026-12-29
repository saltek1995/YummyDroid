package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.accountRequests
import me.yummydroid.app.data.SavedAccounts
import me.yummydroid.app.deviceSessionTransfer

@Composable
internal fun AndroidAccountDialog(
    repository: YummyAnimeRepository,
    mode: AccountFormMode,
    siteBaseUrl: String,
    profileId: Long? = null,
    initialEmail: String = "",
    onSessionEnded: (Long) -> Unit = {},
    onDismiss: (String?) -> Unit,
) = key(repository, mode, profileId) {
    val context = LocalContext.current
    ClientAccountDialog(
        mode = mode,
        requests = remember(context, onSessionEnded) {
            if (profileId == null) repository.accountRequests()
            else repository.accountRequests(profileId, SavedAccounts(context), deviceSessionTransfer(context), onSessionEnded)
        },
        sessionAvailable = profileId != null,
        initialEmail = initialEmail,
        onDismiss = onDismiss,
        onOpenSite = { path -> context.openUrl(sitePageUrl(siteBaseUrl, path)) },
        inputModifiers = { enabled ->
            AccountInputModifiers(
                email = Modifier.accountInput(ContentType.EmailAddress, enabled),
                username = Modifier.accountInput(ContentType.NewUsername, enabled),
                password = Modifier.accountInput(ContentType.NewPassword, enabled),
                current = Modifier.accountInput(ContentType.Password, enabled),
            )
        },
        challenge = { nonce, solved, canceled -> CaptchaChallengeEffect(nonce, solved) { canceled() } },
    )
}
