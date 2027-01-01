package me.yummydroid.app.ui

import androidx.media3.common.C
import androidx.media3.common.Player
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PlayerBufferPreset
import me.yummydroid.app.player.PlaybackSample
import me.yummydroid.app.player.PlaybackStallTracker
import me.yummydroid.app.player.PlaybackWait
import me.yummydroid.app.player.isPlaybackEndCloseOrBuffered
import me.yummydroid.app.player.playbackFallbackDelayMs
import me.yummydroid.app.player.playbackNetworkStallTimeoutMs
import me.yummydroid.app.player.resolvedPlaybackDurationMs

class PlayerBufferFallbackTest {
    @Test
    fun castBufferingDoesNotTreatIdlePhoneNetworkAsAStall() {
        val timeout = playbackNetworkStallTimeoutMs(6_000L, isLoading = false, remote = true)
        val tracker = PlaybackStallTracker(0L, PlaybackSample(0L, 0L))
        assertFalse(tracker.isStalled(24_000L, PlaybackSample(0L, 0L), true, timeout))
        assertTrue(tracker.isStalled(60_000L, PlaybackSample(0L, 0L), true, timeout))
    }

    @Test
    fun remoteRebufferingUsesFullBufferProfileTimeout() {
        assertEquals(
            PlayerBufferPreset.Standard.prepareFallbackThresholdMs,
            playbackFallbackDelayMs(PlaybackWait.Rebuffer, PlayerBufferPreset.Standard, remote = true),
        )
    }

    @Test
    fun resolvesDurationFromPlayerBeforeMetadata() {
        assertEquals(
            1_200_000L,
            resolvedPlaybackDurationMs(
                playerDurationMs = 1_200_000L,
                contentDurationMs = 1_300_000L,
                metadataDurationSeconds = 1_400,
            ),
        )
    }

    @Test
    fun resolvesDurationFromMetadataWhenPlayerDurationIsUnknown() {
        assertEquals(
            1_440_000L,
            resolvedPlaybackDurationMs(
                playerDurationMs = C.TIME_UNSET,
                contentDurationMs = C.TIME_UNSET,
                metadataDurationSeconds = 1_440,
            ),
        )
    }

    @Test
    fun endOfEpisodeIsNotAStalledBufferWhenOnlyMetadataDurationIsKnown() {
        assertTrue(
            isPlaybackEndCloseOrBuffered(
                positionMs = 1_430_000L,
                bufferedPositionMs = 1_432_000L,
                durationMs = resolvedPlaybackDurationMs(
                    playerDurationMs = C.TIME_UNSET,
                    contentDurationMs = C.TIME_UNSET,
                    metadataDurationSeconds = 1_440,
                ),
                switchFallbackThresholdMs = PlayerBufferPreset.Standard.switchFallbackThresholdMs,
            ),
        )
    }

    @Test
    fun middleOfEpisodeCanStillBeInspectedForFallback() {
        assertFalse(
            isPlaybackEndCloseOrBuffered(
                positionMs = 600_000L,
                bufferedPositionMs = 603_000L,
                durationMs = 1_440_000L,
                switchFallbackThresholdMs = PlayerBufferPreset.Standard.switchFallbackThresholdMs,
            ),
        )
    }

    @Test
    fun fullyBufferedTailIsTreatedAsNaturalEnd() {
        assertTrue(
            isPlaybackEndCloseOrBuffered(
                positionMs = 1_380_000L,
                bufferedPositionMs = 1_439_500L,
                durationMs = 1_440_000L,
                switchFallbackThresholdMs = PlayerBufferPreset.Standard.switchFallbackThresholdMs,
            ),
        )
    }

    @Test
    fun startupIncludesReadyAndBufferingBeforeTheFirstFrame() {
        for (state in listOf(Player.STATE_IDLE, Player.STATE_BUFFERING, Player.STATE_READY)) {
            assertEquals(PlaybackWait.Startup, media3PlaybackWait(state, false, false))
            assertNull(media3PlaybackWait(state, false, true))
        }
        assertNull(media3PlaybackWait(Player.STATE_ENDED, false, false))
    }

    @Test
    fun firstFrameDisarmsStartupAndOnlyRebufferingCanRestartObservation() {
        assertNull(media3PlaybackWait(Player.STATE_READY, true, false))
        assertEquals(PlaybackWait.Rebuffer, media3PlaybackWait(Player.STATE_BUFFERING, true, false))
        assertNull(media3PlaybackWait(Player.STATE_BUFFERING, true, true))
        assertNull(media3PlaybackWait(Player.STATE_ENDED, true, false))
    }

    @Test
    fun startupFallbackReportWaitsForPlaybackRequest() {
        assertFalse(playbackStallMonitoringEnabled(false, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertTrue(playbackStallMonitoringEnabled(true, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
    }

    @Test
    fun rebufferingUsesBufferProfileSwitchDelayOnlyAfterPlaybackStarted() {
        val standard = PlayerBufferPreset.Standard
        assertEquals(standard.prepareFallbackThresholdMs, playbackFallbackDelayMs(PlaybackWait.Startup, standard))
        assertEquals(standard.switchFallbackThresholdMs, playbackFallbackDelayMs(PlaybackWait.Rebuffer, standard))
    }
}
