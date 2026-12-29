package me.yummydroid.app.data

import kotlinx.serialization.decodeFromString
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoSubscriptionApiMappingTest {
    @Test
    fun decodesLegacySingleSubscriptionResponse() {
        val body = """
            {
              "response": [
                {
                  "anime_id": 12,
                  "title": "Anime title",
                  "poster": {"medium": "https://example.test/poster.webp"},
                  "sub": {"player": "Kodik", "player_id": 123, "dubbing": "AniLibria"}
                }
              ]
            }
        """.trimIndent()

        val response = YUMMY_ANIME_API_JSON
            .decodeFromString<ApiEnvelope<List<SubscriptionDto>>>(body)
            .response
            .flatMap(SubscriptionDto::toVideoSubscriptions)

        assertEquals(1, response.size)
        assertEquals(12L, response.single().animeId)
        assertEquals("AniLibria", response.single().dubbing)
    }

    @Test
    fun mapsLegacyServerSubscriptionContract() {
        val dto = SubscriptionDto(
            animeId = 10,
            title = "Anime",
            sub = SubscriptionDataDto(
                player = "Kodik",
                playerId = 9,
                dubbing = "AniLibria",
            ),
        )

        val subscription = dto.toVideoSubscriptions().single()

        assertEquals(10L, subscription.animeId)
        assertEquals("Kodik", subscription.player)
        assertEquals(9L, subscription.playerId)
        assertEquals("AniLibria", subscription.dubbing)
        assertEquals(0L, subscription.videoId)
    }

    @Test
    fun rejectsSubscriptionWithoutServerIdentity() {
        assertNull(
            SubscriptionDto(
                animeId = 10,
                title = "Anime",
                sub = SubscriptionDataDto(),
            ).toVideoSubscriptions().singleOrNull(),
        )
    }

    @Test
    fun subscriptionRequestUsesDocumentedEndpointAndBearerToken() {
        val request = YummyAnimeApiRequestFactory(ContentLanguage.Russian).get(
            path = "/users/42/lists/6",
            params = emptyList(),
            authToken = "profile-token",
        )

        assertEquals("https://api.yani.tv/users/42/lists/6", request.url.toString())
        assertEquals("Bearer profile-token", request.header("Authorization"))
    }

    @Test
    fun notificationApiRequestsAndDecodesDocumentedSubscriptionResponse() = runBlocking {
        var capturedRequest: Request? = null
        val responseBody = """
            {
              "response": [
                {
                  "anime_id": 12,
                  "title": "Anime title",
                  "poster": {"medium": "https://example.test/poster.webp"},
                  "subs": [
                    {"subscription_id": 456, "player": "Kodik", "player_id": 123, "dubbing": "AniLibria"},
                    {"subscription_id": 789, "player": "Kodik", "player_id": 123, "dubbing": "AniDub"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    capturedRequest = chain.request()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(responseBody.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val subscriptions = YummyAnimeApiRuntime(client)
            .getVideoSubscriptions(userId = 42, token = "profile-token")

        assertEquals("/users/42/lists/6", capturedRequest?.url?.encodedPath)
        assertEquals("Bearer profile-token", capturedRequest?.header("Authorization"))
        assertEquals(listOf("AniLibria", "AniDub"), subscriptions.map { it.dubbing })
        assertEquals(listOf(456L, 789L), subscriptions.map { it.subscriptionId })
        assertTrue(subscriptions.all { it.animeId == 12L && it.videoId == 0L })
    }

    @Test
    fun subscriptionMutationsUseDocumentedEndpointAndMethods() = runBlocking {
        val capturedRequests = mutableListOf<Request>()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    capturedRequests += chain.request()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"response":{"subscribed":${chain.request().method == "PUT"}}}""".toResponseBody())
                        .build()
                },
            )
            .build()
        val api = YummyAnimeApiRuntime(client)

        assertTrue(api.subscribeVideo(videoId = 73, token = "profile-token"))
        assertTrue(api.unsubscribeVideo(videoId = 73, token = "profile-token"))

        assertEquals(listOf("PUT", "DELETE"), capturedRequests.map { request -> request.method })
        assertEquals(
            listOf("/video/73/subscribe", "/video/73/subscribe"),
            capturedRequests.map { request -> request.url.encodedPath },
        )
        assertTrue(capturedRequests.all { request ->
            request.header("Authorization") == "Bearer profile-token"
        })
    }

    @Test
    fun subscriptionMutationReturnsServerResponseInsteadOfHttpStatus() = runBlocking {
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("{\"response\":false}".toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()
        val api = YummyAnimeApiRuntime(client)

        assertEquals(false, api.subscribeVideo(videoId = 73, token = "profile-token"))
        assertEquals(false, api.unsubscribeVideo(videoId = 73, token = "profile-token"))
    }
}
