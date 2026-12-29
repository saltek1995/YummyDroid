package me.yummydroid.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import java.net.URI
import me.yummydroid.app.data.KNOWN_YUMMY_SITE_DOMAINS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AnimeLinksTest {
    @Test
    fun shareChooserContainsPlainTextSiteLinkThatOpensById() {
        val chooser = animeShareIntent(5500)
        val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        val link = requireNotNull(send.getStringExtra(Intent.EXTRA_TEXT))

        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals("https://ru.yummyani.me/catalog/item/5500", link)
        assertEquals(AnimeOpenTarget(5500), viewIntent(link).toMainActivityRequest().animeTarget)
    }

    @Test
    fun siteAliasesOpenAnimeAndKeepNumbersInTheAlias() {
        val intent = viewIntent("http://old.yummyani.me/catalog/item/re-zero-4/?from=chat#player")

        assertEquals(AnimeOpenTarget(0, "re-zero-4"), intent.toMainActivityRequest().animeTarget)
    }

    @Test
    fun ignoresNonAnimeLinksAndViewIntentExtras() {
        val unsupportedLinks = listOf(
            "https://ru.yummyani.me.evil.test/catalog/item/5500",
            "https://ru.yummyani.me@evil.test/catalog/item/5500",
            "https://ru.yummyani.me/catalog/collection/5500",
            "https://ru.yummyani.me/catalog/item/a%2Fb",
            "https://ru.yummyani.me/catalog/item/%2e%2e",
            "https://ru.yummyani.me/catalog/item/0",
            "https://ru.yummyani.me/catalog/item/9223372036854775808",
            "file://ru.yummyani.me/catalog/item/5500",
        )
        unsupportedLinks.forEach { url ->
            val request = viewIntent(url)
                .putExtra("anime_id", 5500L)
                .putExtra("video_url", "https://example.test/video")
                .toMainActivityRequest()

            assertNull(url, request.animeTarget)
            assertNull(url, request.video)
        }
        assertEquals(
            AnimeOpenTarget(5500),
            Intent().putExtra("anime_id", 5500L).toMainActivityRequest().animeTarget,
        )
    }

    @Test
    fun arbitraryLegacyVideoExtrasNeverLaunchPlaybackEvenOnAnExplicitIntent() {
        for (action in listOf(null, Intent.ACTION_MAIN, Intent.ACTION_SEND, "other.action")) {
            for (url in listOf("https://example.test/stream", "content://private/video", "file:///private/video")) {
                val request = Intent().setAction(action)
                    .putExtra("video_url", url)
                    .putExtra("video_id", 9L)
                    .putExtra("video_anime_id", 10L)
                    .putExtra("anime_title", "Injected")
                    .toMainActivityRequest()
                assertNull(request.video)
                assertNull(request.animeTarget)
                assertEquals("", request.animeTitle)
            }
        }
    }

    @Test
    fun castSmokeFixtureIsDebugOnlyAndIgnoresInjectedIdentity() {
        val request = Intent()
            .putExtra("video_url", "https://storage.googleapis.com/shaka-demo-assets/angel-one-hls/hls.m3u8")
            .putExtra("video_anime_id", 10L)
            .putExtra("anime_title", "Injected")
            .toMainActivityRequest()
        if (BuildConfig.DEBUG) {
            assertEquals(90000L, request.video?.animeId)
            assertEquals("Cast receiver UI", request.animeTitle)
        } else {
            assertNull(request.video)
        }
    }

    @Test
    fun manifestDoesNotOfferPlaybackForExternalVideoFiles() {
        val context = RuntimeEnvironment.getApplication()
        for (url in listOf("content://videos.example/document/movie.mp4", "file:///movies/movie.mp4")) {
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse(url), "video/mp4")
                .addCategory(Intent.CATEGORY_DEFAULT)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .setPackage(context.packageName)
            assertTrue(url, context.packageManager.queryIntentActivities(intent, 0).isEmpty())
        }
    }

    @Test
    fun manifestRegistersAnimePagesOnKnownDomains() {
        val context = RuntimeEnvironment.getApplication()
        for (baseUrl in KNOWN_YUMMY_SITE_DOMAINS) {
            val host = URI(baseUrl).host
            for (scheme in listOf("http", "https")) {
                val intent = viewIntent("$scheme://$host/catalog/item/test-anime").setPackage(context.packageName)
                assertEquals(AnimeOpenTarget(0, "test-anime"), intent.toMainActivityRequest().animeTarget)
                val matches = context.packageManager.queryIntentActivities(intent, 0)
                assertEquals("$scheme://$host", listOf(MainActivity::class.java.name), matches.map { it.activityInfo.name })
            }
        }
        val collection = viewIntent("https://ru.yummyani.me/catalog/collection/5500").setPackage(context.packageName)
        assertTrue(context.packageManager.queryIntentActivities(collection, 0).isEmpty())
    }

    private fun viewIntent(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .addCategory(Intent.CATEGORY_DEFAULT)
}
