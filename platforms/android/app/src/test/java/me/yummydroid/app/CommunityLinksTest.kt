package me.yummydroid.app

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import me.yummydroid.app.data.KNOWN_YUMMY_SITE_DOMAINS
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CommunityLinksTest {
    @Test
    fun sectionLinksResolveWithoutAcceptingNavigationOrVideoExtras() {
        val links = mapOf(
            "yummydroid://schedule" to LinkedContent.Section.Schedule,
            "yummydroid://downloads" to LinkedContent.Section.Downloads,
            "yummydroid://continue" to LinkedContent.Section.ContinueWatching,
        )
        for ((base, section) in links) {
            for (url in listOf(base, "$base/")) {
                assertResolves(url)
                val request = open(url)
                assertEquals(section, request.linkedContent)
                assertNull(request.animeTarget)
                assertNull(request.video)
            }
        }
    }

    @Test
    fun profileAndLegacyCollectionLinksResolveToOnlyTheRequestedDestination() {
        for (domain in KNOWN_YUMMY_SITE_DOMAINS) {
            val link = "${domain}users/id42/?ref=share"
            assertEquals(LinkedContent.User(42), open(link).linkedContent)
            assertResolves(link)
        }
        val collection = "yummydroid://collection/71"
        assertEquals(LinkedContent.Collection(71), open(collection).linkedContent)
        assertResolves(collection)
    }

    @Test
    fun episodeLinkOnlySelectsTheMatchingVariantReturnedForThisTitle() {
        val variant = VideoVariant(
            id = 27, animeId = 42, player = "Player", dubbing = "Voice", episode = "2",
            url = "https://provider.invalid/private", index = 2, durationSeconds = null, views = 0,
        )
        val link = "https://ru.yummyani.me/catalog/item/42#yummydroid-video=27"
        assertResolves(link)
        val request = open(link)
        val target = request.linkedContent as LinkedContent.Episode
        assertEquals(LinkedContent.Episode(42, 27), target)
        assertNull(request.animeTarget)
        assertNull(request.video)
        val unrelated = listOf(variant.copy(id = 28), variant.copy(animeId = 41))
        assertNull(target.resolveVariant(unrelated))
        assertSame(variant, target.resolveVariant(unrelated + variant))
        assertEquals(AnimeOpenTarget(42), open(link.substringBefore('#')).animeTarget)
        assertEquals(AnimeOpenTarget(0, "title-2"), open("https://en.yummyani.me/catalog/item/title-2#player").animeTarget)
    }

    @Test
    fun malformedOrForeignLinksCannotNavigateViaExtrasOrInjectPlayback() {
        listOf(
            "https://ru.yummyani.me.evil.test/users/id1",
            "https://name@ru.yummyani.me/users/id1",
            "https://ru.yummyani.me:8080/users/id1",
            "http://ru.yummyani.me:443/catalog/item/9",
            "https://api.yani.tv/collection/1",
            "https://ru.yummyani.me/catalog/collection/1",
            "https://ru.yummyani.me/users/id0",
            "https://ru.yummyani.me/users/id9223372036854775808",
            "https://ru.yummyani.me/users/id1/friends",
            "https://ru.yummyani.me/users/id1%2F",
            "https://ru.yummyani.me/catalog/item/1%2F",
            "https://ru.yummyani.me/catalog/item/1#yummydroid-video=-1",
            "https://ru.yummyani.me/catalog/item/1#yummydroid-video=0",
            "https://ru.yummyani.me/catalog/item/1#yummydroid-video=9223372036854775808",
            "https://ru.yummyani.me/catalog/item/1#yummydroid-video=4&url=https://example.test/",
            "https://ru.yummyani.me/catalog/item/title-1#yummydroid-video=4",
            "yummydroid://collection.invalid/42",
            "yummydroid://user@collection/42",
            "yummydroid://collection:80/42",
            "yummydroid://collection/42?redirect=evil",
            "yummydroid://collection/42/edit",
            "yummydroid://collection/0",
            "yummydroid://collection/9223372036854775808",
            "yummydroid://collection/%31",
            "yummydroid://continue/42",
            "yummydroid://continue?profileId=7",
            "yummydroid://continue#yummydroid-video=3",
            "yummydroid://continue:80",
            "yummydroid://name@downloads/",
            "yummydroid://downloads//",
            "yummydroid://downloads/%2Fprivate",
            "yummydroid://downloads?url=file:///storage/private.mp4",
            "yummydroid://schedule.invalid",
            "yummydroid://schedule/../continue",
            "https://continue/",
            "file://ru.yummyani.me/users/id42",
        ).forEach { link ->
            val request = open(link)
            assertNull(link, request.video)
            assertNull(link, request.animeTarget)
            assertNull(link, request.linkedContent)
        }
    }

    @Test
    fun legacyPlaybackLinkResolvesWithoutTakingPlaybackOrAccountExtras() {
        val link = "yummydroid://play/42?videoId=27&positionMs=61000"
        assertResolves(link)
        val request = open(link)
        assertNull(request.animeTarget)
        assertNull(request.video)
        assertEquals(LinkedContent.Episode(42, 27, positionMs = 61_000L), request.linkedContent)
        assertResolves("yummydroid://play/42?episode=2")
    }

    @Test
    fun profileWebsiteActionExcludesTheAppItself() {
        val context = RuntimeEnvironment.getApplication()
        val website = Intent(Intent.ACTION_VIEW, Uri.parse("https://ru.yummyani.me/users/id42"))
        val chooser = externalSiteChooser(context, website)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)
        assertEquals(listOf(ComponentName(context, MainActivity::class.java)), excluded?.toList())
        assertEquals(website.data, chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.data)
    }

    private fun open(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .putExtra("anime_id", 999L)
        .putExtra("video_url", "https://example.test/injected")
        .toMainActivityRequest()

    private fun assertResolves(url: String) {
        val context = RuntimeEnvironment.getApplication()
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(context.packageName)
        val matches = context.packageManager.queryIntentActivities(view, 0)
        assertTrue(url, matches.any { it.activityInfo.name == MainActivity::class.java.name })
    }
}
