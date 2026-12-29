package me.yummydroid.app.ui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.yummydroid.app.R
import me.yummydroid.app.clearPasswordInput

internal enum class AccountEmailRequest(val mode: AccountFormMode) {
    Register(AccountFormMode.Register),
    ResetPassword(AccountFormMode.Recover);

    val sitePath get() = mode.sitePath
}

internal enum class AccountFormMode(val sitePath: String) {
    Register("register"),
    Recover("login/reset-password"),
    Password("");

    val title get() = when (this) {
        Register -> R.string.ui_sign_up
        Recover -> R.string.registration_reset_title
        Password -> R.string.change_password_title
    }

    val action get() = when (this) {
        Register -> R.string.registration_create
        Recover -> R.string.registration_send_link
        Password -> R.string.change_password_title
    }

    val rejected get() = when (this) {
        Register -> R.string.registration_rejected
        Recover -> R.string.registration_reset_failed
        Password -> R.string.change_password_rejected
    }
}

internal class AccountFormState(initialEmail: String = "") {
    var email by mutableStateOf(initialEmail)
    var username by mutableStateOf("")
    val password = TextFieldState()
    val current = TextFieldState()
    val confirmation = TextFieldState()

    fun emailError(
        registration: Boolean,
        includeRequired: Boolean = true,
        validEmail: (String) -> Boolean,
    ) = when {
        (includeRequired || email.isNotBlank()) && !validEmail(email.trim()) -> R.string.registration_invalid_email
        includeRequired && registration && username.isBlank() -> R.string.registration_missing_username
        includeRequired && registration && password.text.isBlank() -> R.string.registration_missing_password
        else -> null
    }

    fun passwordError(includeRequired: Boolean = true) = when {
        includeRequired && current.text.isBlank() -> R.string.change_password_enter_current
        includeRequired && password.text.isBlank() -> R.string.change_password_enter_new
        password.text.isNotBlank() && password.text.contentEquals(current.text) -> R.string.change_password_same
        (includeRequired || confirmation.text.isNotEmpty()) && !password.text.contentEquals(confirmation.text) ->
            R.string.change_password_mismatch
        else -> null
    }

    fun clearPasswords() {
        current.clearPasswordInput()
        password.clearPasswordInput()
        confirmation.clearPasswordInput()
    }
}
