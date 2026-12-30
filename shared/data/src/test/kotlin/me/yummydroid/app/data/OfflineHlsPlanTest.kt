package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class OfflineHlsPlanTest {
    private val base = "https://cdn.example.test/show/episode/index.m3u8?manifest=private"
    private val segment = "#EXTINF:5,\npart.ts"

    private fun vod(body: String) = "#EXTM3U\n$body\n#EXT-X-ENDLIST"

    @Test
    fun singleFileDownloadFiltersExternalAudioWithoutChangingInteractivePlayback() {
        val split = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",URI="sound.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=400000,RESOLUTION=1280x720,AUDIO="dub"
            silent.m3u8
        """.trimIndent()
        val mixed = split + "\n#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=1280x720\nstandalone.m3u8"
        assertEquals(2, mixed.hlsVariants(base).size)
        assertTrue(mixed.singleFileHlsVariants(base).single().url.endsWith("/standalone.m3u8"))
        assertFailsWith<IOException> { split.singleFileHlsVariants(base) }
        val embedded = split.replace("URI=\"sound.m3u8\"", "NAME=\"Studio\"")
        assertEquals(1, embedded.singleFileHlsVariants(base).size)
    }

    @Test
    fun singleFileDownloadRequiresCompleteMediaAndRejectsGapsBeforeWriting() {
        assertEquals(1, vod(segment).completeHlsDownloadPlan(base, 0).segments.size)
        for (invalid in listOf(
            "#EXTM3U\n$segment", vod("#EXT-X-GAP\n$segment"),
            vod("$segment\n#EXT-X-DISCONTINUITY\n$segment"), vod(segment) + "\ntrailing.ts",
        )) assertFailsWith<IOException> { invalid.completeHlsDownloadPlan(base, 0) }
    }

    @Test
    fun explicitDownloadQualityCannotSilentlyUseAnotherVariantOrAnUnknownHeight() {
        val variants = listOf(
            HlsVariant(720, 1_000, "slow"),
            HlsVariant(1080, 3_000, "high"),
            HlsVariant(720, 1_500, "fast"),
        )
        val plain = DownloadQualityInfo(base)
        assertEquals("high", variants.selectDownloadVariant(PreferredQuality.Auto, plain)?.url)
        assertEquals("fast", variants.selectDownloadVariant(PreferredQuality.P720, plain)?.url)
        assertFailsWith<IOException> { variants.selectDownloadVariant(PreferredQuality.P480, plain) }
        assertFailsWith<IOException> { emptyList<HlsVariant>().selectDownloadVariant(PreferredQuality.P720, plain) }
        val single = DownloadQualityInfo(base, selected = 720, available = listOf(SourceQuality(height = 1080)))
        assertEquals(null, emptyList<HlsVariant>().selectDownloadVariant(PreferredQuality.P720, single))
        assertFailsWith<IOException> { single.requireExact(PreferredQuality.P1080) }
        assertFailsWith<IOException> { DownloadQualityInfo("$base&name=720p").requireExact(PreferredQuality.P720) }
        val file = DownloadQualityInfo("https://cdn.example/show-720p.mp4", available = single.available)
        file.requireExact(PreferredQuality.P720)
        assertFailsWith<IOException> { file.requireExact(PreferredQuality.P1080) }
    }

    @Test
    fun twoHourMovieRetainsItsDurationAcrossFractionalSegmentBoundaries() {
        val playlist = vod((0 until 864).joinToString("\n") { "#EXTINF:8.333333,\npart-$it.ts" })
        val plan = offlineHlsPlan(playlist, base)
        assertEquals(7_200_000L, plan.durationMs)
        assertEquals(plan.durationMs, plan.parts.sumOf { it.durationMs })
    }

    @Test
    fun ranksOnlyStandaloneVariantsByHeightThenPeakBandwidth() {
        val master = """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="dub",NAME="Audio",URI="dub.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=3840x2160,CODECS="avc3.4d401f,mp4a.40.2"
            changing-parameter-sets.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=3840x2160,CODECS="avc1.4d401f,mp4a.40.5"
            other-audio-profile.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=3840x2160,AUDIO="dub"
            no-audio.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080,CODECS="hvc1.1.6.L93.B0,mp4a.40.2"
            unsupported.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=1280x720,CODECS="avc1.4d401f"
            720-low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=850000,RESOLUTION=1920x1080,CLOSED-CAPTIONS=NONE
            ../1080.m3u8
            #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=750000,BANDWIDTH=1200000,RESOLUTION=1280x720,CODECS="avc1.64001f, mp4a.40.2"
            //edge.example.test/720.m3u8?token=abc
            #EXT-X-STREAM-INF:BANDWIDTH=3000000
            /unknown.m3u8
        """.trimIndent()

        assertEquals(
            listOf(
                HlsVariant(1080, 850000, "https://cdn.example.test/show/1080.m3u8", 1920),
                HlsVariant(720, 1200000, "https://edge.example.test/720.m3u8?token=abc", 1280),
                HlsVariant(720, 900000, "https://cdn.example.test/show/episode/720-low.m3u8", 1280),
                HlsVariant(null, 3000000, "https://cdn.example.test/unknown.m3u8"),
            ),
            offlineHlsVariants(master, base),
        )
        assertFailsWith<IOException> { offlineHlsPlan(master, base) }
    }

    @Test
    fun parsesFiniteTsTimelineWithSignedUrlsAndASequenceNumber() {
        val media = """
            #EXTM3U
            #EXT-X-TARGETDURATION:7
            #EXT-X-ALLOW-CACHE:YES
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXT-X-MEDIA-SEQUENCE:42
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:6.25,First
            media/42.ts?token=secret
            # a comment
            #EXTINF:4.1258,
            /43.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val plan = offlineHlsPlan("\uFEFF" + media.replace("\n", "\r\n"), base)

        assertTrue(offlineHlsVariants(media, base).isEmpty())
        assertFalse(plan.fragmentedMp4)
        assertEquals(10376L, plan.durationMs)
        assertEquals(
            listOf(
                OfflineHlsPart("https://cdn.example.test/show/episode/media/42.ts?token=secret", null, 6250),
                OfflineHlsPart("https://cdn.example.test/43.ts", null, 4126),
            ),
            plan.parts,
        )
        assertEquals(media.toHlsSingleFilePlan(base, 0).signature(), plan.signature)
        assertTrue(Regex("sha256:[0-9a-f]{64}").matches(plan.signature))
        assertNotEquals(plan.signature, offlineHlsPlan(media.replace("secret", "updated"), base).signature)
        assertNotEquals(plan.signature, offlineHlsPlan(media.replace("SEQUENCE:42", "SEQUENCE:43"), base).signature)
    }

    @Test
    fun putsTheInitRangeFirstAndResolvesImplicitOffsetsOnlyForTheSameFile() {
        val media = vod(
            """
                #EXT-X-MAP:URI="file.mp4?token=abc,def",BYTERANGE="100@0"
                #EXTINF:3.5,
                #EXT-X-BYTERANGE:200@100
                file.mp4?token=abc,def
                #EXTINF:1.75,
                #EXT-X-BYTERANGE:125
                file.mp4?token=abc,def
            """.trimIndent(),
        )
        val plan = offlineHlsPlan(media, base)
        val url = "https://cdn.example.test/show/episode/file.mp4?token=abc,def"
        assertTrue(plan.fragmentedMp4)
        assertEquals(5250L, plan.durationMs)
        assertEquals(
            listOf(
                OfflineHlsPart(url, 0L..99L, 0),
                OfflineHlsPart(url, 100L..299L, 3500),
                OfflineHlsPart(url, 300L..424L, 1750),
            ),
            plan.parts,
        )
        assertNotEquals(plan.signature, offlineHlsPlan(media.replace("100@0", "99@0"), base).signature)
        assertFailsWith<IOException> { offlineHlsPlan(media.replace("125\nfile", "125\nother"), base) }
    }

    @Test
    fun rejectsUnsupportedAndAmbiguousMasters() {
        val stream = "#EXT-X-STREAM-INF:BANDWIDTH=900000"
        for (invalid in listOf(
            stream,
            "$stream\n$stream\na.m3u8",
            "$stream\na.m3u8\nb.m3u8",
            "$stream\na.m3u8\n$segment",
            "$stream,AUDIO=\"dub\"\na.m3u8",
            "$stream,VIDEO=\"view\"\na.m3u8",
            "$stream,SUBTITLES=\"subs\"\na.m3u8",
            "$stream,CODECS=\"mp4a.40.2\"\na.m3u8",
            "$stream,CODECS=\"avc1.4d401f,opus\"\na.m3u8",
            "$stream,CODECS=\"avc1.4d401f,mp4a.40.2\na.m3u8",
            "$stream,BANDWIDTH=1\na.m3u8",
            "$stream,RESOLUTION=1920x0\na.m3u8",
            "#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"key\"\n$stream\na.m3u8",
            "$stream\na.m3u8\n".repeat(257),
        )) {
            assertFailsWith<IOException>(invalid.take(80)) { offlineHlsVariants("#EXTM3U\n$invalid", base) }
        }
    }

    @Test
    fun rejectsUnfinishedProtectedOrNonContiguousTimelines() {
        for (invalid in listOf(
            "#EXTM3U\n$segment",
            "$segment\n#EXT-X-ENDLIST",
            vod(""),
            vod("#EXT-X-PLAYLIST-TYPE:EVENT\n$segment"),
            vod("#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n$segment"),
            vod("#EXT-X-KEY:METHOD=SAMPLE-AES\n$segment"),
            vod("#EXT-X-KEY:METHOD=NONE,METHOD=AES-128\n$segment"),
            vod("#EXT-X-PART:DURATION=1,URI=\"part.ts\"\n$segment"),
            vod("#EXT-X-SKIP:SKIPPED-SEGMENTS=3\n$segment"),
            vod("#EXT-X-I-FRAMES-ONLY\n$segment"),
            vod("#EXT-X-GAP\n$segment"),
            vod("$segment\n#EXT-X-DISCONTINUITY\n$segment"),
            vod("$segment\n#EXT-X-MEDIA-SEQUENCE:3\n$segment"),
            vod("$segment\n#EXT-X-ENDLIST\n$segment"),
            vod("part.ts"),
            vod("#EXTINF:2,\n$segment"),
            vod("$segment\n#EXTINF:2,"),
            vod("#EXTINF:2,\nfile.m4s"),
            vod("#EXTINF:2,\naudio.aac"),
            vod("#EXT-X-MAP:URI=\"init.mp4\"\n$segment"),
            vod("$segment\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:2,\npart.m4s"),
            vod("#EXT-X-MAP:URI=\"a.mp4\"\n#EXT-X-MAP:URI=\"b.mp4\"\n#EXTINF:2,\npart.m4s"),
        )) {
            assertFailsWith<IOException>(invalid) { offlineHlsPlan(invalid, base) }
        }
    }

    @Test
    fun limitsRangeSizesDurationAndManifestGrowth() {
        for (duration in listOf("", "-5", "0", "0.0001", "NaN", "Infinity", "1e2", "86400.001")) {
            assertFailsWith<IOException>(duration) { offlineHlsPlan(vod("#EXTINF:$duration,\na.ts"), base) }
        }
        for (range in listOf("0@0", "1", "5@-1", "1@+2", "67108865@0", "2@9223372036854775807")) {
            assertFailsWith<IOException>(range) { offlineHlsPlan(vod("#EXTINF:3,\n#EXT-X-BYTERANGE:$range\na.ts"), base) }
        }
        val boundary = offlineHlsPlan(vod("#EXTINF:86400,\n#EXT-X-BYTERANGE:67108864@0\na.ts"), base)
        assertEquals(86400000L, boundary.durationMs)
        assertEquals(0L..67108863L, boundary.parts.single().range)
        assertFailsWith<IOException> { offlineHlsPlan(vod("#EXTINF:86400,\na.ts\n$segment"), base) }
        assertFailsWith<IOException> { offlineHlsPlan(vod("#" + "x".repeat(1048576) + "\n$segment"), base) }
        assertFailsWith<IOException> { offlineHlsPlan(vod("#EXTINF:1,\na.ts\n".repeat(20001)), base) }
    }

    @Test
    fun checksEveryResourceAndNeverEchoesCredentialsOnFailure() {
        for (url in listOf(
            "http://cdn.example.test/secret",
            "file:///secret",
            "data:text/plain,secret",
            "https://user:secret@cdn.example.test/video",
            "//user:secret@cdn.example.test/video",
            "https://@cdn.example.test/secret",
            "https://cdn.example.test/video#secret",
            "https://cdn.example.test/video?secret=%",
        )) {
            val failure = assertFailsWith<IOException> { offlineHlsPlan(vod("#EXTINF:1,\n$url"), base) }
            assertFalse("secret" in failure.stackTraceToString())
            assertFailsWith<IOException> { offlineHlsPlan(vod(segment), url) }
            assertFailsWith<IOException> {
                offlineHlsPlan(vod("#EXT-X-MAP:URI=\"$url\"\n#EXTINF:1,\npart.m4s"), base)
            }
            assertFailsWith<IOException> {
                offlineHlsVariants("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\n$url", base)
            }
        }
    }
}
