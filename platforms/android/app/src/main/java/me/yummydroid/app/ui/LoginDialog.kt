package me.yummydroid.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.HCaptchaActivity
import me.yummydroid.app.PasskeyLogin
import me.yummydroid.app.R
import me.yummydroid.app.data.YummyAnimeRepository

@Composable
internal fun CaptchaChallengeEffect(
    requestNonce: Long,
    onSolved: (String) -> Unit,
    onCanceled: (String?) -> Unit,
) {
    val context = LocalContext.current
    var launched by rememberSaveable { mutableLongStateOf(0L) }
    var handled by rememberSaveable { mutableLongStateOf(0L) }
    val captchaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) result@{ result ->
        val requested = launched
        launched = 0L
        if (requested == 0L || requested != requestNonce) return@result
        val token = result.data
            ?.getStringExtra(HCaptchaActivity.EXTRA_CAPTCHA_TOKEN)
            .orEmpty()
        if (result.resultCode == Activity.RESULT_OK && token.isNotBlank()) {
            onSolved(token)
        } else {
            onCanceled(result.data?.getStringExtra(HCaptchaActivity.EXTRA_CAPTCHA_ERROR))
        }
    }

    LaunchedEffect(requestNonce, launched) {
        if (requestNonce > 0L && requestNonce != handled && launched == 0L) {
            handled = requestNonce
            launched = requestNonce
            captchaLauncher.launch(Intent(context, HCaptchaActivity::class.java))
        }
    }
}

@Composable
internal fun LoginDialog(
    auth: AuthUiState,
    siteBaseUrl: String,
    onLogin: (String, String, Boolean) -> Unit,
    onDismiss: () -> Unit,
    onPasskeyLogin: ((PasskeyLogin) -> Unit)? = null,
    onPhoneLogin: ((Boolean) -> Unit)? = null,
    verifyPasskey: suspend (PasskeyLogin, YummyAnimeRepository?) -> Boolean = { login, repository ->
        repository != null && login.isAvailable(repository)
    },
) {
    val context = LocalContext.current
    val repository = LocalCommunity.current?.repository
    val passkey = rememberLinkedPasskey(auth, repository, onPasskeyLogin, verifyPasskey)
    LaunchedEffect(auth.profile) {
        if (auth.profile != null) onDismiss()
    }

    ProfileLoginForm(
        busy = auth.loading,
        error = auth.error,
        onLogin = onLogin,
        onPhoneLogin = onPhoneLogin,
        dialog = LoginDialogOptions(
            onDismiss = onDismiss,
            rememberLabel = uiText(R.string.saved_accounts_remember),
            loginModifier = Modifier.accountInput(ContentType.Username + ContentType.EmailAddress),
            passwordModifier = Modifier.accountInput(ContentType.Password),
            onPasskey = if (onPasskeyLogin != null && passkey != null) ({ onPasskeyLogin(passkey) }) else null,
            onOpenSite = { path -> context.openUrl(sitePageUrl(siteBaseUrl, path)) },
            emailDialog = if (repository == null) null else ({ request, email, onBack ->
                AndroidAccountDialog(repository, request.mode, siteBaseUrl, initialEmail = email, onDismiss = onBack)
            }),
            showError = { InlineErrorMessage(message = it) },
        ),
    )
}

@Composable
private fun rememberLinkedPasskey(
    auth: AuthUiState,
    repository: YummyAnimeRepository?,
    onPasskeyLogin: ((PasskeyLogin) -> Unit)?,
    verifyPasskey: suspend (PasskeyLogin, YummyAnimeRepository?) -> Boolean,
): PasskeyLogin? {
    val activity = LocalContext.current.findActivity()
    val passkey = remember(activity) {
        if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PasskeyLogin(activity) else null
    }
    val canCheck = onPasskeyLogin != null && passkey != null && auth.profile == null
    var linked by remember(passkey, repository, canCheck) { mutableStateOf(false) }
    LaunchedEffect(passkey, repository, canCheck) {
        if (canCheck) linked = verifyPasskey(passkey, repository)
    }
    return if (linked) passkey else null
}

internal fun Modifier.accountInput(type: ContentType, enabled: Boolean = true): Modifier =
    semantics { contentType = type }
        .navigationFocusTarget(enabled = enabled, textInput = true)
        .padding(1.dp)
