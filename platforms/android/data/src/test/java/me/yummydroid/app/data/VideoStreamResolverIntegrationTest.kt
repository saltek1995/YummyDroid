package me.yummydroid.app.data

import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class VideoStreamResolverIntegrationTest {
    @Test
    fun externalProviderDoesNotProbeSiteDomains() = runBlocking {
        val requestedUrls = mutableListOf<String>()
        val resolver = SiteDomainResolver(
            client = interceptedTestClient { request ->
                requestedUrls += request.url.toString()
                request.fixtureResponse("", "text/plain")
            },
            candidates = listOf("https://one.example.test/", "https://two.example.test/"),
        )

        val baseUrls = resolver.orderedBaseUrlsFor("https://kodikplayer.com/season/14")

        assertEquals(listOf("https://one.example.test/"), baseUrls)
        assertEquals(emptyList(), requestedUrls)
    }

    @Test
    fun failedPlaybackNeverTriesAnotherSiteOriginOrChangesTheCatalogDomain() = runBlocking {
        val requestedUrls = mutableListOf<String>()
        val siteDomainResolver = siteDomainResolver()
        val resolver = VideoStreamResolver(
            context = null,
            siteDomainResolver = siteDomainResolver,
            client = interceptedTestClient { request ->
                val url = request.url.toString()
                requestedUrls += url
                when (url) {
                    FIRST_PLAYER_URL -> request.fixtureResponse("failed", "text/plain", code = 500)
                    SECOND_PLAYER_URL -> request.fixtureResponse(STATIC_PLAYER_PAGE, "text/html")
                    STREAM_URL -> request.fixtureResponse(HLS_MANIFEST, "application/x-mpegURL")
                    else -> request.fixtureResponse("missing", "text/plain", code = 404)
                }
            },
        )

        assertFailsWith<java.io.IOException> { resolver.resolve(video("/player/14")) }
        assertEquals(listOf(FIRST_PLAYER_URL), requestedUrls)
        assertEquals("https://one.example.test/", siteDomainResolver.cachedOrDefaultBaseUrl())
    }

    @Test
    fun cancellationStopsDomainFailoverAndDoesNotPoisonDomainState() {
        val requestedUrls = mutableListOf<String>()
        val cancellation = CancellationException("cancelled")
        val siteDomainResolver = siteDomainResolver()
        val resolver = VideoStreamResolver(
            context = null,
            siteDomainResolver = siteDomainResolver,
            client = interceptedTestClient { request ->
                val url = request.url.toString()
                requestedUrls += url
                if (url == FIRST_PLAYER_URL) throw cancellation
                request.fixtureResponse(STATIC_PLAYER_PAGE, "text/html")
            },
        )

        assertFailsWith<CancellationException> {
            runBlocking { resolver.resolve(video("/player/14")) }
        }

        assertTrue(FIRST_PLAYER_URL in requestedUrls)
        assertFalse(SECOND_PLAYER_URL in requestedUrls)
        assertEquals("https://one.example.test/", siteDomainResolver.cachedOrDefaultBaseUrl())
    }

    private fun siteDomainResolver(): SiteDomainResolver {
        return SiteDomainResolver(
            client = interceptedTestClient { request -> request.fixtureResponse("", "text/plain") },
            candidates = listOf("https://one.example.test/", "https://two.example.test/"),
        )
    }

    private fun video(url: String): VideoVariant {
        return VideoVariant(
            id = 1,
            animeId = 5500,
            player = "Generic",
            dubbing = "AniLibria",
            episode = "14",
            url = url,
            index = 14,
            durationSeconds = 1_400,
            views = 1,
        )
    }

    private companion object {
        const val FIRST_PLAYER_URL = "https://one.example.test/player/14"
        const val SECOND_PLAYER_URL = "https://two.example.test/player/14"
        const val STREAM_URL = "https://cdn.example.test/video/720p/master.m3u8"
        const val STATIC_PLAYER_PAGE =
            """{"file":"https://cdn.example.test/video/720p/master.m3u8"}"""
        val HLS_MANIFEST = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=1280x720
            chunklist_720.m3u8
        """.trimIndent()
    }
}
