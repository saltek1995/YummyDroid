package me.yummydroid.app.data

import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class DownloadTitleRefreshTest {
    private fun api(body: (Request) -> String) = YummyAnimeApi(
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body(chain.request()).toResponseBody()).build()
        }.build(),
    )

    private fun title(signature: String?): String {
        val videos = if (signature == null) "" else """
            {"video_id":5,"number":"1","index":1,"data":{"player":"Player","dubbing":"Voice"},
             "iframe_url":"https://media.example.test/1.mp4?$signature"}
        """
        return """{"response":{"anime_id":4,"title":"Title","videos":[$videos]}}"""
    }

    @Test
    fun aGuestRetryBypassesCachedUrlsAndDoesNotMaskRemovalOrNetworkFailure() = runBlocking {
        val directory = Files.createTempDirectory("download-title-refresh").toFile()
        val cache = AnimeContentCacheStorage(directory)
        var requests = 0
        val repository = YummyAnimeRepository(contentCache = cache, api = api { request ->
            assertNull(request.header("Authorization"))
            when (++requests) {
                1 -> title("old")
                2 -> title("new")
                3 -> title(null)
                else -> throw IOException("lookup failed")
            }
        })
        try {
            repeat(2) {
                assertTrue(repository.getAnimeWithVideos(4).value.second.single().url.endsWith("?old"))
            }
            assertEquals(1, requests)
            assertTrue(repository.refreshDownloadTitle(4, null).second.single().url.endsWith("?new"))
            assertTrue(repository.refreshDownloadTitle(4, null).second.isEmpty())
            assertFailsWith<IOException> { repository.refreshDownloadTitle(4, null) }
            Unit
        } finally {
            cache.awaitPersistence()
            directory.deleteRecursively()
        }
    }

    @Test
    fun aChangedViewerCancelsTheLookupBeforeRequestOrAfterResponse() = runBlocking {
        val auth = AuthStorage(InMemoryPlaybackPreferences())
        auth.saveSession("token", UserProfile(12, "one", ""))
        var requests = 0
        val repository = YummyAnimeRepository(authStorage = auth, api = api { request ->
            requests++
            assertEquals("Bearer token", request.header("Authorization"))
            auth.saveSession("different", UserProfile(24, "two", ""))
            title("new")
        })
        assertFailsWith<CancellationException> { repository.refreshDownloadTitle(4, 24) }
        assertEquals(0, requests)
        assertFailsWith<CancellationException> { repository.refreshDownloadTitle(4, 12) }
        assertEquals(1, requests)
    }

    @Test
    fun offlineResumeDoesNotContactTheSite() = runBlocking {
        val repository = YummyAnimeRepository(
            isNetworkAvailable = { false },
            api = api { error("unexpected network request") },
        )
        assertFailsWith<IOException> { repository.refreshDownloadTitle(4, null) }
        Unit
    }
}
