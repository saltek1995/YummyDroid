package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.clearPasswordInput
import me.yummydroid.app.rememberLoginForm
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal class LoginDialogOptions(
    val onDismiss: () -> Unit,
    loginModifier: Modifier = Modifier.navigationEntryFocus(true),
    passwordModifier: Modifier = Modifier,
    val onPasskey: (() -> Unit)? = null,
    val onOpenSite: ((String) -> Unit)? = null,
    val emailDialog: (@Composable (AccountEmailRequest, String, (String?) -> Unit) -> Unit)? = null,
    val showError: @Composable (String) -> Unit = { ProfileError(it) },
    val rememberLabel: String,
) {
    val input = AccountInputModifiers(email = loginModifier, password = passwordModifier)
}

@Composable
internal fun ProfileLoginForm(
    busy: Boolean,
    error: String?,
    onLogin: (String, String, Boolean) -> Unit,
    onPhoneLogin: ((Boolean) -> Unit)?,
    dialog: LoginDialogOptions,
) {
    val form = rememberLoginForm()
    var rememberAccount by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<AccountEmailRequest?>(null) }
    var showLoginError by remember(error) { mutableStateOf(true) }
    val emailDialog = dialog.emailDialog
    val pending = request
    if (pending != null && emailDialog != null) {
        emailDialog(pending, form.login) { sentTo ->
            if (sentTo != null) {
                form.login = sentTo
                form.password.clearPasswordInput()
                showLoginError = false
            }
            request = null
        }
        return
    }

    fun openRequest(next: AccountEmailRequest) {
        if (emailDialog == null) dialog.onOpenSite?.invoke(next.sitePath) else request = next
    }

    val canLogin = !busy && form.complete
    fun submit() {
        form.submit(enabled = canLogin) { login, password ->
            showLoginError = true
            onLogin(login, password, rememberAccount)
        }
    }

    val actions: @Composable () -> Unit = {
        DialogActionGroup {
            DialogActionButton(uiText(R.string.ui_cancel), dialog.onDismiss)
            DialogActionButton(
                uiText(R.string.saved_accounts_sign_in),
                ::submit, primary = true, enabled = canLogin, loading = busy,
            )
        }
    }
    val content: @Composable () -> Unit = {
        if (onPhoneLogin != null) {
            DialogMenuRow(Icons.Default.QrCode, uiText(R.string.tv_pairing_receive), enabled = !busy) {
                form.password.clearPasswordInput()
                onPhoneLogin(rememberAccount)
            }
        }
        LoginFields(
            form,
            loginLabel = uiText(R.string.saved_accounts_login),
            input = dialog.input,
            enabled = !busy,
            showLeadingIcons = currentWindowSizeDp().width >= 180.dp + 96.dp * LocalDensity.current.fontScale,
            allowReveal = true,
            onSubmit = ::submit,
        )
        ProfileSwitch(dialog.rememberLabel, rememberAccount, !busy) { rememberAccount = it }
        LoginAssistance(
            dialog = dialog,
            enabled = !busy,
            error = error.takeIf { showLoginError },
            beforePasskey = { showLoginError = true },
            onRequest = ::openRequest,
        )
    }
    ShelfDialog(
        maxPanelWidth = 440.dp,
        onDismissRequest = dialog.onDismiss,
        paneTitle = uiText(R.string.ui_sign_in_07205a),
        scrollBody = true,
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(if (currentWindowSizeDp().height < 400.dp) 2.dp else 14.dp),
            ) { content() }
        },
        confirmButton = actions,
    )
}

@Composable
private fun LoginAssistance(
    dialog: LoginDialogOptions,
    enabled: Boolean,
    error: String?,
    beforePasskey: () -> Unit,
    onRequest: (AccountEmailRequest) -> Unit,
) {
    if (error != null) dialog.showError(error)
    if (dialog.onPasskey != null) {
        DialogMenuRow(Icons.Default.Key, uiText(R.string.passkey_sign_in), enabled = enabled) {
            beforePasskey()
            dialog.onPasskey.invoke()
        }
    }
    if (dialog.emailDialog != null || dialog.onOpenSite != null) LoginEmailRequests(enabled, onRequest)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoginEmailRequests(enabled: Boolean, onRequest: (AccountEmailRequest) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        for (request in AccountEmailRequest.entries) {
            val label = uiText(if (request == AccountEmailRequest.Register) R.string.ui_sign_up else R.string.ui_forgot_password)
            TextButton(
                onClick = { onRequest(request) }, enabled = enabled, shape = YummyRadii.actionShape,
                modifier = Modifier.focusRing(YummyRadii.actionShape),
            ) { Text(label) }
        }
    }
}

@Composable
internal fun ProfileSwitch(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    description: String? = null,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().focusRing(YummyRadii.actionShape, enabled)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            if (description != null) {
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun ProfileError(message: String) {
    Text(
        message, Modifier.padding(vertical = YummySpacing.sm),
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
    )
}
