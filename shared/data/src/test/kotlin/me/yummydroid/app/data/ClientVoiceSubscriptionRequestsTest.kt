package me.yummydroid.app.data

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class ClientVoiceSubscriptionRequestsTest {
    @Test
    fun incompleteTitleRetainsThePlayerAndDoesNotDiscardOtherSubscriptions() = runBlocking {
        val requests = mutableListOf<String>()
        val rows = api(503, requests).resolvedVideoSubscriptions(42, "session")
        assertEquals(listOf("/users/42/lists/6", "/anime/7"), requests)
        assertEquals(listOf(7L, 8L), rows.map { it.animeId })
        assertEquals(3L, rows.first().playerId)
        assertEquals(91L, rows.last().subscriptionId)
    }

    @Test
    fun optionalDetailsCanRemainUnresolvedOnCaptchaButNeverOnAccountRejection() = runBlocking {
        val challenged = api(420)
        val partial = challenged.resolvedVideoSubscriptions(42, "session")
        assertEquals(listOf(7L, 8L), partial.map { it.animeId })
        for (code in listOf(401, 403)) {
            val failure = assertFailsWith<ApiHttpException> {
                api(code).resolvedVideoSubscriptions(42, "session")
            }
            assertEquals(code, failure.statusCode)
        }
    }

    private fun api(detailStatus: Int, requests: MutableList<String> = mutableListOf()): YummyAnimeApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            requests += path
            assertEquals("Bearer session", request.header("Authorization"))
            val (code, body) = when (path) {
                "/users/42/lists/6" -> 200 to """{"response":[
                    {"anime_id":7,"subs":[{"player_id":3},{"player_id":3}]},
                    {"anime_id":8,"sub":{"subscription_id":91,"player_id":4}}
                ]}"""
                "/anime/7" -> detailStatus to """{"error":"unavailable"}"""
                else -> error("Unexpected request $path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("Fixture").body(body.toResponseBody()).build()
        }.build()
        return YummyAnimeApi(client)
    }
}
