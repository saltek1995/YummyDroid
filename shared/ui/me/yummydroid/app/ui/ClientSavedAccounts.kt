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
    var prompt by remember { mutableStateOf<AccountPrompt?>(null) }
    var busy by remember { mutableStateOf(onRefresh != null) }
    var cancelOnBack by remember { mutableStateOf(onRefresh != null) }
    var pending by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val current = accounts.firstOrNull { it.id == profile?.id }
    val unsaved = profile != null && !remembered
    val saveError = uiText(R.string.saved_accounts_save_error)
    val switchError = uiText(R.string.saved_accounts_switch_error)
    val transferError = uiText(R.string.session_transfer_error)
    val copied = uiText(R.string.session_transfer_saved)
    val cleared = uiText(R.string.session_transfer_cleared)
    val missing = uiText(R.string.session_transfer_missing)

    fun back() {
        // Once confirmed, keep the chooser until the vault finishes committing the change.
        if (busy && !cancelOnBack) return
        val request = pending
        pending = null
        request?.cancel()
        busy = false
        if (prompt != null) prompt = null else onDismiss()
    }

    suspend fun perform(fallback: String, action: suspend () -> Unit) {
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

    fun submit(fallback: String = saveError, cancellable: Boolean = false, action: suspend () -> Unit) {
        if (busy) return
        cancelOnBack = cancellable
        busy = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) { perform(fallback, action) }
    }

    if (onRefresh != null) LaunchedEffect(Unit) { perform(saveError, onRefresh) }

    fun proceed(action: AccountPrompt, keep: Boolean) {
        when (action) {
            AccountPrompt.Add -> submit { onAddAccount(ClientAccountPage.SignIn(keep)) }
            AccountPrompt.Guest -> submit { checkNotNull(onEnterGuest)(keep) }
            is AccountPrompt.Switch -> submit(switchError) { onSwitch(action.target.id, keep) }
            is AccountPrompt.Forget -> submit { onForget(action.target.id) }
            AccountPrompt.ForgetLegacy -> submit { checkNotNull(legacy).forget() }
            AccountPrompt.CopySession -> submit(transferError) {
                checkNotNull(transfer).save()
                notice = copied
            }
            AccountPrompt.ClearSessionCopy -> submit(transferError) {
                notice = if (checkNotNull(transfer).clear()) cleared else missing
            }
            is AccountPrompt.RestoreSession -> submit(transferError) {
                checkNotNull(transfer).restore(action.profileId)
            }
        }
    }

    fun leave(action: AccountPrompt) {
        if (unsaved || action is AccountPrompt.Switch) prompt = action else proceed(action, false)
    }

    val confirmation = prompt
    if (confirmation != null) {
        AccountConfirmation(
            action = confirmation,
            current = profile,
            unsaved = unsaved,
            replacing = unsaved && current != null,
            hasTransfer = transfer != null,
            busy = busy,
            onCancel = ::back,
            onConfirm = { keep -> proceed(confirmation, keep) },
        )
        return
    }

    val others = accounts.filterNot { it.id == profile?.id }
    val problem = error ?: accountNotice?.takeIf { legacy == null }
    val retryFirst = problem != null && onRefresh != null
    val preferOther = !busy && !retryFirst && (!choosingViewer || profile == null)
    val preferRemember = !busy && !retryFirst && unsaved && !choosingViewer && others.isEmpty()
    val preferAdd = preferOther && others.isEmpty() && !preferRemember
    ShelfDialog(
        maxPanelWidth = 460.dp,
        onDismissRequest = ::back,
        paneTitle = uiText(if (choosingViewer) R.string.startup_viewer_title else R.string.saved_accounts_title),
        scrollBody = true,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.md)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (problem != null) {
                    ProfileError(problem)
                    if (onRefresh != null) {
                        DialogMenuRow(Icons.Default.Refresh, uiText(R.string.ui_refresh), preferred = true, enabled = !busy) {
                            submit(cancellable = true, action = onRefresh)
                        }
                    }
                }
                if (legacy != null) {
                    Text(uiText(R.string.saved_accounts_legacy))
                    DialogMenuRow(
                        Icons.Default.Refresh, uiText(R.string.saved_accounts_restore_legacy),
                        preferred = !busy && !retryFirst, enabled = !busy,
                    ) { submit(switchError, action = legacy.restore) }
                    DialogMenuRow(Icons.Default.DeleteOutline, uiText(R.string.saved_accounts_forget_legacy), enabled = !busy) {
                        prompt = AccountPrompt.ForgetLegacy
                    }
                    return@Column
                }
                notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (choosingViewer && profile != null) {
                    ShelfActionSurface(
                        modifier = Modifier.fillMaxWidth().navigationEntryFocus(true),
                        primary = true, enabled = !busy, loading = false,
                        onClick = ::back,
                    ) { _, _ ->
                        AccountIdentity(profile, uiText(R.string.ui_continue), Modifier.fillMaxWidth())
                    }
                } else if (profile != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AccountIdentity(
                            profile,
                            uiText(if (unsaved) R.string.saved_accounts_current else R.string.saved_accounts_current_saved),
                            Modifier.weight(1f),
                        )
                        if (current != null) ForgetButton(profile, !busy) { prompt = AccountPrompt.Forget(profile) }
                    }
                    if (unsaved && current != null) {
                        Text(uiText(R.string.saved_accounts_replace, profile.nickname), style = MaterialTheme.typography.bodySmall)
                    }
                } else if (!choosingViewer) {
                    Text(uiText(R.string.saved_accounts_guest), style = MaterialTheme.typography.titleMedium)
                }
                if (!choosingViewer || profile == null && others.isEmpty()) {
                    Text(
                        uiText(if (profile == null && others.isEmpty()) R.string.saved_accounts_empty else R.string.saved_accounts_privacy),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (!choosingViewer) startupSetting?.invoke()
                if (unsaved && !choosingViewer) {
                    DialogActionButton(
                        uiText(R.string.saved_accounts_remember), { submit(action = onRemember) },
                        Modifier.fillMaxWidth().navigationEntryFocus(preferRemember), loading = busy,
                    )
                }
                if (others.isNotEmpty()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                }
                others.forEachIndexed { index, account ->
                    key(account.id) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ShelfActionSurface(
                                modifier = Modifier.weight(1f).navigationEntryFocus(index == 0 && preferOther),
                                primary = false, enabled = !busy, loading = false,
                                onClick = { leave(AccountPrompt.Switch(account)) },
                            ) { _, _ ->
                                AccountIdentity(account, uiText(R.string.saved_accounts_switch), Modifier.fillMaxWidth())
                            }
                            if (!choosingViewer) ForgetButton(account, !busy) { prompt = AccountPrompt.Forget(account) }
                        }
                    }
                }
                if (!choosingViewer && transfer != null) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DialogMenuRow(
                            icon = Icons.Default.Devices,
                            label = uiText(if (profile == null) R.string.session_transfer_find else R.string.session_transfer_save),
                            subtitle = uiText(R.string.session_transfer_hint),
                            modifier = Modifier.weight(1f),
                            enabled = !busy,
                        ) {
                            if (profile == null) submit(transferError) {
                                prompt = AccountPrompt.RestoreSession(transfer.find())
                            } else prompt = AccountPrompt.CopySession
                        }
                        DialogActionIconButton(
                            icon = Icons.Default.DeleteOutline,
                            label = uiText(R.string.session_transfer_clear),
                            onClick = { prompt = AccountPrompt.ClearSessionCopy },
                            enabled = !busy,
                        )
                    }
                }
                if (profile != null && !choosingViewer && onEnterGuest != null) {
                    DialogMenuRow(
                        Icons.Default.NoAccounts, uiText(R.string.saved_accounts_enter_guest),
                        subtitle = uiText(R.string.saved_accounts_guest_hint), enabled = !busy,
                    ) { leave(AccountPrompt.Guest) }
                }
            }
        },
        confirmButton = if (legacy != null) null else ({
            DialogActionGroup {
                if (choosingViewer && profile == null) {
                    DialogActionButton(uiText(R.string.startup_viewer_guest), ::back, enabled = !busy)
                }
                DialogActionButton(
                    text = uiText(if (profile == null) R.string.ui_sign_in else R.string.saved_accounts_add),
                    onClick = { leave(AccountPrompt.Add) },
                    modifier = Modifier.navigationEntryFocus(preferAdd),
                    primary = true, enabled = !busy,
                )
            }
        }),
    )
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
    val title = when (action) {
        is AccountPrompt.Forget -> uiText(R.string.saved_accounts_forget_named, action.target.nickname)
        AccountPrompt.ForgetLegacy -> uiText(R.string.saved_accounts_forget_legacy)
        is AccountPrompt.Switch -> uiText(R.string.saved_accounts_switch_named, action.target.nickname)
        AccountPrompt.Guest -> uiText(R.string.saved_accounts_enter_guest)
        AccountPrompt.CopySession -> uiText(R.string.session_transfer_save)
        AccountPrompt.ClearSessionCopy -> uiText(R.string.session_transfer_clear)
        is AccountPrompt.RestoreSession -> uiText(R.string.session_transfer_restore)
        AccountPrompt.Add -> uiText(R.string.saved_accounts_add)
    }
    val message = when {
        action is AccountPrompt.Forget -> uiText(
            if (current?.id == action.target.id) R.string.saved_accounts_forget_current else R.string.saved_accounts_forget_other,
        ) + if (hasTransfer) " " + uiText(R.string.session_transfer_forget) else ""
        action == AccountPrompt.ForgetLegacy -> uiText(R.string.saved_accounts_remove_legacy)
        action == AccountPrompt.CopySession -> uiText(R.string.session_transfer_save_confirm, checkNotNull(current).nickname)
        action == AccountPrompt.ClearSessionCopy -> uiText(R.string.session_transfer_clear_confirm)
        action is AccountPrompt.RestoreSession -> uiText(R.string.session_transfer_restore_confirm, action.profileId)
        offerSave && current != null -> uiText(
            if (replacing) R.string.saved_accounts_replace else R.string.saved_accounts_unsaved, current.nickname,
        )
        else -> uiText(R.string.saved_accounts_switch_confirm)
    }
    val cancel = uiText(R.string.ui_cancel)
    val cancelFocus = remember { FocusRequester() }
    val skip = uiText(R.string.saved_accounts_skip)
    val confirm = uiText(when {
        offerSave -> R.string.saved_accounts_save_continue
        action is AccountPrompt.Forget || action == AccountPrompt.ForgetLegacy -> R.string.saved_accounts_forget
        action == AccountPrompt.CopySession -> R.string.session_transfer_save_action
        action == AccountPrompt.ClearSessionCopy -> R.string.ui_delete
        action is AccountPrompt.RestoreSession -> R.string.session_transfer_restore_action
        else -> R.string.saved_accounts_switch
    })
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
