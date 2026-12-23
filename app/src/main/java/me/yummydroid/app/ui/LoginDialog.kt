package me.yummydroid.app.ui

import me.yummydroid.app.R
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.autofill.ContentType

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.filled.Lock
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.HCaptchaActivity
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii

@Composable
internal fun CaptchaChallengeEffect(
    requestNonce: Long,
    onSolved: (String) -> Unit,
    onCanceled: (String?) -> Unit,
) {
    val context = LocalContext.current
    var handledNonce by remember { mutableLongStateOf(0L) }
    val captchaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val token = result.data
            ?.getStringExtra(HCaptchaActivity.EXTRA_CAPTCHA_TOKEN)
            .orEmpty()
        if (result.resultCode == Activity.RESULT_OK && token.isNotBlank()) {
            onSolved(token)
        } else {
            onCanceled(result.data?.getStringExtra(HCaptchaActivity.EXTRA_CAPTCHA_ERROR))
        }
    }

    LaunchedEffect(requestNonce) {
        if (requestNonce > 0L && requestNonce != handledNonce) {
            handledNonce = requestNonce
            captchaLauncher.launch(Intent(context, HCaptchaActivity::class.java))
        }
    }
}

@Composable
internal fun LoginDialog(
    auth: AuthUiState,
    siteBaseUrl: String,
    onLogin: (String, String, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var login by remember { mutableStateOf("") }
    val password = remember { TextFieldState() }
    LaunchedEffect(auth.profile) {
        if (auth.profile != null) {
            onDismiss()
        }
    }

    ShelfDialog(
        icon = Icons.Default.Person,
        maxPanelWidth = 440.dp,
        onDismissRequest = onDismiss,
        title = { Text(uiText(UiStringKey.SignIn07205a)) },
        text = {
            // Focus belongs to the dialog window, not the activity behind it.
            var reveal by remember { mutableStateOf(false) }
            val activeWindow = LocalWindowInfo.current.isWindowFocused
            LaunchedEffect(activeWindow, reveal) {
                if (!activeWindow) reveal = false
                else if (reveal) {
                    kotlinx.coroutines.delay(5000)
                    reveal = false
                }
            }

            val window = currentWindowSizeDp()
            val showLeadingIcons = window.width >= 180.dp + 96.dp * LocalDensity.current.fontScale
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(
                    if (window.height < 400.dp) 2.dp else 14.dp,
                ),
            ) {
                OutlinedTextField(
                    shape = RoundedCornerShape(14.dp),
                    value = login,
                    onValueChange = { login = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Next,
                    ),
                    leadingIcon = if (showLeadingIcons) ({ Icon(Icons.Default.AccountCircle, contentDescription = null) }) else null,
                    label = { Text(uiText(UiStringKey.Email)) },
                    modifier = Modifier.semantics { contentType = ContentType.Username + ContentType.EmailAddress }
                        .navigationFocusTarget(textInput = true)
                        .fillMaxWidth()
                        .padding(1.dp),
                )
                OutlinedSecureTextField(
                    shape = RoundedCornerShape(14.dp),
                    leadingIcon = if (showLeadingIcons) ({ Icon(Icons.Default.Lock, contentDescription = null) }) else null,
                    state = password,
                    textObfuscationMode = if (reveal && activeWindow) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(
                            onClick = { reveal = !reveal },
                            shape = YummyRadii.actionShape,
                            modifier = Modifier.focusRing(YummyRadii.actionShape),
                        ) {
                            Icon(if (reveal) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                uiText(if (reveal) R.string.ux_hide_password else R.string.ux_show_password))
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    onKeyboardAction = { if (!auth.loading) onLogin(login, password.text.toString(), null) },
                    label = { Text(uiText(UiStringKey.Password)) },
                    modifier = Modifier.onFocusChanged { if (!it.hasFocus) reveal = false }
                        .semantics { contentType = ContentType.Password }
                        .navigationFocusTarget(textInput = true)
                        .fillMaxWidth()
                        .padding(1.dp),
                )
                auth.error?.let { message ->
                    InlineErrorMessage(message = message)
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(
                        onClick = {
                            context.openUrl(sitePageUrl(siteBaseUrl, "register"))
                        },
                        shape = YummyRadii.actionShape,
                        modifier = Modifier.focusRing(YummyRadii.actionShape),
                    ) {
                        Text(uiText(UiStringKey.SignUp))
                    }
                    TextButton(
                        onClick = {
                            context.openUrl(sitePageUrl(siteBaseUrl, "login/reset-password"))
                        },
                        shape = YummyRadii.actionShape,
                        modifier = Modifier.focusRing(YummyRadii.actionShape),
                    ) {
                        Text(uiText(UiStringKey.ForgotPassword))
                    }
                }
            }
        },
        confirmButton = {
            DialogActionRow {
                DialogActionButton(
                    text = uiText(UiStringKey.Cancel),
                    onClick = onDismiss,
                )
                DialogActionButton(
                    text = uiText(UiStringKey.SignIn),
                    primary = true,
                    enabled = !auth.loading,
                    loading = auth.loading,
                    onClick = { onLogin(login, password.text.toString(), null) },
                )
            }
        },
    )
}
