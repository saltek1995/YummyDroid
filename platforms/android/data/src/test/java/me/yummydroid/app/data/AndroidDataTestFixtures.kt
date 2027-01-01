package me.yummydroid.app.data

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

internal fun interceptedTestClient(respond: (Request) -> Response): OkHttpClient =
    OkHttpClient.Builder().addInterceptor { respond(it.request()) }.build()

internal fun Request.fixtureResponse(
    body: String,
    contentType: String? = null,
    code: Int = 200,
    message: String = if (code in 200..299) "OK" else "Error",
): Response = Response.Builder()
    .request(this)
    .protocol(Protocol.HTTP_1_1)
    .code(code)
    .message(message)
    .body(body.toResponseBody(contentType?.toMediaTypeOrNull()))
    .build()

internal fun recordedApiRepository(
    requests: MutableList<Request>,
    storage: AuthStorage? = null,
    respond: (Request) -> String,
): YummyAnimeRepository {
    val client = interceptedTestClient { request ->
        requests += request
        request.fixtureResponse("""{"response":${respond(request)}}""")
    }
    return YummyAnimeRepository(api = YummyAnimeApi(client), authStorage = storage)
}

internal fun cacheAnimeSummary(id: Long) = animeReference(id, "Test")

internal fun cacheAnimeDetails(id: Long, episodeAired: Int) = cacheAnimeSummary(id).copy(
    title = "Anime",
    status = "ongoing",
    type = "TV",
    episodeAired = episodeAired,
    episodeCount = 12,
).offlineDetails()
