package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.R
import me.yummydroid.app.data.ApiHttpException
import me.yummydroid.app.data.CaptchaRequiredException
import me.yummydroid.app.data.ChangePasswordResult
import me.yummydroid.app.data.ClientAccountRequests
import me.yummydroid.app.data.registerAccount
import me.yummydroid.app.data.requestPasswordReset

private enum class AccountStage { Editing, Sending, Captcha, Sent, Changed, SignInRequired, SessionUnavailable }
private enum class AccountFailure { Rejected, Captcha, RateLimited, Connection }

private val emailPattern = Regex("""[^@\s.]+(?:\.[^@\s.]+)*@[^@\s.]+(?:\.[^@\s.]+)+""")

// Each instance belongs to one open form and one viewer. Credentials are never saved in window state.
internal class ClientAccountForm(
    val mode: AccountFormMode,
    initialEmail: String = "",
    private val canSolveCaptcha: Boolean = false,
    sessionAvailable: Boolean = true,
) {
    val fields = AccountFormState(initialEmail)
    private var stage by mutableStateOf(
        if (mode == AccountFormMode.Password && !sessionAvailable) AccountStage.SessionUnavailable
        else AccountStage.Editing,
    )
    private var failure by mutableStateOf<AccountFailure?>(null)
    private var showRequired by mutableStateOf(false)
    var captchaNonce by mutableLongStateOf(0L)
        private set

    val sending get() = stage == AccountStage.Sending || stage == AccountStage.Captcha
    val canDismiss get() = mode != AccountFormMode.Password || !sending
    val sentTo get() = if (stage == AccountStage.Sent) fields.email.trim() else null
    val browserChallenge get() = failure == AccountFailure.Captcha && !canSolveCaptcha

    val completionResource get() = when (stage) {
        AccountStage.Sent -> if (mode == AccountFormMode.Register) R.string.registration_sent else R.string.registration_reset_sent
        AccountStage.Changed -> R.string.change_password_success
        AccountStage.SignInRequired -> R.string.change_password_sign_in_again
        AccountStage.SessionUnavailable -> R.string.change_password_session_unavailable
        else -> null
    }

    val errorResource get() = when (failure) {
        AccountFailure.Rejected -> mode.rejected
        AccountFailure.RateLimited -> R.string.registration_rate_limited
        AccountFailure.Captcha -> when {
            browserChallenge -> R.string.desktop_captcha_required
            mode == AccountFormMode.Password -> R.string.change_password_captcha_failed
            else -> R.string.registration_captcha_failed
        }
        AccountFailure.Connection -> if (mode == AccountFormMode.Password) R.string.change_password_unconfirmed
            else R.string.ux_connection_error
        null -> null
    }

    private fun inputError(includeRequired: Boolean) =
        if (mode == AccountFormMode.Password) fields.passwordError(includeRequired)
        else fields.emailError(mode == AccountFormMode.Register, includeRequired) {
            it.length <= 254 && emailPattern.matches(it)
        }

    val validationError get() = inputError(includeRequired = showRequired)
    val editing get() = stage == AccountStage.Editing
    private val validInput get() = inputError(includeRequired = true) == null
    val canSubmit get() = editing && validInput

    fun emailEdited() {
        showRequired = false
        failure = null
    }

    fun cancelCaptcha() {
        if (stage != AccountStage.Captcha) return
        failure = AccountFailure.Captcha
        stage = AccountStage.Editing
    }

    private suspend fun send(requests: ClientAccountRequests, captcha: String?): AccountStage? {
        val password = fields.password.text.toString()
        if (mode == AccountFormMode.Password) {
            val result = requests.changePassword(
                fields.current.text.toString(), password, captcha, accepted = fields::clearPasswords,
            )
            return when (result) {
                ChangePasswordResult.Changed -> AccountStage.Changed
                ChangePasswordResult.ChangedSignInRequired -> AccountStage.SignInRequired
                ChangePasswordResult.SessionUnavailable -> AccountStage.SessionUnavailable
                ChangePasswordResult.Rejected -> null
            }
        }
        val address = fields.email.trim()
        val accepted = if (mode == AccountFormMode.Register) {
            requests.api.registerAccount(address, fields.username, password, captcha)
        } else requests.api.requestPasswordReset(address, captcha)
        return if (accepted) AccountStage.Sent else null
    }

    private suspend fun beginSubmission(captcha: String?): Boolean {
        val expected = if (captcha == null) AccountStage.Editing else AccountStage.Captcha
        if (stage != expected) return false
        currentCoroutineContext().ensureActive()
        failure = null
        showRequired = true
        if (!validInput) {
            stage = AccountStage.Editing
            return false
        }
        stage = AccountStage.Sending
        return true
    }

    private fun handleChallenge(captcha: String?) {
        // A challenge belongs to this submission. Never loop on a rejected token.
        if (canSolveCaptcha && captcha == null) {
            stage = AccountStage.Captcha
            captchaNonce++
        } else {
            failure = AccountFailure.Captcha
        }
    }

    suspend fun submit(requests: ClientAccountRequests, captcha: String? = null) {
        if (!beginSubmission(captcha)) return
        try {
            val result = send(requests, captcha)
            currentCoroutineContext().ensureActive()
            if (result == null) failure = AccountFailure.Rejected else {
                fields.clearPasswords()
                stage = result
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: CaptchaRequiredException) {
            currentCoroutineContext().ensureActive()
            handleChallenge(captcha)
        } catch (exception: Exception) {
            currentCoroutineContext().ensureActive()
            failure = when ((exception as? ApiHttpException)?.statusCode) {
                429 -> AccountFailure.RateLimited
                400, 401, 403, 422 -> AccountFailure.Rejected
                else -> AccountFailure.Connection
            }
        } finally {
            if (stage == AccountStage.Sending) stage = AccountStage.Editing
        }
    }
}
