package me.yummydroid.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.delay
import me.yummydroid.app.LoginFormState
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii

@Composable
internal fun LoginFields(
    form: LoginFormState,
    loginLabel: String,
    input: AccountInputModifiers,
    enabled: Boolean = true,
    showLeadingIcons: Boolean = true,
    allowReveal: Boolean = false,
    onSubmit: () -> Unit,
) {
    AccountEmailField(
        email = form.login,
        onChange = { form.login = it },
        modifier = input.email,
        enabled = enabled,
        showLeadingIcon = showLeadingIcons,
        label = loginLabel,
    )
    AccountPasswordField(
        state = form.password,
        modifier = input.password,
        enabled = enabled,
        showLeadingIcon = showLeadingIcons,
        allowReveal = allowReveal,
        onDone = onSubmit,
    )
}

@Composable
internal fun EmailRequestFields(
    form: AccountFormState,
    registration: Boolean,
    enabled: Boolean,
    input: AccountInputModifiers,
    showPasswordIcon: Boolean = true,
    allowReveal: Boolean = false,
    onEdit: () -> Unit = {},
    onSubmit: () -> Unit,
) {
    if (!registration) Text(uiText(R.string.registration_reset_hint))
    AccountEmailField(
        email = form.email,
        onChange = { form.email = it; onEdit() },
        modifier = input.email,
        enabled = enabled,
        onDone = if (registration) null else onSubmit,
    )
    if (registration) {
        OutlinedTextField(
            value = form.username,
            colors = shelfFieldColors(),
            onValueChange = { form.username = it; onEdit() },
            enabled = enabled,
            singleLine = true,
            shape = YummyRadii.actionShape,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
            label = { Text(uiText(R.string.registration_username)) },
            modifier = input.username.fillMaxWidth(),
        )
        AccountPasswordField(
            state = form.password,
            enabled = enabled,
            modifier = input.password,
            showLeadingIcon = showPasswordIcon,
            allowReveal = allowReveal,
            onDone = onSubmit,
        )
    }
}

@Composable
internal fun ChangePasswordFields(
    form: AccountFormState,
    enabled: Boolean,
    input: AccountInputModifiers,
    showLeadingIcons: Boolean = true,
    onSubmit: () -> Unit,
) {
    AccountPasswordField(
        form.current, input.current, enabled, showLeadingIcons,
        label = uiText(R.string.change_password_current),
    )
    AccountPasswordField(
        form.password, input.password, enabled, showLeadingIcons,
        label = uiText(R.string.change_password_new),
    )
    AccountPasswordField(
        form.confirmation, input.password, enabled, showLeadingIcons,
        label = uiText(R.string.change_password_confirm), onDone = onSubmit,
    )
}

@Composable
private fun AccountEmailField(
    email: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showLeadingIcon: Boolean = false,
    label: String = uiText(R.string.ui_email),
    onDone: (() -> Unit)? = null,
) {
    OutlinedTextField(
        shape = YummyRadii.actionShape,
        colors = shelfFieldColors(),
        value = email,
        onValueChange = onChange,
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Email,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        leadingIcon = if (showLeadingIcon) ({ Icon(Icons.Default.AccountCircle, contentDescription = null) }) else null,
        label = { Text(label) },
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun AccountPasswordField(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showLeadingIcon: Boolean = true,
    allowReveal: Boolean = false,
    label: String = uiText(R.string.ui_password),
    onDone: (() -> Unit)? = null,
) {
    var reveal by remember { mutableStateOf(false) }
    val mode = passwordVisibility(reveal, allowReveal, enabled) { reveal = false }
    OutlinedSecureTextField(
        shape = YummyRadii.actionShape,
        colors = shelfFieldColors(),
        leadingIcon = if (showLeadingIcon) ({ Icon(Icons.Default.Lock, contentDescription = null) }) else null,
        state = state,
        enabled = enabled,
        textObfuscationMode = mode,
        trailingIcon = if (allowReveal) ({
            PasswordVisibilityButton(reveal, enabled) { reveal = !reveal }
        }) else null,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done,
        ),
        onKeyboardAction = { default -> if (onDone == null) default() else onDone() },
        label = { Text(label) },
        modifier = modifier.fillMaxWidth().onFocusChanged { if (!it.hasFocus) reveal = false },
    )
}

@Composable
private fun passwordVisibility(
    reveal: Boolean,
    allowReveal: Boolean,
    enabled: Boolean,
    hide: () -> Unit,
): TextObfuscationMode {
    // The dialog can lose focus independently of its parent window.
    val activeWindow = allowReveal && LocalWindowInfo.current.isWindowFocused
    if (reveal) {
        LaunchedEffect(activeWindow, enabled) {
            if (activeWindow && enabled) delay(5000)
            hide()
        }
    }
    return if (reveal && activeWindow && enabled) TextObfuscationMode.Visible else TextObfuscationMode.Hidden
}

@Composable
private fun PasswordVisibilityButton(reveal: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val hint = uiText(if (reveal) R.string.ux_hide_password else R.string.ux_show_password)
    ActionHint(hint) {
        IconButton(
            enabled = enabled,
            onClick = onClick,
            shape = YummyRadii.actionShape,
            modifier = Modifier.focusRing(YummyRadii.actionShape),
        ) {
            Icon(if (reveal) Icons.Default.VisibilityOff else Icons.Default.Visibility, hint)
        }
    }
}
