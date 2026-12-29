package me.yummydroid.app.data

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CaptchaResponsesTest {
    private val requests = CopyOnWriteArrayList<Request>()
    private val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests.add(request)
        val challenge = requests.size == 1
        val response = when {
            challenge -> """{"error":"captcha"}"""
            request.url.encodedPath == "/users" -> """{"response":{"success":true}}"""
            else -> """{"response":true}"""
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (challenge) 420 else 200).message("Fixture").body(response.toResponseBody()).build()
    }.build())

    @Test
    fun onlyOneGetWithTheOriginalQueryAndSessionTakesTheAnswer() = runBlocking {
        suspend fun page(offset: Int = 0, token: String? = "viewer") =
            api.transport.get<Boolean>("/comments", listOf("offset" to offset.toString()), token)

        val challenge = assertFailsWith<CaptchaRequiredException> { page() }
        api.submitCaptchaResponse(challenge, "answer")
        api.transport.get<Boolean>("/notifications", authToken = "viewer")
        page(offset = 20)
        page(token = "other")
        page(token = null)
        requests.forEach { assertNull(it.url.queryParameter("recaptcha_response")) }

        List(4) { async { page() } }.awaitAll()
        assertEquals(listOf("answer"), requests.mapNotNull { it.url.queryParameter("recaptcha_response") })
        assertEquals("0", requests.last().url.queryParameter("offset"))
    }

    @Test
    fun aPostRetryPreservesTheBodyAndIgnoresOtherWritesAndBackgroundReads() = runBlocking {
        fun comment(text: String) = JsonObject(mapOf("text" to JsonPrimitive(text)))
        suspend fun post(text: String = "original", token: String = "viewer") =
            api.transport.post<Boolean, JsonObject>("/comments", comment(text), token)

        val challenge = assertFailsWith<CaptchaRequiredException> { post() }
        api.submitCaptchaResponse(challenge, "answer")
        api.transport.get<Boolean>("/notifications", authToken = "viewer")
        post(text = "edited")
        post(token = "other")
        api.transport.put<Boolean, JsonObject>("/comments", comment("original"), "viewer")
        post()
        post()

        requests.forEach { assertNull(it.url.queryParameter("recaptcha_response")) }
        val bodies = requests.filter { it.method != "GET" }.map { it.fields() }
        assertEquals(
            listOf(null, null, null, null, JsonPrimitive("answer"), null),
            bodies.map { it["recaptcha_response"] },
        )
        assertEquals(comment("original"), bodies[4] - "recaptcha_response")
        assertEquals(comment("edited"), bodies[1])
    }

    @Test
    fun registrationKeepsItsOwnCaptchaFieldAndAnExplicitAnswerIsNeverOverwritten() = runBlocking {
        suspend fun register(name: String = "fixture", answer: String? = null) =
            api.registerAccount("test@example.invalid", name, "  fixture  ", answer)
        val challenge = assertFailsWith<CaptchaRequiredException> { register() }
        api.submitCaptchaResponse(challenge, "pending")
        register("other", "explicit")
        register()
        val forms = requests.drop(1).map { it.fields() }
        assertEquals(
            listOf(JsonPrimitive("explicit"), JsonPrimitive("pending")),
            forms.map { it["g-recaptcha-response"] },
        )
        forms.forEach {
            assertNull(it["recaptcha_response"])
            assertEquals(JsonPrimitive("  fixture  "), it["password"])
        }
    }

    @Test
    fun anEmptyWriteCanRetryOnceWithOnlyTheAnswer() = runBlocking {
        suspend fun markRead() = api.markProfileNotificationsRead("viewer")
        val challenge = assertFailsWith<CaptchaRequiredException> { markRead() }
        api.submitCaptchaResponse(challenge, "answer")
        assertTrue(markRead())
        assertTrue(markRead())
        assertEquals(JsonObject(mapOf("recaptcha_response" to JsonPrimitive("answer"))), requests[1].fields())
        assertEquals(0L, requests.last().body?.contentLength())
    }

    @Test
    fun cancellationAndAnUnboundChallengeLeaveNoAnswerForTheNextRequest() = runBlocking {
        suspend fun load() = api.transport.get<Boolean>("/comments")
        val challenge = assertFailsWith<CaptchaRequiredException> { load() }
        api.submitCaptchaResponse(challenge, "cancelled")
        api.clearCaptchaResponse()
        load()
        api.submitCaptchaResponse(CaptchaRequiredException("synthetic"), "unbound")
        load()
        requests.forEach { assertNull(it.url.query) }
    }

    private fun Request.fields(): JsonObject {
        val json = Buffer().also { requireNotNull(body).writeTo(it) }.readUtf8()
        return YUMMY_ANIME_API_JSON.parseToJsonElement(json).jsonObject
    }
}
