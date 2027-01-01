package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubtitleParsingEdgeTest {
    @Test
    fun jsonCueSettingsNormalizePlacementAndRemoveDuplicateTokens() {
        val json = """
            {
              "start_ms": 1250, "duration_ms": 750, "text": "<i>Wind</i><br/>rises",
              "cue_settings": "line:-2 position:35,5% size:80% align:RIGHT vertical:RL region:news-1 align:RIGHT"
            }
        """.trimIndent()

        assertWebVtt(
            json,
            "00:00:01.250 --> 00:00:02.000 line:-2 position:35.5% size:80% align:right vertical:rl region:news-1\nWind\nrises",
        )
    }

    @Test
    fun invalidJsonSettingsDoNotDiscardTheCueOrItsValidPlacementFields() {
        val json = """
            {
              "start": "00:02", "end": "00:04", "caption": "Side caption",
              "settings": "line:wide position:xyz size:50px align:north vertical:up region:bad! color:blue",
              "vertical": "lr", "region": "side_2", "align": "start"
            }
        """.trimIndent()

        assertWebVtt(json, "00:00:02.000 --> 00:00:04.000 vertical:lr region:side_2 align:start\nSide caption")
    }

    @Test
    fun nestedJsonKeepsDistinctTimedLinesAndIgnoresPlacementWithoutText() {
        val json = """
            {"tracks":[
              {"start":3,"duration":1,"line":"Second"},
              {"start":1,"end":2,"body":"First"},
              {"start_ms":1000,"end_ms":2000,"body":"First"},
              {"start":"bad","end":5,"text":"Missing start"},
              {"start":5,"end":4,"text":"Backwards"},
              {"start":6,"duration":0,"text":"Empty interval"},
              {"start":7,"end":8,"line":-1}
            ]}
        """.trimIndent()

        assertWebVtt(json, "00:00:01.000 --> 00:00:02.000\nFirst\n\n00:00:03.000 --> 00:00:04.000\nSecond")
    }

    @Test
    fun dfxpPreservesNativeParagraphMarkupAndUsesThePathExtension() {
        val xml = """
            <tt xmlns="http://www.w3.org/ns/ttml">
            <body><div><p begin="00:00:01.050" end="00:00:03.200"><span>Some</span><br/>text</p></div></body>
            </tt>
        """.trimIndent()
        val source = "\uFEFF" + xml.replace("\n", "\r\n")

        assertEquals(PlayableSubtitleBody(xml, "application/ttml+xml"), source.toPlayableSubtitleBody())
        assertEquals(
            PlayableSubtitleBody(xml, "application/ttml+xml", "dfxp"),
            source.toPlayableSubtitleBody(uri = "captions.DFXP?language=en#track"),
        )
    }

    @Test
    fun ttmlFallbackRejectsUntimedAndInvisibleParagraphs() {
        val xml = """
            <tt><body><div>
              <p end="00:01"></p>
              <p begin="00:01" end="bad"><br/></p>
              <p begin='00:02' end='00:04'><span>&#160;</span></p>
            </div></body></tt>
        """.trimIndent()

        assertNull(xml.toPlayableSubtitleBody(mimeType = "application/ttml+xml"))
    }

    @Test
    fun assFallbackCannotTurnTruncatedOrFormattingOnlyDialogueIntoText() {
        val ass = """
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: truncated
            Dialogue: 0,bad,0:00:02.30,Default,,0,0,0,,{\i1}
            Dialogue: 0,0:00:01.00,bad,Default,,0,0,0,,\h
            Dialogue: 0,0:00:01.00,0:00:02.30,Default,,0,0,0,,{\i1}\N\h{\i0}
        """.trimIndent()

        assertNull(ass.toPlayableSubtitleBody(uri = "captions.ass"))
    }

    @Test
    fun unmatchedOpeningBraceInAssDialogueDoesNotSwallowTheRestOfTheLine() {
        val ass = """
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:02.30,Default,,0,0,0,,{\i1}{unfinished
        """.trimIndent()

        assertEquals(PlayableSubtitleBody(ass, "text/x-ssa"), ass.toPlayableSubtitleBody())
    }

    @Test
    fun subRipConversionRecoversAfterReversedEmptyAndMalformedCues() {
        val subRip = """
            00:03,000 --> 00:02,000
            Backwards

            00:03,000 --> 00:03,000
            Zero length

            00:04,000 --> broken
            Missing end

            00:04,000 --> 00:05,000
            <i>&nbsp;</i>

            5
            00:05,2 --> 00:06,35
            Still here
        """.trimIndent()

        assertWebVtt(subRip, "00:00:05.200 --> 00:00:06.350\nStill here")
    }

    @Test
    fun overlapPlacementReservesMultilineSpaceAndReusesFreedLines() {
        val source = """
            WEBVTT

            00:00.000 --> 00:04.000 align:left
            first speaker
            second line

            00:01.000 --> 00:06.000
            second speaker

            00:04.000 --> 00:05.000
            third speaker
        """.trimIndent()

        val result = assertNotNull(source.toPlayableSubtitleBody())
        assertEquals(
            listOf(
                "00:00.000 --> 00:04.000 align:left line:-1 position:50%",
                "00:01.000 --> 00:06.000 line:-4 position:50% align:center",
                "00:04.000 --> 00:05.000 line:-1 position:50% align:center",
            ),
            result.text.lines().filter { "-->" in it },
        )
    }

    @Test
    fun headerlessWebVttSeparatesMetadataAndRejectsAnInvalidTrailingInterval() {
        val note = "NOTE language=en"
        val cue = "intro\n00:00.000 --> 00:01.000\nHello"
        val fragment = "$note\n\n$cue"

        val body = fragment.webVttCueBody()
        assertEquals(WebVttCueBody(cue, topLevelBlocks = listOf(note)), body)
        assertTrue(body.hasValidWebVttCueBlocks())
        val damaged = "$fragment\n\n00:04.000 --> 00:02.000\nReversed"
        assertFalse(damaged.webVttCueBody().hasValidWebVttCueBlocks())
    }

    private fun assertWebVtt(source: String, expectedCues: String) {
        val result = assertNotNull(source.toPlayableSubtitleBody())
        assertEquals(PlayableSubtitleBody("WEBVTT\n\n$expectedCues", "text/vtt"), result)
    }
}
