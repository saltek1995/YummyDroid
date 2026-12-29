package me.yummydroid.app.player

import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.data.VideoSkipKind.Ending
import me.yummydroid.app.data.VideoSkipKind.Opening
import me.yummydroid.app.data.VideoSkipSegment

class PlaybackSkipRangeTest {
    private val first = VideoSkipSegment(Opening, 10_000, 90_000)

    @Test fun stalePromptNeverSeeksBackOrAcrossAGap() {
        val range = listOf(first).playbackSkipRanges().single()
        assertEquals(null, range.seekTarget(9_999, 120_000))
        assertEquals(90_000L, range.seekTarget(10_000, 120_000))
        assertEquals(90_000L, range.seekTarget(89_999, 120_000))
        assertEquals(null, range.seekTarget(90_000, 120_000))
        assertEquals(null, range.seekTarget(91_000, 120_000))
    }

    @Test fun lateDurationClampsTheMarkerAndSeekWithoutLosingOriginalTiming() {
        val range = listOf(first).playbackSkipRanges().single()
        assertEquals(null, range.timelineFraction(0))
        assertEquals(null, range.timelineFraction(10_000))
        assertEquals(null, range.seekTarget(10_000, 0))
        assertEquals(.2f..1f, range.timelineFraction(50_000))
        assertEquals(50_000L, range.seekTarget(10_000, 50_000))
        assertEquals(0.1f..0.9f, range.timelineFraction(100_000))
        assertEquals(90_000L, range.seekTarget(10_000, 100_000))
    }

    @Test fun noJumpAcrossUnmarkedContent() {
        val next = VideoSkipSegment(Opening, 90_001, 120_000)
        assertEquals(
            listOf(PlaybackSkipRange(10_000, 90_000, setOf(first.key)), PlaybackSkipRange(90_001, 120_000, setOf(next.key))),
            listOf(next, first).playbackSkipRanges(),
        )
    }

    @Test fun overlappingAndAdjacentMarksFormOneContinuousRange() {
        val middle = VideoSkipSegment(Opening, 80_000, 120_000)
        val last = VideoSkipSegment(Opening, 120_000, 125_000)
        val nested = VideoSkipSegment(Opening, 85_000, 87_000)
        val marks = listOf(last, nested, middle, first, middle)
        assertEquals(PlaybackSkipRange(10_000, 125_000, marks.map { it.key }.toSet()), marks.playbackSkipRanges().single())
    }

    @Test fun differentKindsAndInvalidMarksCannotExtendAnOpening() {
        val ending = VideoSkipSegment(Ending, 85_000, 110_000)
        val invalid = VideoSkipSegment(Opening, -1, 150_000)
        val ranges = listOf(ending, first, invalid).playbackSkipRanges()
        assertEquals(listOf(90_000L, 110_000L), ranges.map { it.endMs })
        assertEquals(setOf(first.key), ranges.first().keys)
    }
}
