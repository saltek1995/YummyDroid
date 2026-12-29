package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.R
import me.yummydroid.app.data.SavedAccounts
import me.yummydroid.app.data.SessionTransferException
import me.yummydroid.app.data.SignInOfflineException
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.SavedLoginExpired
import me.yummydroid.app.data.switchSavedAccount
import me.yummydroid.app.data.withRejectedSessionCleanup
import me.yummydroid.app.deviceSessionTransfer
import me.yummydroid.app.isTelevisionDevice
import me.yummydroid.app.localizedString

@Composable
internal fun SavedAccountsDialog(
    repository: YummyAnimeRepository,
    profile: UserProfile?,
    onSignedIn: (UserProfile) -> Unit,
    onAddAccount: (ClientAccountPage.SignIn) -> Unit,
    onDismiss: () -> Unit,
    choosingViewer: Boolean = false,
) = key(repository, profile?.id) {
    val context = LocalContext.current
    val language = LocalUiLanguage.current
    val vault = remember(context) { SavedAccounts(context) }
    val transfer = remember(context) { deviceSessionTransfer(context) }
    val publish by rememberUpdatedState(onSignedIn)
    val addAccount by rememberUpdatedState(onAddAccount)
    val closeDialog by rememberUpdatedState(onDismiss)
    var accounts by remember(vault) { mutableStateOf(vault.profiles()) }
    var temporaryLogin by remember(vault) { mutableStateOf(vault.isTemporaryLogin()) }
    val sourceId = profile?.id

    suspend fun <T> update(
        rememberFirst: Boolean = false,
        action: suspend (onCommit: (UserProfile) -> Unit) -> T,
    ): T {
        val owner = currentCoroutineContext()
        var committed = false
        val onCommit: (UserProfile) -> Unit = { switched ->
            if (!committed && repository.cachedProfile()?.id == switched.id) {
                committed = true
                // The new session must be published even if the initiating chooser was disposed.
                if (owner.isActive) closeDialog()
                publish(switched)
            }
        }
        try {
            return withContext(Dispatchers.IO) {
                check(repository.cachedProfile()?.id == sourceId)
                if (rememberFirst) check(sourceId != null && vault.rememberCurrent(sourceId))
                currentCoroutineContext().ensureActive()
                action(onCommit)
            }
        } finally {
            if (!committed && owner.isActive) {
                accounts = vault.profiles()
                temporaryLogin = vault.isTemporaryLogin()
            }
        }
    }

    ClientSavedAccounts(
        profile = profile,
        accounts = accounts,
        remembered = !temporaryLogin && accounts.any { it.id == sourceId },
        choosingViewer = choosingViewer,
        startupSetting = if (context.isTelevisionDevice()) ({ StartupViewerSetting() }) else null,
        onDismiss = onDismiss,
        onAddAccount = { route ->
            update(route.rememberOutgoing == true) { }
            if (repository.cachedProfile()?.id == sourceId) addAccount(route)
        },
        onRemember = { update(rememberFirst = true) { } },
        onForget = { id ->
            update {
                vault.forget(id)
                transfer.invalidate(id)
            }
        },
        onSwitch = { id, keep ->
            update(keep) { onCommit ->
                repository.withRejectedSessionCleanup(vault, transfer) { reject ->
                    repository.switchSavedAccount(vault, id, reject, onCommit)
                }
            }
        },
        transfer = SavedAccountTransfer(
            save = { update { transfer.save(repository, checkNotNull(sourceId)) } },
            find = { update { transfer.findProfileId() } },
            restore = { id -> update { onCommit -> transfer.restore(repository, id, onCommit) } },
            clear = { update { transfer.clear() } },
        ),
        errorMessage = { failure ->
            val message = when (failure) {
                is SignInOfflineException -> R.string.saved_accounts_offline
                is SavedLoginExpired -> R.string.saved_accounts_expired
                is SessionTransferException -> when (failure.reason) {
                    SessionTransferException.Reason.Unavailable -> R.string.session_transfer_unavailable
                    SessionTransferException.Reason.ScreenLockRequired -> R.string.session_transfer_lock
                    SessionTransferException.Reason.ServicesMissing -> R.string.session_transfer_services_missing
                    SessionTransferException.Reason.ServicesDisabled -> R.string.session_transfer_services_disabled
                    SessionTransferException.Reason.ServicesOutdated -> R.string.session_transfer_services_outdated
                    SessionTransferException.Reason.Timeout -> R.string.session_transfer_timeout
                    SessionTransferException.Reason.Missing -> R.string.session_transfer_missing
                    SessionTransferException.Reason.Expired -> R.string.saved_accounts_expired
                    SessionTransferException.Reason.Changed -> R.string.session_transfer_changed
                }
                else -> null
            }
            message?.let { context.localizedString(it, language) }
        },
    )
}
