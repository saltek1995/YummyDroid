package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.NoAccounts
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal class SavedAccountTransfer(
    val save: suspend () -> Unit,
    val find: suspend () -> Long,
    val restore: suspend (Long) -> Unit,
    val clear: suspend () -> Boolean,
)

internal class LegacyAccountLogin(val restore: suspend () -> Unit, val forget: suspend () -> Unit)

private sealed interface AccountPrompt {
    data object Add : AccountPrompt
    data object Guest : AccountPrompt
    data class Forget(val target: UserProfile) : AccountPrompt
    data object ForgetLegacy : AccountPrompt
    data class Switch(val target: UserProfile) : AccountPrompt
    data object CopySession : AccountPrompt
    data class RestoreSession(val profileId: Long) : AccountPrompt
    data object ClearSessionCopy : AccountPrompt
}

@Composable
internal fun ClientSavedAccounts(
    profile: UserProfile?,
    accounts: List<UserProfile>,
    onAddAccount: suspend (ClientAccountPage.SignIn) -> Unit,
    onRemember: suspend () -> Unit,
    onForget: suspend (Long) -> Unit,
    onSwitch: suspend (id: Long, rememberOutgoing: Boolean) -> Unit,
    onDismiss: () -> Unit,
    errorMessage: (Exception) -> String?,
    remembered: Boolean = accounts.any { it.id == profile?.id },
    onEnterGuest: (suspend (rememberOutgoing: Boolean) -> Unit)? = null,
    onRefresh: (suspend () -> Unit)? = null,
    accountNotice: String? = null,
    legacy: LegacyAccountLogin? = null,
    transfer: SavedAccountTransfer? = null,
    choosingViewer: Boolean = false,
    startupSetting: (@Composable () -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val requests = remember { AccountRequests(onRefresh != null) }
    val viewer = AccountViewer(profile, accounts, remembered, choosingViewer)
    val actions = AccountActions(
        requests, scope, errorMessage, onAddAccount, onForget, onSwitch, onEnterGuest, legacy, transfer,
        messages = accountMessages(),
    )
    if (onRefresh != null) LaunchedEffect(Unit) { requests.perform(errorMessage, actions.messages.saveError, onRefresh) }

    fun back() = requests.back(onDismiss)
    val confirmation = requests.prompt
    if (confirmation != null) {
        AccountConfirmation(
            action = confirmation,
            current = profile,
            unsaved = viewer.unsaved,
            replacing = viewer.replacing,
            hasTransfer = transfer != null,
            busy = requests.busy,
            onCancel = ::back,
            onConfirm = { keep -> actions.proceed(confirmation, keep) },
        )
        return
    }

    val problem = requests.error ?: accountNotice?.takeIf { legacy == null }
    SavedAccountDialog(viewer, actions, problem, onRefresh, onRemember, startupSetting, ::back)
}

private class AccountRequests(refreshing: Boolean) {
    var prompt by mutableStateOf<AccountPrompt?>(null)
    var busy by mutableStateOf(refreshing)
    var cancelOnBack by mutableStateOf(refreshing)
    private var pending by mutableStateOf<Job?>(null)
    var error by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)

    fun back(onDismiss: () -> Unit) {
        // Once confirmed, keep the chooser until the vault finishes committing the change.
        if (busy && !cancelOnBack) return
        val request = pending
        pending = null
        request?.cancel()
        busy = false
        if (prompt != null) prompt = null else onDismiss()
    }

    suspend fun perform(errorMessage: (Exception) -> String?, fallback: String, action: suspend () -> Unit) {
        val request = currentCoroutineContext().job
        val confirmed = prompt
        pending = request
        error = null
        notice = null
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            if (pending === request) error = errorMessage(problem) ?: fallback
        } finally {
            // Back may cancel a sign-in while another request starts in its place.
            if (pending === request) {
                pending = null
                busy = false
                if (prompt === confirmed) prompt = null
            }
        }
    }
}

private class AccountViewer(
    val profile: UserProfile?,
    accounts: List<UserProfile>,
    remembered: Boolean,
    val choosingViewer: Boolean,
) {
    val current = accounts.firstOrNull { it.id == profile?.id }
    val others = accounts.filterNot { it.id == profile?.id }
    val unsaved = profile != null && !remembered
    val replacing = unsaved && current != null
    val empty = profile == null && others.isEmpty()

    fun initialFocus(busy: Boolean, retryFirst: Boolean): AccountFocus? = when {
        busy || retryFirst -> null
        choosingViewer && profile != null -> null
        others.isNotEmpty() -> AccountFocus.Other
        unsaved && !choosingViewer -> AccountFocus.Remember
        else -> AccountFocus.Add
    }
}

private enum class AccountFocus { Other, Remember, Add }

private class AccountMessages(
    val saveError: String,
    val switchError: String,
    val transferError: String,
    val copied: String,
    val cleared: String,
    val missing: String,
)

@Composable
private fun accountMessages() = AccountMessages(
    saveError = uiText(R.string.saved_accounts_save_error),
    switchError = uiText(R.string.saved_accounts_switch_error),
    transferError = uiText(R.string.session_transfer_error),
    copied = uiText(R.string.session_transfer_saved),
    cleared = uiText(R.string.session_transfer_cleared),
    missing = uiText(R.string.session_transfer_missing),
)

// The request survives recomposition, while each action uses the callbacks and labels of this dialog.
private class AccountActions(
    val requests: AccountRequests,
    private val scope: CoroutineScope,
    private val errorMessage: (Exception) -> String?,
    private val onAddAccount: suspend (ClientAccountPage.SignIn) -> Unit,
    private val onForget: suspend (Long) -> Unit,
    private val onSwitch: suspend (Long, Boolean) -> Unit,
    val onEnterGuest: (suspend (Boolean) -> Unit)?,
    val legacy: LegacyAccountLogin?,
    val transfer: SavedAccountTransfer?,
    val messages: AccountMessages,
) {
    fun submit(fallback: String = messages.saveError, cancellable: Boolean = false, action: suspend () -> Unit) {
        if (requests.busy) return
        requests.cancelOnBack = cancellable
        requests.busy = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) { requests.perform(errorMessage, fallback, action) }
    }

    fun proceed(action: AccountPrompt, keep: Boolean) {
        when (action) {
            AccountPrompt.Add -> submit { onAddAccount(ClientAccountPage.SignIn(keep)) }
            AccountPrompt.Guest -> submit { checkNotNull(onEnterGuest)(keep) }
            is AccountPrompt.Switch -> submit(messages.switchError) { onSwitch(action.target.id, keep) }
            is AccountPrompt.Forget -> submit { onForget(action.target.id) }
            AccountPrompt.ForgetLegacy -> submit { checkNotNull(legacy).forget() }
            AccountPrompt.CopySession -> submit(messages.transferError) {
                checkNotNull(transfer).save()
                requests.notice = messages.copied
            }
            AccountPrompt.ClearSessionCopy -> submit(messages.transferError) {
                requests.notice = if (checkNotNull(transfer).clear()) messages.cleared else messages.missing
            }
            is AccountPrompt.RestoreSession -> submit(messages.transferError) {
                checkNotNull(transfer).restore(action.profileId)
            }
        }
    }

    fun leave(action: AccountPrompt, unsaved: Boolean) {
        if (unsaved || action is AccountPrompt.Switch) requests.prompt = action else proceed(action, false)
    }
}

@Composable
private fun SavedAccountDialog(
    viewer: AccountViewer,
    actions: AccountActions,
    problem: String?,
    onRefresh: (suspend () -> Unit)?,
    onRemember: suspend () -> Unit,
    startupSetting: (@Composable () -> Unit)?,
    back: () -> Unit,
) {
    val profile = viewer.profile
    val choosingViewer = viewer.choosingViewer
    val busy = actions.requests.busy
    val retryFirst = problem != null && onRefresh != null
    val focus = viewer.initialFocus(busy, retryFirst)
    fun leave(action: AccountPrompt) = actions.leave(action, viewer.unsaved)

    ShelfDialog(
        maxPanelWidth = 460.dp,
        onDismissRequest = back,
        paneTitle = uiText(if (choosingViewer) R.string.startup_viewer_title else R.string.saved_accounts_title),
        scrollBody = true,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.md)) {
                AccountStatus(actions, problem, onRefresh, retryFirst)
                if (actions.legacy != null) return@Column
                actions.requests.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                CurrentAccount(viewer, actions.requests, back)
                AccountPreferences(viewer, actions, focus, onRemember, startupSetting)
                OtherAccounts(viewer, actions.requests, focus, ::leave)
                AccountSessionOptions(viewer, actions, ::leave)
            }
        },
        confirmButton = if (actions.legacy != null) null else ({
            DialogActionGroup {
                if (choosingViewer && profile == null) {
                    DialogActionButton(uiText(R.string.startup_viewer_guest), back, enabled = !busy)
                }
                DialogActionButton(
                    text = uiText(if (profile == null) R.string.ui_sign_in else R.string.saved_accounts_add),
                    onClick = { leave(AccountPrompt.Add) },
                    modifier = Modifier.navigationEntryFocus(focus == AccountFocus.Add),
                    primary = true, enabled = !busy,
                )
            }
        }),
    )
}

@Composable
private fun AccountStatus(
    actions: AccountActions,
    problem: String?,
    onRefresh: (suspend () -> Unit)?,
    retryFirst: Boolean,
) {
    val busy = actions.requests.busy
    val legacy = actions.legacy
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (problem != null) {
        ProfileError(problem)
        if (onRefresh != null) {
            DialogMenuRow(Icons.Default.Refresh, uiText(R.string.ui_refresh), preferred = true, enabled = !busy) {
                actions.submit(cancellable = true, action = onRefresh)
            }
        }
    }
    if (legacy != null) {
        Text(uiText(R.string.saved_accounts_legacy))
        DialogMenuRow(
            Icons.Default.Refresh, uiText(R.string.saved_accounts_restore_legacy),
            preferred = !busy && !retryFirst, enabled = !busy,
        ) { actions.submit(actions.messages.switchError, action = legacy.restore) }
        DialogMenuRow(Icons.Default.DeleteOutline, uiText(R.string.saved_accounts_forget_legacy), enabled = !busy) {
            actions.requests.prompt = AccountPrompt.ForgetLegacy
        }
    }
}

@Composable
private fun CurrentAccount(viewer: AccountViewer, requests: AccountRequests, back: () -> Unit) {
    val profile = viewer.profile
    val busy = requests.busy
    if (viewer.choosingViewer && profile != null) {
        ShelfActionSurface(
            modifier = Modifier.fillMaxWidth().navigationEntryFocus(true),
            primary = true, enabled = !busy, loading = false,
            onClick = back,
        ) { _, _ ->
            AccountIdentity(profile, uiText(R.string.ui_continue), Modifier.fillMaxWidth())
        }
    } else if (profile != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AccountIdentity(
                profile,
                uiText(if (viewer.unsaved) R.string.saved_accounts_current else R.string.saved_accounts_current_saved),
                Modifier.weight(1f),
            )
            if (viewer.current != null) ForgetButton(profile, !busy) { requests.prompt = AccountPrompt.Forget(profile) }
        }
        if (viewer.replacing) {
            Text(uiText(R.string.saved_accounts_replace, profile.nickname), style = MaterialTheme.typography.bodySmall)
        }
    } else if (!viewer.choosingViewer) {
        Text(uiText(R.string.saved_accounts_guest), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun AccountPreferences(
    viewer: AccountViewer,
    actions: AccountActions,
    focus: AccountFocus?,
    onRemember: suspend () -> Unit,
    startupSetting: (@Composable () -> Unit)?,
) {
    if (!viewer.choosingViewer || viewer.empty) {
        Text(
            uiText(if (viewer.empty) R.string.saved_accounts_empty else R.string.saved_accounts_privacy),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (!viewer.choosingViewer) startupSetting?.invoke()
    if (viewer.unsaved && !viewer.choosingViewer) {
        DialogActionButton(
            uiText(R.string.saved_accounts_remember), { actions.submit(action = onRemember) },
            Modifier.fillMaxWidth().navigationEntryFocus(focus == AccountFocus.Remember), loading = actions.requests.busy,
        )
    }
}

@Composable
private fun OtherAccounts(
    viewer: AccountViewer,
    requests: AccountRequests,
    focus: AccountFocus?,
    leave: (AccountPrompt) -> Unit,
) {
    val busy = requests.busy
    if (viewer.others.isNotEmpty()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
    }
    viewer.others.forEachIndexed { index, account ->
        key(account.id) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ShelfActionSurface(
                    modifier = Modifier.weight(1f).navigationEntryFocus(index == 0 && focus == AccountFocus.Other),
                    primary = false, enabled = !busy, loading = false,
                    onClick = { leave(AccountPrompt.Switch(account)) },
                ) { _, _ ->
                    AccountIdentity(account, uiText(R.string.saved_accounts_switch), Modifier.fillMaxWidth())
                }
                if (!viewer.choosingViewer) ForgetButton(account, !busy) { requests.prompt = AccountPrompt.Forget(account) }
            }
        }
    }
}

@Composable
private fun AccountSessionOptions(viewer: AccountViewer, actions: AccountActions, leave: (AccountPrompt) -> Unit) {
    if (viewer.choosingViewer) return
    if (actions.transfer != null) SessionTransferControls(actions, actions.transfer, viewer.profile)
    if (viewer.profile != null && actions.onEnterGuest != null) {
        DialogMenuRow(
            Icons.Default.NoAccounts, uiText(R.string.saved_accounts_enter_guest),
            subtitle = uiText(R.string.saved_accounts_guest_hint), enabled = !actions.requests.busy,
        ) { leave(AccountPrompt.Guest) }
    }
}

@Composable
private fun SessionTransferControls(actions: AccountActions, transfer: SavedAccountTransfer, profile: UserProfile?) {
    val busy = actions.requests.busy
    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
    Row(verticalAlignment = Alignment.CenterVertically) {
        DialogMenuRow(
            icon = Icons.Default.Devices,
            label = uiText(if (profile == null) R.string.session_transfer_find else R.string.session_transfer_save),
            subtitle = uiText(R.string.session_transfer_hint),
            modifier = Modifier.weight(1f),
            enabled = !busy,
        ) {
            if (profile == null) actions.submit(actions.messages.transferError) {
                actions.requests.prompt = AccountPrompt.RestoreSession(transfer.find())
            } else actions.requests.prompt = AccountPrompt.CopySession
        }
        DialogActionIconButton(
            icon = Icons.Default.DeleteOutline,
            label = uiText(R.string.session_transfer_clear),
            onClick = { actions.requests.prompt = AccountPrompt.ClearSessionCopy },
            enabled = !busy,
        )
    }
}

@Composable
private fun AccountIdentity(profile: UserProfile, label: String, modifier: Modifier) {
    Row(
        modifier = modifier.padding(YummySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
    ) {
        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
            if (profile.avatarUrl.isBlank()) {
                Icon(Icons.Default.AccountCircle, null, Modifier.size(36.dp))
            } else {
                PosterImage(profile.avatarUrl, null, Modifier.size(42.dp), cornerRadius = YummyRadii.small)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                profile.nickname, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                "$label · #${profile.id}", style = MaterialTheme.typography.bodySmall,
                color = LocalContentColor.current.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
private fun ForgetButton(account: UserProfile, enabled: Boolean, onClick: () -> Unit) {
    DialogActionIconButton(
        icon = Icons.Default.DeleteOutline,
        label = uiText(R.string.saved_accounts_forget_named, account.nickname),
        onClick = onClick,
        enabled = enabled,
    )
}

@Composable
private fun accountConfirmationTitle(action: AccountPrompt): String = when (action) {
    is AccountPrompt.Forget -> uiText(R.string.saved_accounts_forget_named, action.target.nickname)
    AccountPrompt.ForgetLegacy -> uiText(R.string.saved_accounts_forget_legacy)
    is AccountPrompt.Switch -> uiText(R.string.saved_accounts_switch_named, action.target.nickname)
    AccountPrompt.Guest -> uiText(R.string.saved_accounts_enter_guest)
    AccountPrompt.CopySession -> uiText(R.string.session_transfer_save)
    AccountPrompt.ClearSessionCopy -> uiText(R.string.session_transfer_clear)
    is AccountPrompt.RestoreSession -> uiText(R.string.session_transfer_restore)
    AccountPrompt.Add -> uiText(R.string.saved_accounts_add)
}

@Composable
private fun accountConfirmationMessage(
    action: AccountPrompt,
    current: UserProfile?,
    hasTransfer: Boolean,
    offerSave: Boolean,
    replacing: Boolean,
): String = when {
    action is AccountPrompt.Forget -> forgetAccountMessage(action.target, current, hasTransfer)
    action == AccountPrompt.ForgetLegacy -> uiText(R.string.saved_accounts_remove_legacy)
    action == AccountPrompt.CopySession -> uiText(R.string.session_transfer_save_confirm, checkNotNull(current).nickname)
    action == AccountPrompt.ClearSessionCopy -> uiText(R.string.session_transfer_clear_confirm)
    action is AccountPrompt.RestoreSession -> uiText(R.string.session_transfer_restore_confirm, action.profileId)
    else -> departingAccountMessage(current, offerSave, replacing)
}

@Composable
private fun forgetAccountMessage(target: UserProfile, current: UserProfile?, hasTransfer: Boolean): String {
    val message = uiText(
        if (current?.id == target.id) R.string.saved_accounts_forget_current else R.string.saved_accounts_forget_other,
    )
    return if (hasTransfer) message + " " + uiText(R.string.session_transfer_forget) else message
}

@Composable
private fun departingAccountMessage(current: UserProfile?, offerSave: Boolean, replacing: Boolean): String {
    if (!offerSave || current == null) return uiText(R.string.saved_accounts_switch_confirm)
    val prompt = if (replacing) R.string.saved_accounts_replace else R.string.saved_accounts_unsaved
    return uiText(prompt, current.nickname)
}

@Composable
private fun accountConfirmationLabel(action: AccountPrompt, offerSave: Boolean): String = uiText(when {
    offerSave -> R.string.saved_accounts_save_continue
    action is AccountPrompt.Forget || action == AccountPrompt.ForgetLegacy -> R.string.saved_accounts_forget
    action == AccountPrompt.CopySession -> R.string.session_transfer_save_action
    action == AccountPrompt.ClearSessionCopy -> R.string.ui_delete
    action is AccountPrompt.RestoreSession -> R.string.session_transfer_restore_action
    else -> R.string.saved_accounts_switch
})

@Composable
private fun AccountConfirmation(
    action: AccountPrompt,
    current: UserProfile?,
    unsaved: Boolean,
    replacing: Boolean,
    hasTransfer: Boolean,
    busy: Boolean,
    onCancel: () -> Unit,
    onConfirm: (rememberFirst: Boolean) -> Unit,
) {
    val offerSave = unsaved && (action == AccountPrompt.Add || action == AccountPrompt.Guest || action is AccountPrompt.Switch)
    val title = accountConfirmationTitle(action)
    val message = accountConfirmationMessage(action, current, hasTransfer, offerSave, replacing)
    val cancel = uiText(R.string.ui_cancel)
    val cancelFocus = remember { FocusRequester() }
    val skip = uiText(R.string.saved_accounts_skip)
    val confirm = accountConfirmationLabel(action, offerSave)
    ShelfDialog(
        maxPanelWidth = if (offerSave) confirmationWidth(460.dp, cancel, skip, confirm) else 460.dp,
        paneTitle = title,
        text = {
            Text(if (action is AccountPrompt.Forget || action is AccountPrompt.Switch) "$title $message" else message)
        },
        scrollBody = true,
        messageReturnFocus = cancelFocus,
        onDismissRequest = onCancel,
        confirmButton = {
            DialogActionGroup {
                DialogActionButton(
                    cancel, onCancel, Modifier.focusRequester(cancelFocus).navigationEntryFocus(true), enabled = !busy,
                )
                if (offerSave) {
                    DialogActionButton(skip, { onConfirm(false) }, enabled = !busy)
                }
                DialogActionButton(confirm, { onConfirm(offerSave) }, primary = true, loading = busy)
            }
        },
    )
}
