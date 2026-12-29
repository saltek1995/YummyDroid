package me.yummydroid.app

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

internal fun hasLoginCredentials(login: String, password: CharSequence): Boolean =
    login.isNotBlank() && password.isNotBlank()

internal fun TextFieldState.clearPasswordInput() {
    clearText()
    undoState.clearHistory()
}

internal class LoginFormState {
    var login by mutableStateOf("")
    val password = TextFieldState()
    val complete get() = hasLoginCredentials(login, password.text)

    fun submit(enabled: Boolean, onLogin: (String, String) -> Unit) {
        if (!enabled || !complete) return
        onLogin(login.trim(), password.text.toString())
    }
}

@Composable
internal fun rememberLoginForm(): LoginFormState {
    // Keep credentials local to this dialog and out of saved window state.
    val form = remember { LoginFormState() }
    DisposableEffect(form) { onDispose { form.password.clearPasswordInput() } }
    return form
}
