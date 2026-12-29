package me.yummydroid.app.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RegistrationTest {
    @Test
    fun registrationPreservesPasswordAndUsesTheRegistrationCaptchaKeyOnlyOnRetry() = runBlocking {
        var requests = 0
        val api = api { path, fields ->
            assertEquals("/users", path)
            val expected = mapOf(
                "email" to "test@example.invalid",
                "username" to "Example",
                "password" to "  test value  ",
            )
            if (++requests == 1) {
                assertEquals(expected, fields)
                420 to """{"error":"captcha"}"""
            } else {
                assertEquals(expected + ("g-recaptcha-response" to "challenge"), fields)
                200 to """{"response":{"success":true}}"""
            }
        }
        suspend fun register(captcha: String?) = api.registerAccount(
            " test@example.invalid ", " Example ", "  test value  ", captcha,
        )
        assertFailsWith<CaptchaRequiredException> { register(null) }
        assertEquals(1, requests)
        assertTrue(register("challenge"))
        assertEquals(2, requests)
    }

    @Test
    fun resetSendsOnlyEmailAndOptionalCaptchaAndChecksTheSuccessFlag() = runBlocking {
        var requests = 0
        val api = api { path, fields ->
            assertEquals("/profile/reset-password", path)
            val email = mapOf("email" to "test@example.invalid")
            if (++requests == 1) {
                assertEquals(email + ("recaptcha_response" to "challenge"), fields)
                200 to """{"response":{"success":true}}"""
            } else {
                assertEquals(email, fields)
                200 to """{"response":{"success":false}}"""
            }
        }
        assertTrue(api.requestPasswordReset(" test@example.invalid ", "challenge"))
        assertFalse(api.requestPasswordReset("test@example.invalid"))
        assertEquals(2, requests)
    }

    @Test
    fun aRejectedRequestDoesNotCreateAnAccountOrReportAnEmailSent() = runBlocking {
        val api = api { _, _ -> 400 to """{"error":"invalid input"}""" }
        val failure = assertFailsWith<ApiHttpException> {
            api.registerAccount("test@example.invalid", "Example", "test value")
        }
        assertEquals(400, failure.statusCode)
    }

    private fun api(
        respond: (String, Map<String, String>) -> Pair<Int, String>,
    ): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("POST", request.method)
            assertNull(request.header("Authorization"))
            assertNull(request.url.query)
            val body = Buffer().also { requireNotNull(request.body).writeTo(it) }.readUtf8()
            val fields = YUMMY_ANIME_API_JSON.parseToJsonElement(body).jsonObject
                .mapValues { it.value.jsonPrimitive.content }
            val (code, response) = respond(request.url.encodedPath, fields)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("test").body(response.toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }
}
