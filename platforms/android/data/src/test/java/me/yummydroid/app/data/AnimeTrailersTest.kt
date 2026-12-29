package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class AnimeTrailersTest {
    @Test
    fun trailersUseTheTitleEndpointAndKeepOnlyDistinctPlayableVideos() = runBlocking {
        val requests = mutableListOf<String>()
        val body = """
            {"response":[
                {"anime_id":7,"trailer_id":15,"player":"Player","number":"<b>Preview</b>",
                 "dubbing":" A &amp; B ","iframe_url":"//youtube.com/embed/abc_123-xyz?autoplay=1"},
                {"anime_id":7,"iframe_url":"https://youtu.be/abc_123-xyz"},
                {"anime_id":8,"iframe_url":"https://youtu.be/123456789ab"},
                {"anime_id":7,"iframe_url":"https://untrusted.test/abc","player":"YouTube"},
                {"anime_id":7,"iframe_url":"https://vk.com/video_ext.php?oid=-42&id=17&hash=private"},
                {"anime_id":7,"iframe_url":null}
            ]}
        """.trimIndent()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += "${request.method} ${request.url.encodedPath}"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val repository = YummyAnimeRepository(api = YummyAnimeApi(client))
        assertEquals(emptyList(), repository.getAnimeTrailers(0))
        assertEquals(
            listOf(
                AnimeTrailer("Preview", "A & B", "YouTube", "https://www.youtube.com/watch?v=abc_123-xyz"),
                AnimeTrailer("", "", "VK Video", "https://vkvideo.ru/video-42_17"),
            ),
            repository.getAnimeTrailers(7),
        )
        assertEquals(listOf("GET /anime/7/trailers"), requests)
    }
}
