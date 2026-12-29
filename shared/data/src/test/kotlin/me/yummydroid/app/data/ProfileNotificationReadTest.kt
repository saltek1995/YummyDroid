package me.yummydroid.app.data

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ProfileNotificationReadTest {
    @Test
    fun bothEndpointsRespectNegativeReceiptsAndSupportEmptySuccess() = runBlocking {
        for ((body, expected) in listOf(
            """{"response":false}""" to false, "false" to false,
            """{"response":true}""" to true, "true" to true, "" to true,
        )) {
            val api = api(if (body.isEmpty()) 204 else 200, body)
            assertEquals(expected, api.markProfileNotificationRead(9, "session"))
            assertEquals(expected, api.markProfileNotificationsRead("session"))
        }
    }

    @Test
    fun captchaStillUsesTheSessionRetryPath() = runBlocking {
        val api = api(420, """{"error":"captcha"}""")
        assertFailsWith<CaptchaRequiredException> { api.markProfileNotificationsRead("session") }
        Unit
    }

    private fun api(status: Int, body: String) = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        assertEquals("POST", request.method)
        assertEquals("Bearer session", request.header("Authorization"))
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(status).message("Fixture").body(body.toResponseBody()).build()
    }.build())
}
