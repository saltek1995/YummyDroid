package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerTouchGesturesTest {
    @Test
    fun holdSpeedsUpIncludingFromMaximumSavedSpeed() {
        assertEquals(2f, holdPlaybackSpeed(1f, 0f))
        assertEquals(2.5f, holdPlaybackSpeed(2f, 0f))
        assertEquals(2f, holdPlaybackSpeed(1f, 0.01f))
        assertEquals(2.25f, holdPlaybackSpeed(1f, 0.05f))
        assertEquals(1.75f, holdPlaybackSpeed(1f, -0.05f))
        assertEquals(4f, holdPlaybackSpeed(1f, 1f))
        assertEquals(0.5f, holdPlaybackSpeed(1f, -1f))
    }

    @Test
    fun onlyEmulatedGoldfishAvcChangesAutomaticDecoderPreference() {
        assertEquals(true, preferAndroidAvc("c2.goldfish.h264.decoder"))
        assertEquals(false, preferAndroidAvc("c2.goldfish.hevc.decoder"))
        assertEquals(false, preferAndroidAvc("c2.android.avc.decoder"))
        assertEquals(false, preferAndroidAvc(null))
    }

    @Test
    fun scrubIsRelativeToInitialPositionAndClampsAtBothEnds() {
        assertEquals(90_000L, dragSeekPosition(60_000, 1_300_000, 0.25f))
        assertEquals(30_000L, dragSeekPosition(60_000, 1_300_000, -0.25f))
        assertEquals(0L, dragSeekPosition(10_000, null, -1f))
        assertEquals(30_500L, dragSeekPosition(25_000, 30_500, 1f))
        assertEquals(62_000L, dragSeekPosition(2_000, null, 0.5f))
        assertEquals(5_000L, dragSeekPosition(2_000, 12_000, 0.25f))
    }
}
