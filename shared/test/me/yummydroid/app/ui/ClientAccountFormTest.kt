package me.yummydroid.app.ui

import androidx.compose.foundation.text.input.TextFieldState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.yummydroid.app.R
import me.yummydroid.app.data.ClientAccountRequests
import me.yummydroid.app.data.ClientPasswordSession
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class ClientAccountFormTest {
    private val requests = mutableListOf<Request>()

    private fun api(code: Int = 200, reply: () -> String): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val body = reply()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Test")
                .body((if (code == 200) """{"response":$body}""" else body).toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }

    private fun Request.json() = Json.parseToJsonElement(Buffer().also { requireNotNull(body).writeTo(it) }.readUtf8())

    private fun TextFieldState.enter(value: String) = edit { replace(0, length, value) }

    private fun passwordForm(sessionAvailable: Boolean = true) =
        ClientAccountForm(AccountFormMode.Password, sessionAvailable = sessionAvailable).apply {
            fields.current.enter(" old ")
            fields.password.enter(" new ")
            fields.confirmation.enter(" new ")
        }

    private fun accountRequests(
        api: YummyAnimeApi,
        token: String = "session",
        onApply: suspend (String?) -> Boolean = { true },
    ) = ClientAccountRequests(api) { ClientPasswordSession(token, onApply) { onApply(null) } }

    @Test
    fun registrationRequiresValidInputAndShowsEmailConfirmationWithoutStartingASession() = runBlocking {
        val form = ClientAccountForm(AccountFormMode.Register)
        val requests = accountRequests(api { """{"success":true}""" })
        form.fields.email = "invalid@"
        form.fields.username = " Tester "
        form.fields.password.enter(" secret ")
        form.submit(requests)
        assertEquals(R.string.registration_invalid_email, form.validationError)
        assertTrue(this@ClientAccountFormTest.requests.isEmpty())
        form.fields.email = " test@example.invalid "
        form.fields.username = " "
        assertFalse(form.canSubmit)
        form.submit(requests)
        assertEquals(R.string.registration_missing_username, form.validationError)
        form.fields.username = " Tester "
        assertTrue(form.canSubmit)
        repeat(2) { form.submit(requests) }
        val request = this@ClientAccountFormTest.requests.single()
        assertEquals("POST", request.method)
        assertEquals("/users", request.url.encodedPath)
        assertNull(request.url.query)
        assertNull(request.header("Authorization"))
        assertEquals(buildJsonObject {
            put("email", "test@example.invalid")
            put("username", "Tester")
            put("password", " secret ")
        }, request.json())
        assertEquals(R.string.registration_sent, form.completionResource)
        assertEquals("test@example.invalid", form.sentTo)
        assertTrue(form.fields.password.text.isEmpty())
        assertFalse(form.canSubmit)
    }

    @Test
    fun recoverySendsOnlyEmailAndReportsSuccessOnlyWhenConfirmed() = runBlocking {
        val form = ClientAccountForm(AccountFormMode.Recover)
        form.fields.email = " test@example.invalid "
        form.submit(accountRequests(api { """{"success":false}""" }))
        assertEquals(AccountFormMode.Recover.rejected, form.errorResource)
        assertNull(form.completionResource)
        assertTrue(form.canSubmit)
        form.submit(accountRequests(api { """{"success":true}""" }))
        assertNull(form.errorResource)
        assertEquals(R.string.registration_reset_sent, form.completionResource)
        assertEquals("test@example.invalid", form.sentTo)
        assertEquals(2, requests.size)
        for (request in requests) {
            assertEquals("POST", request.method)
            assertEquals("/profile/reset-password", request.url.encodedPath)
            assertNull(request.url.query)
            assertNull(request.header("Authorization"))
            assertEquals(buildJsonObject { put("email", "test@example.invalid") }, request.json())
        }
    }

    @Test
    fun passwordRequiresSessionCurrentPasswordAndMatchingNewPasswordsWithoutPatching() = runBlocking {
        val invalid = listOf(
            passwordForm(sessionAvailable = false),
            passwordForm().apply { fields.current.enter(" ") },
            passwordForm().apply { fields.current.enter(" new ") },
            passwordForm().apply { fields.confirmation.enter("new") },
        )
        val requests = accountRequests(api { error("Unexpected request") })
        for (form in invalid) {
            assertFalse(form.canSubmit)
            form.submit(requests)
        }
        assertTrue(this@ClientAccountFormTest.requests.isEmpty())
    }

    @Test
    fun losingTheSessionAfterOpeningThePasswordFormClearsTheDraftWithoutSendingIt() = runBlocking {
        val form = passwordForm()
        assertTrue(form.canSubmit)
        val service = api { error("A missing session cannot authorize a password change") }
        form.submit(ClientAccountRequests(service) { null })
        assertEquals(R.string.change_password_session_unavailable, form.completionResource)
        assertTrue(listOf(form.fields.current, form.fields.password, form.fields.confirmation).all { it.text.isEmpty() })
        assertFalse(form.canSubmit)
        form.submit(accountRequests(service, token = "other-viewer"))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun passwordChangePreservesWhitespaceAndAppliesReplacementAfterSuccess() = runBlocking {
        val form = passwordForm()
        val replacements = mutableListOf<String?>()
        form.submit(accountRequests(api { """{"success":false,"token":"ignore"}""" }) { replacements += it; true })
        assertEquals(AccountFormMode.Password.rejected, form.errorResource)
        assertTrue(form.canSubmit)
        form.submit(accountRequests(api { """{"success":true,"token":"replacement"}""" }) { replacements += it; true })
        assertEquals(listOf<String?>("replacement"), replacements)
        assertEquals(R.string.change_password_success, form.completionResource)
        assertTrue(listOf(form.fields.current, form.fields.password, form.fields.confirmation).all { it.text.isEmpty() })
        assertEquals(2, requests.size)
        for (request in requests) {
            assertEquals("PATCH", request.method)
            assertEquals("/profile/password", request.url.encodedPath)
            assertNull(request.url.query)
            assertEquals("Bearer session", request.header("Authorization"))
            assertEquals(buildJsonObject {
                put("old_password", " old ")
                put("new_password", " new ")
                put("need_json", true)
            }, request.json())
        }
    }

    @Test
    fun committedPasswordChangeDoesNotPatchAgainWhenSessionCannotBeApplied() = runBlocking {
        val replacements = mutableListOf<String?>()
        for (reply in listOf(
            """{"success":true}""", """{"success":true,"token":{}}""",
            """{"success":true,"token":"contains space"}""", """{"success":true,"token":"replacement"}""",
        )) {
            val form = passwordForm()
            repeat(2) {
                form.submit(accountRequests(api { reply }) { token ->
                    replacements += token
                    if (token != null) error("Storage unavailable")
                    false
                })
            }
            assertEquals(R.string.change_password_sign_in_again, form.completionResource)
            assertFalse(form.canSubmit)
            assertNull(form.errorResource)
        }
        assertEquals(listOf(null, null, null, "replacement"), replacements)
        assertEquals(4, requests.size)
    }

    @Test
    fun absentReplacementRequiresSignInEvenWhenStorageAcknowledgesTheChange() = runBlocking {
        val form = passwordForm()
        val replacements = mutableListOf<String?>()
        form.submit(accountRequests(api { """{"success":true}""" }) { token ->
            replacements += token
            true
        })
        assertEquals(listOf<String?>(null), replacements)
        assertEquals(R.string.change_password_sign_in_again, form.completionResource)
        assertFalse(form.canSubmit)
    }

    @Test
    fun captchaAndHttpFailuresUseSharedResourcesWithoutServerText() = runBlocking {
        val noCaptcha = ClientAccountForm(AccountFormMode.Register, canSolveCaptcha = false).apply {
            fields.email = "test@example.invalid"
            fields.username = "tester"
            fields.password.enter("secret")
        }
        noCaptcha.submit(accountRequests(api(420) { """{"error":"private server text"}""" }))
        assertEquals(R.string.desktop_captcha_required, noCaptcha.errorResource)

        val rateLimited = ClientAccountForm(AccountFormMode.Register).apply {
            fields.email = "test@example.invalid"
            fields.username = "tester"
            fields.password.enter("secret")
        }
        rateLimited.submit(accountRequests(api(429) { """{"error":"private server text"}""" }))
        assertEquals(R.string.registration_rate_limited, rateLimited.errorResource)

        for ((code, expected) in listOf(400 to R.string.registration_rejected, 500 to R.string.ux_connection_error)) {
            val form = ClientAccountForm(AccountFormMode.Register).apply {
                fields.email = "test@example.invalid"
                fields.username = "tester"
                fields.password.enter("secret")
            }
            form.submit(accountRequests(api(code) { """{"error":"private server text"}""" }))
            assertEquals(expected, form.errorResource)
            assertNull(form.completionResource)
        }
        val password = passwordForm()
        password.submit(accountRequests(api(500) { """{"error":"private server text"}""" }))
        assertEquals(R.string.change_password_unconfirmed, password.errorResource)
        assertEquals(5, requests.size)
    }

    @Test
    fun captchaCanBeSolvedAndCancelledWithoutDuplicatingTheRequest() = runBlocking {
        val form = ClientAccountForm(AccountFormMode.Recover, canSolveCaptcha = true).apply {
            fields.email = "test@example.invalid"
        }
        form.submit(accountRequests(api(420) { """{"error":"private server text"}""" }))
        assertTrue(form.sending)
        assertEquals(1L, form.captchaNonce)
        form.cancelCaptcha()
        assertEquals(R.string.registration_captcha_failed, form.errorResource)
        assertTrue(form.canSubmit)
        form.submit(accountRequests(api(420) { """{"error":"private server text"}""" }))
        form.submit(accountRequests(api { """{"success":true}""" }), captcha = "solved")
        assertEquals(R.string.registration_reset_sent, form.completionResource)
        assertEquals(3, requests.size)
        assertEquals("solved", requests.last().json().jsonObject["recaptcha_response"]?.jsonPrimitive?.content)
    }

    @Test
    fun cancellingAnInFlightPasswordChangePreventsDuplicatePatchesAndLateApply() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val api = api {
            started.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS))
            """{"success":true,"token":"late"}"""
        }
        val form = passwordForm()
        var applications = 0
        val job = launch { form.submit(accountRequests(api) { applications++; true }) }
        try {
            withTimeout(5_000) { started.await() }
            assertFalse(form.canSubmit)
            assertFalse(form.canDismiss)
            form.submit(accountRequests(api) { applications++; true })
        } finally {
            job.cancel()
            release.countDown()
            job.join()
        }
        assertTrue(job.isCancelled)
        assertTrue(form.canDismiss)
        assertEquals(1, requests.size)
        assertEquals(0, applications)
        assertNull(form.completionResource)
        assertNull(form.errorResource)
    }
}
