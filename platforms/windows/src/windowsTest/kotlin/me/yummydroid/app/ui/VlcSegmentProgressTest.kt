package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.parseDashDocument
import okhttp3.HttpUrl.Companion.toHttpUrl

class VlcSegmentProgressTest {
    private val source = "https://media.example.test/v/playlist".toHttpUrl()
    private val progress = VlcSegmentProgress(720)

    @Test fun onlyCompleteRangesInTheCurrentGenerationCount() {
        val segment = checkNotNull(source.resolve("movie.mp4"))
        progress.hls("""
            #EXTM3U
            #EXT-X-MAP:URI="movie.mp4",BYTERANGE="100@0"
            #EXTINF:4.125,
            #EXT-X-BYTERANGE:200@100
            movie.mp4
            #EXTINF:4.125,
            #EXT-X-BYTERANGE:200
            movie.mp4
            #EXT-X-ENDLIST
        """.trimIndent(), source, source)
        val old = progress.generation
        progress.seek()
        fun deliver(range: String, bytes: Long, generation: Long = progress.generation) =
            progress.delivered(segment, generation, VlcSegmentDelivery(206, "bytes $range/500", bytes))
        deliver("0-99", 100)
        deliver("100-299", 200, old)
        deliver("100-299", 120)
        deliver("300-499", 200)
        assertNull(progress.throughMs(0))
        deliver("100-299", 200)
        assertEquals(8_250L, progress.throughMs(0))
        assertNull(progress.throughMs(8_250))
    }

    @Test fun liveOrRepeatedSegmentsDoNotInventARange() {
        val segment = checkNotNull(source.resolve("part.ts"))
        val live = "#EXTM3U\n#EXTINF:5,\npart.ts\n"
        progress.hls(live, source, source)
        progress.delivered(segment, 0, VlcSegmentDelivery(200, null, 10))
        assertNull(progress.throughMs(0))
        progress.hls(live + "#EXTINF:5,\npart.ts\n#EXT-X-ENDLIST", source, source)
        progress.delivered(segment, 0, VlcSegmentDelivery(200, null, 10))
        assertNull(progress.throughMs(0))
    }

    @Test fun incompleteOrInvalidResponsesDoNotCountAsWholeSegments() {
        val segment = checkNotNull(source.resolve("part.ts"))
        progress.hls("#EXTM3U\n#EXTINF:5,\npart.ts\n#EXT-X-ENDLIST", source, source)
        val rejected = listOf(
            VlcSegmentDelivery(200, null, 0),
            VlcSegmentDelivery(206, null, 10),
            VlcSegmentDelivery(206, "bytes 9-0/10", 10),
            VlcSegmentDelivery(206, "bytes 0-9/10", 9),
            VlcSegmentDelivery(206, "bytes 0-9/*", 10),
            VlcSegmentDelivery(416, "bytes 0-9/10", 10),
        )
        for (delivery in rejected) {
            progress.delivered(segment, progress.generation, delivery)
            assertNull(progress.throughMs(0), delivery.toString())
        }
        progress.delivered(segment, progress.generation, VlcSegmentDelivery(206, "bytes 0-9/10", 10))
        assertEquals(5_000L, progress.throughMs(0))
    }

    @Test fun staticDashCountsOnlyWholeSelectedSegments() {
        val document = parseDashDocument("""
            <MPD type="static" mediaPresentationDuration="PT6S"><Period>
              <AdaptationSet mimeType="video/mp4">
                <SegmentTemplate duration="3" initialization="init.mp4" media="${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"/>
                <Representation id="sd" height="480" bandwidth="1000000"/>
                <Representation id="hd" height="720" bandwidth="2000000"/>
              </AdaptationSet>
            </Period></MPD>
        """.trimIndent())
        progress.dash(document, source)
        val first = checkNotNull(source.resolve("hd-1.m4s"))
        progress.delivered(checkNotNull(source.resolve("sd-1.m4s")), 0, VlcSegmentDelivery(200, null, 50))
        progress.delivered(first, 0, VlcSegmentDelivery(206, "bytes 0-19/50", 20))
        assertNull(progress.throughMs(0))
        progress.delivered(first, 0, VlcSegmentDelivery(206, "bytes 0-49/50", 50))
        assertEquals(3_000L, progress.throughMs(1_500))
    }
}
