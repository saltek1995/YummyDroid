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
    fun isolatedUnderrunsAndDisplayFrameSkippingKeepRequestedSpeed() {
        assertEquals(4f, sustainableHoldSpeed(4f, 1_000L, 58, 38, 1))
        assertEquals(4f, sustainableHoldSpeed(4f, 1_000L, 30, 66, 0))
        assertEquals(3f, sustainableHoldSpeed(3f, 600L, 3, 37, 4))
        assertEquals(2f, sustainableHoldSpeed(2f, 1_000L, 0, 40, 4))
    }

    @Test
    fun repeatedAudioStarvationOrSevereFrameLossReducesTemporarySpeed() {
        assertEquals(3f, sustainableHoldSpeed(4f, 1_000L, 12, 80, 0))
        assertEquals(2.5f, sustainableHoldSpeed(3f, 1_000L, 52, 4, 2))
        assertEquals(2.25f, sustainableHoldSpeed(2.5f, 1_000L, 20, 35, 0))
        assertEquals(2f, sustainableHoldSpeed(2.25f, 1_000L, 31, 8, 4))
    }

    @Test
    fun forcedLateFramesTriggerBackoffEvenWhenNoDropsAreReported() {
        assertEquals(2f, sustainableHoldSpeed(3f, 1_000L, 4, 0, 0, -850_000))
        assertEquals(3f, sustainableHoldSpeed(3f, 1_000L, 4, 0, 0, -20_000))
        assertEquals(3f, sustainableHoldSpeed(3f, 1_000L, 48, 0, 0, -850_000))
        assertEquals(3f, sustainableHoldSpeed(3f, 500L, 2, 0, 0, -850_000))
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
