package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import okhttp3.HttpUrl.Companion.toHttpUrl

class DashManifestTest {
    private val url = "https://cdn.example/show/main.mpd?signature=private".toHttpUrl()
    private val template = """
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT5.5S">
          <BaseURL>tracks/</BaseURL>
          <Period start="PT0S">
            <AdaptationSet mimeType="video/mp4">
              <SegmentTemplate timescale="1000" duration="2000" startNumber="7"
                  initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/${'$'}Number%03d${'$'}.m4s"/>
              <Representation id="sd" height="480" bandwidth="1000000"/>
              <Representation id="hd" height="720" bandwidth="2000000"/>
            </AdaptationSet>
            <AdaptationSet contentType="audio" id="1">
              <Representation id="audio" bandwidth="128000">
                <SegmentTemplate timescale="10" initialization="a.mp4" media="${'$'}Bandwidth${'$'}-${'$'}Time${'$'}.m4s">
                  <SegmentTimeline><S t="0" d="10" r="1"/><S d="20" r="-1"/></SegmentTimeline>
                </SegmentTemplate>
              </Representation>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    @Test
    fun staticTemplatesExpandSelectedHeightAndFiniteRepeatsInTheirOwnTimescales() {
        val plan = parseDashDownloadPlan(template, url, PreferredQuality.P480)
        assertEquals(480, plan.height)
        assertEquals(5_500_000L, plan.durationUs)
        assertEquals("https://cdn.example/show/tracks/sd/init.mp4", plan.video.initUrl)
        assertEquals(listOf("007", "008", "009").map { "https://cdn.example/show/tracks/sd/$it.m4s" },
            plan.video.segments.map { it.url })
        assertEquals(listOf(0, 10, 20, 40).map { "https://cdn.example/show/tracks/128000-$it.m4s" },
            plan.audio?.segments?.map { it.url })
        assertEquals(720, parseDashDownloadPlan(template, url, PreferredQuality.Auto).height)
        assertFailsWith<IOException> { parseDashDownloadPlan(template, url, PreferredQuality.P1080) }
    }

    @Test
    fun segmentListSupportsByteRangesAndSegmentBaseDownloadsACompleteFileOnce() {
        val mpd = """
            <MPD><Period>
              <AdaptationSet contentType="video">
                <Representation height="360"><BaseURL>video.mp4</BaseURL>
                  <SegmentList><Initialization range="0-99"/>
                    <SegmentURL mediaRange="100-200"/><SegmentURL mediaRange="201-320"/>
                  </SegmentList>
                </Representation>
              </AdaptationSet>
              <AdaptationSet mimeType="audio/mp4">
                <Representation><BaseURL>sound.m4a</BaseURL>
                  <SegmentBase indexRange="500-600"><Initialization range="0-499"/></SegmentBase>
                </Representation>
              </AdaptationSet>
            </Period></MPD>
        """.trimIndent()
        val plan = parseDashDownloadPlan(mpd, url, PreferredQuality.Auto)
        assertEquals(0L..99L, plan.video.initRange)
        assertEquals(listOf(100L..200L, 201L..320L), plan.video.segments.map { it.byteRange })
        assertEquals("https://cdn.example/show/sound.m4a", plan.audio?.segments?.single()?.url)
        assertNull(plan.audio?.initUrl)
        assertFailsWith<IOException> {
            parseDashDownloadPlan(mpd.replace("100-200", "200-100"), url, PreferredQuality.Auto)
        }
    }

    @Test
    fun missingRequestedAudioCannotBeReplacedByTheOnlyRemainingTrack() {
        assertFailsWith<IOException> { parseDashDownloadPlan(template, url, PreferredQuality.P720, audioId = "other") }
        val silent = template.substringBefore("<AdaptationSet contentType=\"audio\"") + "</Period></MPD>"
        assertFailsWith<IOException> { parseDashDownloadPlan(silent, url, PreferredQuality.P720, audioId = "1") }
        val byGroup = parseDashDownloadPlan(template, url, PreferredQuality.P720, audioId = "1")
        val byTrack = parseDashDownloadPlan(template, url, PreferredQuality.P720, audioId = "audio")
        assertEquals(byGroup.audio?.initUrl, byTrack.audio?.initUrl)
    }

    @Test
    fun unsupportedVariantsDoNotDisplaceClearMp4AndMultipleVoicesNeedAnExplicitSelection() {
        val alternate = """
            <AdaptationSet mimeType="video/webm">
              <Representation height="1080" codecs="vp9"><BaseURL>alternative.webm</BaseURL></Representation>
            </AdaptationSet>
            <AdaptationSet contentType="audio" id="2" mimeType="audio/mp4">
              <Representation codecs="mp4a.40.2"><BaseURL>other.m4a</BaseURL></Representation>
            </AdaptationSet>
        """.trimIndent()
        val choices = template.replace("</Period>", "$alternate</Period>")
        assertFailsWith<IOException> { parseDashDownloadPlan(choices, url, PreferredQuality.Auto) }
        val selected = parseDashDownloadPlan(choices, url, PreferredQuality.Auto, audioId = "2")
        assertEquals(720, selected.height)
        assertEquals("https://cdn.example/show/tracks/other.m4a", selected.audio?.segments?.single()?.url)
    }

    @Test
    fun protectedDynamicUntrustedAndUnboundedPresentationsAreRejected() {
        val invalid = listOf(
            template.replace("static", "dynamic"),
            template.replace("<Period ", "<Period/><Period "),
            template.replace("<Period ", "<Period xmlns:xlink=\"http://www.w3.org/1999/xlink\" xlink:href=\"a\" "),
            template.replace("<BaseURL>", "<ContentProtection schemeIdUri=\"urn:mpeg:dash:mp4protection:2011\"/><BaseURL>"),
            template.replace("<BaseURL>", "<cenc:pssh xmlns:cenc=\"urn:mpeg:cenc:2013\"/><BaseURL>"),
            template.replace("tracks/", "https://other.example/path/"),
            template.replace("tracks/", "file:///data/local/"),
            template.replace("tracks/", "https://user@cdn.example/"),
            template.replace("tracks/", "https://cdn.example:8080/"),
            template.replace("r=\"1\"", "r=\"20000\""),
            template.replace("r=\"1\"", "r=\"-2\""),
            template.replace("duration=\"2000\"", "duration=\"0\""),
            template.replace("${'$'}Number%03d${'$'}", "${'$'}Other${'$'}"),
            template.replace("mediaPresentationDuration=\"PT5.5S\"", ""),
            """<!DOCTYPE MPD [<!ENTITY x SYSTEM "file:///nonexistent">]>""" + template,
        )
        invalid.forEachIndexed { index, mpd ->
            assertFailsWith<IOException>("manifest $index") { parseDashDownloadPlan(mpd, url, PreferredQuality.Auto) }
        }
    }

    @Test
    fun segmentListInheritsInitializationAndTimelineAndResolvesUrisAgainstTheSelectedTrack() {
        val xml = """
            <MPD><BaseURL>sources/</BaseURL><Period><BaseURL>episode/</BaseURL>
              <AdaptationSet mimeType="video/mp4">
                <SegmentList timescale="10" startNumber="3">
                  <Initialization sourceURL="../init.mp4" range="10-29"/>
                  <SegmentTimeline><S d="10" r="-1"/></SegmentTimeline>
                  <SegmentURL media="replaced.m4s"/>
                </SegmentList>
                <Representation height="720">
                  <BaseURL>720/</BaseURL><BaseURL>backup/</BaseURL>
                  <SegmentList><SegmentURL media="./first.m4s?x=1&amp;y=2"/><SegmentURL media="/last.m4s"/></SegmentList>
                </Representation>
              </AdaptationSet>
              <AdaptationSet codecs="mp4a.40.2">
                <Representation><SegmentList><SegmentURL media="full.m4a"/></SegmentList></Representation>
              </AdaptationSet>
            </Period></MPD>
        """.trimIndent()
        val plan = parseDashDownloadPlan(xml, url, PreferredQuality.P720)
        assertEquals(3L, plan.video.mediaSequence)
        assertEquals("https://cdn.example/show/sources/episode/init.mp4", plan.video.initUrl)
        assertEquals(10L..29L, plan.video.initRange)
        assertEquals(
            listOf("https://cdn.example/show/sources/episode/720/first.m4s?x=1&y=2", "https://cdn.example/last.m4s"),
            plan.video.segments.map { it.url },
        )
        assertEquals("https://cdn.example/show/sources/episode/full.m4a", plan.audio?.segments?.single()?.url)
        assertFailsWith<IOException> {
            parseDashDownloadPlan(xml.replace("r=\"-1\"", "r=\"2\""), url, PreferredQuality.P720)
        }
    }

    @Test
    fun explicitEndNumberBoundsTemplatesWithoutMpdDuration() {
        val xml = """
            <MPD><Period><AdaptationSet mimeType="video/mp4">
              <SegmentTemplate startNumber="0" endNumber="2" media="part-${'$'}Number%010d${'$'}.m4s">
                <Initialization sourceURL="init.mp4" range="0-99"/>
              </SegmentTemplate>
              <Representation height="720"><SegmentTemplate endNumber="1"/></Representation>
            </AdaptationSet></Period></MPD>
        """.trimIndent()
        val plan = parseDashDownloadPlan(xml, url, PreferredQuality.P720)
        assertNull(plan.durationUs)
        assertEquals(0L..99L, plan.video.initRange)
        assertEquals(listOf("part-0000000000.m4s", "part-0000000001.m4s"),
            plan.video.segments.map { it.url.substringAfterLast('/') })
        val override = xml.replace("endNumber=\"1\"", "endNumber=\"1\" initialization=\"new.mp4\"")
        val replaced = parseDashDownloadPlan(override, url, PreferredQuality.P720)
        assertEquals("https://cdn.example/show/new.mp4", replaced.video.initUrl)
        assertNull(replaced.video.initRange)
        listOf(
            xml.replace("endNumber=\"1\"", "endNumber=\"20000\""),
            xml.replace("endNumber=\"1\"", "endNumber=\"-1\""),
            xml.replace("Number%", "Time%"),
            xml.replace("%010d", "%099d"),
        ).forEach { invalid ->
            assertFailsWith<IOException> { parseDashDownloadPlan(invalid, url, PreferredQuality.P720) }
        }
    }

    @Test
    fun matchingPresentationOffsetsUseAbsoluteMediaTimesAcrossDifferentTimescales() {
        val xml = """
            <MPD><Period>
              <AdaptationSet mimeType="video/mp4">
                <Representation height="720">
                  <SegmentTemplate timescale="100" presentationTimeOffset="500" endNumber="4"
                      initialization="v.mp4" media="v-${'$'}Time${'$'}.m4s">
                    <SegmentTimeline><S t="500" d="150" r="-1"/><S t="800" d="100" r="-1"/></SegmentTimeline>
                  </SegmentTemplate>
                </Representation>
              </AdaptationSet>
              <AdaptationSet mimeType="audio/mp4">
                <Representation>
                  <SegmentTemplate timescale="10" presentationTimeOffset="50" initialization="a.mp4" media="a-${'$'}Time${'$'}.m4s">
                    <SegmentTimeline><S t="50" d="10" r="4"/></SegmentTimeline>
                  </SegmentTemplate>
                </Representation>
              </AdaptationSet>
            </Period></MPD>
        """.trimIndent()
        for (mpd in listOf(xml, xml.replace("<Period>", "<Period duration=\"PT5S\">"))) {
            val plan = parseDashDownloadPlan(mpd, url, PreferredQuality.Auto)
            assertEquals(listOf(500, 650, 800, 900).map { "https://cdn.example/show/v-$it.m4s" },
                plan.video.segments.map { it.url })
            assertEquals(listOf(50, 60, 70, 80, 90).map { "https://cdn.example/show/a-$it.m4s" },
                plan.audio?.segments?.map { it.url })
        }
        listOf(
            xml.replace("\"50\"", "\"60\""),
            xml.replace("t=\"800\"", "t=\"801\""),
            xml.replace("t=\"800\"", ""),
            xml.replace("endNumber=\"4\"", ""),
            xml.replace("endNumber=\"4\"", "endNumber=\"2\""),
            xml.replace("d=\"150\"", "d=\"9223372036854775807\""),
            xml.replace("<Period>", "<Period duration=\"PT6S\">"),
        ).forEach { invalid ->
            assertFailsWith<IOException> { parseDashDownloadPlan(invalid, url, PreferredQuality.Auto) }
        }
    }

    @Test
    fun initialEncoderDelayKeepsOriginalMediaTimesButDoesNotPermitGapsOrOverlaps() {
        val xml = """
            <MPD type="static" mediaPresentationDuration="PT2S"><Period>
              <AdaptationSet mimeType="video/mp4"><Representation height="180">
                <SegmentTemplate timescale="10240" initialization="v.mp4" media="v-${'$'}Time${'$'}.m4s">
                  <SegmentTimeline><S t="219" d="10240"/><S t="10459" d="10240"/></SegmentTimeline>
                </SegmentTemplate>
              </Representation></AdaptationSet>
              <AdaptationSet mimeType="audio/mp4"><Representation>
                <SegmentTemplate timescale="48000" initialization="a.mp4" media="a-${'$'}Time${'$'}.m4s">
                  <SegmentTimeline><S t="0" d="48000" r="1"/></SegmentTimeline>
                </SegmentTemplate>
              </Representation></AdaptationSet>
            </Period></MPD>
        """.trimIndent()
        val plan = parseDashDownloadPlan(xml, url, PreferredQuality.Auto)
        assertEquals(listOf("v-219.m4s", "v-10459.m4s"), plan.video.segments.map { it.url.substringAfterLast('/') })
        assertEquals(listOf("a-0.m4s", "a-48000.m4s"), plan.audio?.segments?.map { it.url.substringAfterLast('/') })
        val repeated = xml.replace("""<S t="219" d="10240"/><S t="10459" d="10240"/>""", """<S t="219" d="10240" r="-1"/>""")
        assertEquals(plan.video, parseDashDownloadPlan(repeated, url, PreferredQuality.Auto).video)
        assertEquals(2, parseDashDownloadPlan(repeated.replace("219", "1024"), url, PreferredQuality.Auto).video.segments.size)
        for (invalid in listOf(
            repeated.replace("219", "1025"),
            repeated.replace("219", "-1"),
            repeated.replace("""d="10240"""", """d="219""""),
            xml.replace("10459", "10458"),
            xml.replace("10459", "10460"),
        )) {
            assertFailsWith<IOException> { parseDashDownloadPlan(invalid, url, PreferredQuality.Auto) }
        }
    }

    @Test
    fun incompleteRepresentationsCannotForceWrongQualityOrVoice() {
        val xml = """
            <MPD><Period>
              <AdaptationSet mimeType="video/mp4">
                <Representation height="1080"><SegmentList/></Representation>
                <Representation height="720" bandwidth="999"><SegmentTemplate media="fragment"/></Representation>
                <Representation height="720" bandwidth="100"><BaseURL>good.mp4</BaseURL></Representation>
              </AdaptationSet>
              <AdaptationSet contentType="audio" id="1">
                <Representation id="eng"><BaseURL>en.m4a</BaseURL></Representation>
              </AdaptationSet>
              <AdaptationSet contentType="audio" id="2">
                <Representation id="dub"><BaseURL>dub.m4a</BaseURL></Representation>
              </AdaptationSet>
            </Period></MPD>
        """.trimIndent()
        val plan = parseDashDownloadPlan(xml, url, PreferredQuality.Auto, audioId = "dub")
        assertEquals(720, plan.height)
        assertEquals("https://cdn.example/show/good.mp4", plan.video.segments.single().url)
        assertEquals("https://cdn.example/show/dub.m4a", plan.audio?.segments?.single()?.url)
        assertFailsWith<IOException> { parseDashDownloadPlan(xml, url, PreferredQuality.P1080, audioId = "dub") }
        assertFailsWith<IOException> { parseDashDownloadPlan(xml, url, PreferredQuality.P720, audioId = "missing") }
        assertFailsWith<IOException> {
            parseDashDownloadPlan(xml.replace("id=\"dub\"", "id=\"dub\" codecs=\"opus\""), url, PreferredQuality.Auto, "dub")
        }
    }

    @Test
    fun invalidFileReferencesAndOverlappingOrOversizedRangesAreRejectedBeforeDownloading() {
        val xml = """
            <MPD><Period><AdaptationSet mimeType="video/mp4"><Representation height="720">
              <BaseURL>data.mp4</BaseURL>
              <SegmentList><Initialization range="0-9"/><SegmentURL mediaRange="10-99"/></SegmentList>
            </Representation></AdaptationSet></Period></MPD>
        """.trimIndent()
        listOf(
            xml.replace("10-99", "9-99"),
            xml.replace("10-99", "10-67108874"),
            xml.replace("10-99", "10-9223372036854775807"),
            xml.replace("<Period>", "<Period duration=\"PT4S\">").replace("<SegmentList>", "<SegmentList duration=\"1\">"),
            xml.replace("data.mp4", "dir/"),
            xml.replace("data.mp4", ""),
            xml.replace("data.mp4", "//other.example/movie.mp4"),
            xml.replace("data.mp4", "main.mpd?signature=private"),
            xml.replace("<MPD>", "<MPD xmlns:xlink=\"http://www.w3.org/1999/xlink\" xlink:href=\"other.mpd\">"),
        ).forEach { invalid ->
            assertFailsWith<IOException> { parseDashDownloadPlan(invalid, url, PreferredQuality.Auto) }
        }
    }
}
