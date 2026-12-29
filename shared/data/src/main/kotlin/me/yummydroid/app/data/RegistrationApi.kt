package me.yummydroid.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

suspend fun YummyAnimeApi.registerAccount(
    email: String,
    username: String,
    password: String,
    captchaResponse: String? = null,
): Boolean = transport.post<AccountRequestResult, RegistrationRequest>(
    path = "/users",
    body = RegistrationRequest(email.trim(), username.trim(), password, captchaResponse),
).success

suspend fun YummyAnimeApi.requestPasswordReset(
    email: String,
    captchaResponse: String? = null,
): Boolean = transport.post<AccountRequestResult, PasswordResetRequest>(
    path = "/profile/reset-password",
    body = PasswordResetRequest(email.trim(), captchaResponse),
).success

// The registration endpoint uses a different captcha key from other account requests.
@Serializable
private class RegistrationRequest(
    val email: String,
    val username: String,
    val password: String,
    @SerialName("g-recaptcha-response") val captchaResponse: String?,
)

@Serializable
private class PasswordResetRequest(
    val email: String,
    @SerialName("recaptcha_response") val captchaResponse: String?,
)

@Serializable
private class AccountRequestResult(val success: Boolean)
