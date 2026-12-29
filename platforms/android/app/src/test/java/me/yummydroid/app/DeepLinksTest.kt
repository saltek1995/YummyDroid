package me.yummydroid.app

import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepLinksTest {
    private val video = VideoVariant(
        id = 27L, animeId = 42L, player = "Player", dubbing = "Alpha", episode = "2",
        url = "https://provider.invalid/private", index = 2, durationSeconds = 120, views = 0,
    )

    @Test
    fun acceptsEarlierPlaybackLinksWithOrWithoutPosition() {
        val link = "yummydroid://play/42?videoId=27"
        assertEquals(LinkedContent.Episode(42, 27), requestForAppLink(link).linkedContent)
        assertEquals(LinkedContent.Episode(42, 27, positionMs = 61_000L), requestForAppLink("$link&positionMs=61000").linkedContent)
        assertEquals(
            LinkedContent.Episode(42, episode = "2.5", positionMs = 0L),
            requestForAppLink("yummydroid://play/42/?positionMs=0&episode=2.50").linkedContent,
        )
    }

    @Test
    fun rejectsMalformedIdsAmbiguousFieldsForeignAuthoritiesAndCommands() {
        val invalid = listOf(
            "yummydroid://play", "yummydroid://play/1", "yummydroid://play/1?positionMs=1",
            "yummydroid://play/0?videoId=2", "yummydroid://play/-1?videoId=2",
            "yummydroid://play/9223372036854775808?videoId=2", "yummydroid://play/%31?episode=2",
            "yummydroid://play/1/../2?videoId=2", "yummydroid://play/1%2F2?videoId=2",
            "yummydroid://play.invalid/1?episode=2", "yummydroid://play:82/1?episode=2",
            "yummydroid://user@play/1?episode=2", "yummydroid://play/1?episode=2#fragment",
            "https://play/1?episode=2", "file://play/1?episode=2",
        ) + listOf(
            "videoId=0", "videoId=9223372036854775808", "videoId=2&videoId=2", "videoId=1&episode=2",
            "episode=2&episode=3", "episode=-2", "episode=2.3.4", "episode=0", "episode=2&", "episode=2%26url",
            "episode=1&positionMs=1&positionMs=1", "episode=2&positionMs=-1", "episode=2&positionMs=86400001",
            "episode=2&positionMs=9223372036854775807", "videoId=3&url=https://evil.invalid/",
            "videoId=3&url=file:///storage/private", "videoId=3&access_token=secret", "videoId=3&profileId=5",
            "videoId=3&watched=true", "videoId=3&download=true", "videoId=3&redirect=other",
        ).map { "yummydroid://play/1?$it" }
        invalid.forEach { link ->
            val request = requestForAppLink(link)
            assertNull(link, request.video)
            assertNull(link, request.animeTarget)
            assertNull(link, request.linkedContent)
        }
    }

    @Test
    fun exactVideoNeverFallsBackToAnotherVoiceOrUnrelatedTitle() {
        val target = LinkedContent.Episode(42, 27)
        val unrelated = listOf(video.copy(animeId = 43), video.copy(id = 28, dubbing = "Beta"))
        assertTrue(target.resolveVariants(unrelated, offline = false).isEmpty())
        assertTrue(target.resolveVariants(listOf(video), offline = true).isEmpty())
        assertTrue(target.resolveVariants(listOf(video.copy(url = "")), offline = false).isEmpty())
        val local = video.copy(localPlaybackUrl = "content://offline/27")
        assertEquals(listOf(local), target.resolveVariants(unrelated + local, offline = true))
    }

    @Test
    fun episodeNumberOffersOnlyPlayableVoicesOfThatEpisodeAndCollapsesMirrors() {
        val target = LinkedContent.Episode(42, episode = "2")
        val beta = video.copy(id = 28, episode = "02", dubbing = "Beta", localPlaybackUrl = "content://offline/28")
        val variants = listOf(
            video, beta, video.copy(id = 29, player = "Mirror"), video.copy(id = 30, episode = "2.5"),
            video.copy(id = 31, animeId = 43, dubbing = "Other"), video.copy(id = 32, dubbing = "Empty", url = ""),
        )
        assertEquals(listOf("Alpha", "Beta"), target.resolveVariants(variants, false).map { it.dubbing })
        assertEquals(listOf(beta), target.resolveVariants(variants, true))
        assertEquals(listOf(30L), target.copy(episode = "2.5").resolveVariants(variants, false).map { it.id })
    }

    @Test
    fun onlyAValidatedExternalWatchPageCanLeaveTheApp() {
        val target = LinkedContent.Episode(42, 27)
        val untrusted = video.copy(player = "YouTube", url = "https://player.invalid/redirect")
        val youtube = untrusted.copy(url = "https://www.youtube.com/embed/abcdefghijk")
        assertTrue(target.resolveVariants(listOf(untrusted), false).isEmpty())
        assertEquals(listOf(youtube), target.resolveVariants(listOf(youtube), false))
        assertNull(youtube.linkPositionMs(8_000L))
    }

    @Test
    fun playbackPositionsRespectTheDurationAndDoNotSeekPastTheEnd() {
        assertEquals(115_000L, video.linkPositionMs(800_000L))
        assertEquals(80_000L, video.copy(durationSeconds = null).linkPositionMs(80_000L))
        assertNull(video.copy(durationSeconds = 4).linkPositionMs(15_000L))
        assertNull(video.linkPositionMs(0L))
        assertNull(video.linkPositionMs(Long.MAX_VALUE))
    }
}
