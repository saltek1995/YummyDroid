package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.ClientAccountRequests
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal class AccountInputModifiers(
    val email: Modifier = Modifier,
    val username: Modifier = Modifier,
    val password: Modifier = Modifier,
    val current: Modifier = Modifier,
)

@Composable
internal fun ClientAccountDialog(
    mode: AccountFormMode,
    requests: ClientAccountRequests,
    onDismiss: (sentTo: String?) -> Unit,
    onOpenSite: suspend (String) -> Unit,
    initialEmail: String = "",
    sessionAvailable: Boolean = true,
    inputModifiers: (Boolean) -> AccountInputModifiers = { AccountInputModifiers() },
    challenge: (@Composable (Long, (String) -> Unit, () -> Unit) -> Unit)? = null,
) {
    val form = remember(requests, mode, sessionAvailable) {
        ClientAccountForm(mode, initialEmail, canSolveCaptcha = challenge != null, sessionAvailable = sessionAvailable)
    }
    var browserError by remember(form) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    DisposableEffect(form) { onDispose { form.fields.clearPasswords() } }
    fun dismiss() {
        if (!form.canDismiss) return
        scope.cancel()
        onDismiss(form.sentTo)
    }
    fun submit(captcha: String? = null) {
        if (captcha == null && !form.editing) return
        browserError = false
        // Claim the submission before a second button or IME event can arrive.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { form.submit(requests, captcha) }
    }
    challenge?.invoke(form.captchaNonce, { submit(it) }, form::cancelCaptcha)

    val password = form.mode == AccountFormMode.Password
    val completed = form.completionResource
    val enabled = !form.sending
    fun openSite() {
        scope.launch {
            browserError = try {
                onOpenSite(mode.sitePath)
                false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                true
            }
        }
    }
    val actions: @Composable () -> Unit = {
        DialogActionGroup {
            if (completed != null) {
                DialogActionButton(
                    uiText(if (password) R.string.ui_done else R.string.ui_sign_in), ::dismiss,
                    Modifier.navigationEntryFocus(true), primary = true,
                )
            } else {
                if (password) {
                    DialogActionButton(uiText(R.string.ui_cancel), ::dismiss, enabled = form.canDismiss)
                }
                DialogActionButton(
                    uiText(form.mode.action), { submit() }, primary = true, enabled = form.editing, loading = form.sending,
                )
            }
        }
    }
    ShelfDialog(
        maxPanelWidth = 440.dp,
        onDismissRequest = ::dismiss,
        paneTitle = uiText(if (form.sentTo != null) R.string.registration_check_email else form.mode.title),
        scrollBody = true,
        text = {
            Column(
                modifier = Modifier.navigationEntryFocus(form.editing),
                verticalArrangement = Arrangement.spacedBy(if (password) YummySpacing.sm else 10.dp),
            ) {
                AccountFormContent(form, completed, enabled, browserError, inputModifiers, ::openSite) { submit() }
            }
        },
        confirmButton = actions,
    )
}

@Composable
private fun AccountFormContent(
    form: ClientAccountForm,
    completed: Int?,
    enabled: Boolean,
    browserError: Boolean,
    inputModifiers: (Boolean) -> AccountInputModifiers,
    openSite: () -> Unit,
    submit: () -> Unit,
) {
    val announcement = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (completed != null) {
        val sentTo = form.sentTo
        Text(if (sentTo == null) uiText(completed) else uiText(completed, sentTo), announcement)
        return
    }
    val password = form.mode == AccountFormMode.Password
    val input = inputModifiers(enabled)
    if (password) {
        ChangePasswordFields(
            form.fields, enabled, input,
            onSubmit = submit,
        )
    } else {
        EmailRequestFields(
            form.fields, form.mode == AccountFormMode.Register, enabled, input,
            allowReveal = true,
            onEdit = form::emailEdited, onSubmit = submit,
        )
    }
    val error = if (browserError) R.string.ui_could_not_open_the_site
        else form.validationError ?: form.errorResource
    if (error != null) Text(uiText(error), announcement, color = MaterialTheme.colorScheme.error)
    if (!password || form.browserChallenge) {
        TextButton(
            onClick = openSite, enabled = enabled, shape = YummyRadii.actionShape,
            modifier = Modifier.focusRing(YummyRadii.actionShape),
        ) { Text(uiText(R.string.registration_open_site)) }
    }
}
