package me.yummydroid.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

enum class ChangePasswordResult {
    Changed,
    ChangedSignInRequired,
    Rejected,
    SessionUnavailable,
}

// Capture the checked session before the PATCH. Storage must still compare the
// credential under its own lock before replacing it. Never print credentials.
class ClientPasswordSession(
    internal val token: String,
    internal val replace: suspend (String) -> Boolean,
    internal val end: suspend () -> Unit,
)

class ClientAccountRequests(
    val api: YummyAnimeApi,
    private val passwordSession: suspend () -> ClientPasswordSession? = { null },
) {
    suspend fun changePassword(
        current: String, replacement: String, captcha: String? = null,
        accepted: () -> Unit = {},
    ): ChangePasswordResult {
        requirePasswordChange(current, replacement)
        val session = passwordSession()?.takeIf { it.token.isNotBlank() }
            ?: return ChangePasswordResult.SessionUnavailable
        val response = api.changePassword(session.token, current, replacement, captcha)
        currentCoroutineContext().ensureActive()
        if (!response.success) return ChangePasswordResult.Rejected

        // Once the site has committed, the form must never retry the PATCH.
        // Notify the storage adapter even if the server issued no usable token.
        accepted()
        val token = response.replacementToken
        val applied = try {
            if (token != null) session.replace(token) else {
                session.end()
                false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        return if (applied) ChangePasswordResult.Changed
        else ChangePasswordResult.ChangedSignInRequired
    }
}

private fun requirePasswordChange(currentPassword: String, newPassword: String) {
    require(currentPassword.isNotBlank() && newPassword.isNotBlank() && currentPassword != newPassword)
}

/** A successful change is final even when the server omits the replacement session token. */
suspend fun YummyAnimeApi.changePassword(
    authToken: String,
    currentPassword: String,
    newPassword: String,
    captchaResponse: String? = null,
): PasswordChangeResponse {
    require(authToken.isNotBlank())
    requirePasswordChange(currentPassword, newPassword)
    return transport.patch<PasswordChangeResponse, PasswordChangeRequest>(
        path = "/profile/password",
        body = PasswordChangeRequest(currentPassword, newPassword, needJson = true, captchaResponse = captchaResponse),
        authToken = authToken,
    )
}

@Serializable
private class PasswordChangeRequest(
    @SerialName("old_password") val currentPassword: String,
    @SerialName("new_password") val newPassword: String,
    @SerialName("need_json") val needJson: Boolean,
    @SerialName("recaptcha_response") val captchaResponse: String?,
)

@Serializable
class PasswordChangeResponse internal constructor(
    val success: Boolean,
    private val token: JsonElement? = null,
) {
    val replacementToken: String?
        get() = (token as? JsonPrimitive)?.takeIf { success && it.isString }?.content
            ?.takeIf { it.isNotBlank() && it.all { char -> char in '!'..'~' } }
}
