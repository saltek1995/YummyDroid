package me.yummydroid.app.ui

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures

/** A playing timeline whose clock only advances when a control explicitly seeks. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class TestTransportPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    private var position = 35_000L
    private var playing = true
    private var phase = STATE_READY
    private var suppression = PLAYBACK_SUPPRESSION_REASON_NONE

    fun transition(state: Int, reason: Int = PLAYBACK_SUPPRESSION_REASON_NONE) {
        phase = state
        suppression = reason
        invalidateState()
    }

    override fun getState(): State = State.Builder()
        .setAvailableCommands(Player.Commands.Builder().addAll(
            COMMAND_PLAY_PAUSE, COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_TIMELINE,
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, COMMAND_RELEASE,
        ).build())
        .setPlaylist(listOf(MediaItemData.Builder("episode").setIsSeekable(true).setDurationUs(100_000_000L).build()))
        .setPlaybackState(phase)
        .setPlaybackSuppressionReason(suppression)
        .setPlayWhenReady(playing, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        .setContentPositionMs { position }
        .setContentBufferedPositionMs { 65_000L }
        .build()

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) =
        Futures.immediateVoidFuture().also { position = positionMs }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) =
        Futures.immediateVoidFuture().also { playing = playWhenReady }

    override fun handleRelease() = Futures.immediateVoidFuture()
}
