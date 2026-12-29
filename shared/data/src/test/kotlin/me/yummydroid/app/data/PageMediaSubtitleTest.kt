package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageMediaSubtitleTest {
    private val page = "https://player.test/watch/5?token=private"

    @Test
    fun htmlTracksBelongOnlyToTheFirstPlayableVideo() {
        val html = """
            <track src="outside.vtt">
            <video src="/ads/clip.mp4"><track src="ad.vtt"></video>
            <video>
              <track kind="captions" label="Signs &amp; songs" srclang="ru" src="../ru.VTT?a=1&amp;b=2">
              <source src="episode.mp4">
              <track kind="subtitles" src="//cdn.test/en.srt">
              <track src="/ru.VTT?a=1&amp;b=2">
              <track kind="metadata" src="sprites.vtt">
              <track kind="chapters" src="chapters.vtt">
            </video>
            <video src="next.mp4"><track src="next.vtt"></video>
        """
        val selected = assertNotNull(html.selectPageMedia(page, PreferredQuality.Auto))
        assertEquals("https://player.test/watch/episode.mp4", selected.selected.url)
        assertEquals(
            listOf(
                PageSubtitle("https://player.test/ru.VTT?a=1&b=2", "Signs & songs", "ru", "text/vtt"),
                PageSubtitle("https://cdn.test/en.srt", mimeType = "application/x-subrip"),
            ),
            selected.subtitles,
        )
    }

    @Test
    fun structuredTracksAreInheritedByTheSelectedQualityWithoutUsingItsSiblings() {
        val body = """{
            "preview":{"file":"sample.mp4","subtitles":["sample.vtt"]},
            "data":{"captions":["common.ass"],"sources":[
                {"file":"low.mp4","height":480,"subtitles":["low.vtt"]},
                {"file":"hd.mp4","height":720,"textTracks":[
                    {"file":"hd.ttml","language":"en","name":"English"},
                    {"src":"thumbnail.vtt","kind":"metadata"},
                    {"url":"other.m3u8","type":"audio"}
                ]}
            ]}
        }"""
        val selected = assertNotNull(body.selectPageMedia(page, PreferredQuality.P720))
        assertEquals(
            listOf(
                PageSubtitle("https://player.test/watch/hd.ttml", "English", "en", "application/ttml+xml"),
                PageSubtitle("https://player.test/watch/common.ass", mimeType = "text/x-ssa"),
            ),
            selected.subtitles,
        )
        val low = assertNotNull(body.selectPageMedia(page, PreferredQuality.P480))
        assertEquals(listOf("low.vtt", "common.ass"), low.subtitles.map { it.url.substringAfterLast('/') })
    }

    @Test
    fun encodedSubtitleListsRetainTheirDescriptor() {
        val body = """{"file":"ep.mp4","subtitle":"[{\"file\":\"ru.srt\",\"label\":\"Signs\",\"lang\":\"ru\"}]"}"""
        val media = assertNotNull(body.selectPageMedia(page, PreferredQuality.Auto))
        assertEquals(PageSubtitle("https://player.test/watch/ru.srt", "Signs", "ru", "application/x-subrip"), media.subtitles.single())
    }

    @Test
    fun explicitSubtitleMimeAllowsAnExtensionlessPathButCannotOverrideVideoOrNull() {
        val body = """{
            "file":"movie.mp4",
            "tracks":[
                {"src":"captions?id=42","type":"text/vtt; charset=utf-8"},
                {"src":"trailer.mp4","type":"text/vtt"},
                {"src":null,"type":"text/vtt"}
            ]
        }"""
        val media = assertNotNull(body.selectPageMedia(page, PreferredQuality.Auto))
        assertEquals(PageSubtitle("https://player.test/watch/captions?id=42", mimeType = "text/vtt"), media.subtitles.single())
    }

    @Test
    fun invalidTracksNeverBecomeVideoOrLeakCredentials() {
        val rejected = listOf(
            "file:///C:/x.srt", "content://local/subs.vtt", "javascript:x.vtt", "data:text/vtt,hello.vtt",
            "C:\\subs.srt", "\\\\computer\\subs.vtt", "https://user:pass@bad.test/sub.srt", "//@cdn.test/t.vtt",
            "https://localhost/a.vtt", "http://127.0.0.1/a.vtt", "https://[::1]/a.vtt", "https://a.internal/a.vtt",
            "/ads/trailer.vtt", "clip.mp4?file=x.vtt", "#caption.vtt", "https://cdn.test:65536/t.vtt",
        )
        val tags = rejected.joinToString("") { """<track src="$it">""" }
        val selected = assertNotNull("""<video src="episode.mp4">$tags</video>""".selectPageMedia(page, PreferredQuality.Auto))
        assertTrue(selected.subtitles.isEmpty())
        assertNull("""<video><track src="https://cdn.test/subs.m3u8"></video>""".selectPageMedia(page, PreferredQuality.Auto))
    }

    @Test
    fun scriptFallbackFiltersRejectedVideoAndRetainsOnlySafeSupplementalTracks() {
        val body = """<video src="/ads/clip.mp4"><track src="ad.vtt"></video>
            <script>const file = "https://cdn.test/main.webm";</script>"""
        val media = body.selectPageMedia(page, PreferredQuality.Auto) { script ->
            assertTrue("ad.vtt" !in script)
            listOf(PageSubtitle("main.vtt"), PageSubtitle("file:///C:/local.srt"), PageSubtitle("main.vtt"))
        }
        assertEquals(listOf("https://player.test/watch/main.vtt"), assertNotNull(media).subtitles.map { it.url })
    }
}
