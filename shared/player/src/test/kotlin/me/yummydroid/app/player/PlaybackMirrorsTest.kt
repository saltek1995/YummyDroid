package me.yummydroid.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.data.PlaybackStreamAlternative
import me.yummydroid.app.data.ResolvedVideoStream

class PlaybackMirrorsTest {
    private val sourceFailure = PlaybackFailure(PlaybackFailureKind.SourceUnavailable)

    @Test
    fun playbackFallbackUrlsAreDeduplicatedByMediaPathAndLimited() {
        val mirrors = PlaybackMirrors(ResolvedVideoStream(
            "https://cdn.example/video/master.m3u8?token=primary", null, emptyMap(),
            alternatives = listOf(
                " https://cdn.example/video/master.m3u8?token=duplicate ",
                "https://cdn-a.example/video/master.m3u8?token=1",
                "https://cdn-b.example/video/master.m3u8?token=2",
                "https://cdn-c.example/video/master.m3u8?token=3",
                "https://cdn-d.example/video/master.m3u8?token=4",
            ).map { PlaybackStreamAlternative(it, null, emptyMap()) },
        ))

        assertEquals(
            listOf(
                "https://cdn-a.example/video/master.m3u8?token=1",
                "https://cdn-b.example/video/master.m3u8?token=2",
                "https://cdn-c.example/video/master.m3u8?token=3",
            ),
            mirrors.remaining.map { it.url },
        )
    }

    @Test
    fun skipCurrentRedirectAndKeepTheNewStreamsOwnMetadata() {
        val first = PlaybackStreamAlternative("https://a.test/p", null, emptyMap(), 720)
        val second = PlaybackStreamAlternative("https://b.test/p", "video/mp4", mapOf("Referer" to "source"), 720)
        val mirrors = PlaybackMirrors(ResolvedVideoStream("https://origin.test/p", null, emptyMap(),
            selectedVideoHeight = 720, alternatives = listOf(first, second, second.copy(url = second.url + "#t=1"))))
        val replacement = assertNotNull(mirrors.next(first.url + "?token=2", sourceFailure))
        assertEquals(second.url, replacement.url)
        assertEquals(second.headers, replacement.headers)
        assertEquals(second.mimeType, replacement.mimeType)
        assertEquals(720, replacement.selectedVideoHeight)
        assertNull(mirrors.next(second.url, sourceFailure))
    }

    @Test
    fun legacyDuplicatesCannotReintroduceWrongQualityOrAudioAndDoNotLeakCredentials() {
        val backup = PlaybackStreamAlternative("https://backup.test/a", "video/mp4", mapOf("X-Media" to "b"), 720, "ru")
        val wrongAudio = backup.copy(url = "https://other.test/audio", providerAudioId = "en")
        val wrongHeight = backup.copy(url = "https://other.test/low", videoHeight = 360)
        val legacy = "https://legacy.test/a.mpd"
        val stream = ResolvedVideoStream("https://cdn.test/a", "video/mp4",
            mapOf("Cookie" to "private", "User-Agent" to "viewer"), selectedVideoHeight = 720, providerAudioId = "ru",
            alternatives = listOf(wrongAudio, wrongHeight, backup),
            fallbackUrls = listOf(wrongAudio.url + "?new", wrongHeight.url, backup.url, "file:///local",
                "https://user@unsafe.test/a", "http://insecure.test/a", "https://other.test/360p.mp4", legacy))
        val mirrors = PlaybackMirrors(stream)
        assertEquals(listOf(backup.url, legacy), mirrors.remaining.map { it.url })
        val first = assertNotNull(mirrors.next(stream.url, sourceFailure))
        assertEquals(backup.headers, first.headers)
        assertEquals("ru", first.providerAudioId)
        assertEquals(emptyList(), first.fallbackUrls)
        val last = assertNotNull(PlaybackMirrors(first).next(first.url, sourceFailure))
        assertEquals(legacy, last.url)
        assertEquals("application/dash+xml", last.mimeType)
        assertEquals("ru", last.providerAudioId)
        assertEquals(mapOf("User-Agent" to "viewer"), last.headers)
        assertNull(PlaybackMirrors(last).next(last.url, sourceFailure))
        assertNull(PlaybackMirrors(stream.copy(url = "file:///movie.mp4")).next(null, sourceFailure))
    }

    @Test
    fun staleDecoderSessionAndRestrictedFailuresNeverConsumeAMirror() {
        val stream = ResolvedVideoStream("https://cdn.test/a", null, emptyMap(), playbackGeneration = 2,
            fallbackUrls = listOf("https://backup.test/b"))
        val mirrors = PlaybackMirrors(stream)
        for (failure in listOf(
            sourceFailure.copy(playbackGeneration = 1), sourceFailure.copy(sessionRejected = true),
            sourceFailure.copy(httpStatusCode = 403), sourceFailure.copy(httpStatusCode = 429),
            sourceFailure.copy(httpStatusCode = 503, retryAtEpochMs = 5_000L),
            PlaybackFailure(PlaybackFailureKind.PlayerError), PlaybackFailure(PlaybackFailureKind.VideoUnavailable),
            PlaybackFailure(PlaybackFailureKind.BufferingTimeout),
        )) {
            assertNull(mirrors.next(stream.url, failure))
            assertEquals(1, mirrors.remaining.size)
        }
        assertNotNull(mirrors.next(stream.url, sourceFailure.copy(playbackGeneration = 2)))
    }
}
