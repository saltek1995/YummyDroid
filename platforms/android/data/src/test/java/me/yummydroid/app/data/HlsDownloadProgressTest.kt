package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals

class HlsDownloadProgressTest {
    @Test
    fun progressUsesCompletedSegmentFractionAndSessionSpeed() {
        val progress = SegmentDownloadProgress(
            segmentCount = 4,
            qualityTitle = "1080p",
            voiceTitle = "Voice",
        ).snapshot(
            completedSegments = 2f,
            downloadedBytes = 8_000L,
            sessionDownloadedBytes = 3_000L,
            elapsedMs = 2_000L,
        )

        assertEquals(0.5f, progress.fraction)
        assertEquals(8_000L, progress.downloadedBytes)
        assertEquals(-1L, progress.totalBytes)
        assertEquals(1_500L, progress.bytesPerSecond)
        assertEquals("1080p", progress.qualityTitle)
        assertEquals("Voice", progress.voiceTitle)
    }

    @Test
    fun fractionAndElapsedTimeAreSafelyBounded() {
        val progress = SegmentDownloadProgress(4, "Auto", "Voice")
        assertEquals(1f, progress.snapshot(5f, 0, 10, 0).fraction)
        assertEquals(0.375f, progress.snapshot(1.5f, 0, 10, 0).fraction)
        val empty = SegmentDownloadProgress(0, "Auto", "Voice").snapshot(1f, 0, 10, 0)
        assertEquals(10_000L, empty.bytesPerSecond)
        assertEquals(0f, empty.fraction)
    }
}
