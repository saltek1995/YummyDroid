package me.yummydroid.app.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerControlView
import androidx.media3.ui.PlayerView
import androidx.media3.ui.R as Media3R
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import me.yummydroid.app.R

private const val EDGE_SEEK_MS = 15_000L
private const val SPEED_SAMPLE_MS = 1_000L
private const val SPEED_SETTLE_MS = 450L

// A display can legitimately skip frames above its refresh rate. Back off only
// when delivery is visibly sparse or the audio sink repeatedly runs dry.
internal fun sustainableHoldSpeed(
    speed: Float,
    elapsedMs: Long,
    rendered: Int,
    dropped: Int,
    underruns: Long,
    averageFrameOffsetUs: Long = 0L,
): Float {
    if (!hasUsableHoldSpeedSample(speed, elapsedMs, rendered, dropped)) return speed
    // Slow codecs sometimes force-render stale frames without counting them as dropped.
    // Avoid penalizing deliberately low frame rates when presentation is still on time.
    if (rendered * 1_000L < 12 * elapsedMs && averageFrameOffsetUs < -500_000L) return 2f
    val sparseVideo = dropped > rendered && rendered * 1_000L < 24 * elapsedMs
    if (!sparseVideo && underruns < 2) return speed
    return (speed - holdSpeedReduction(speed, dropped, rendered, underruns)).coerceAtLeast(2f)
}

private fun hasUsableHoldSpeedSample(speed: Float, elapsedMs: Long, rendered: Int, dropped: Int): Boolean {
    return speed > 2f && elapsedMs >= SPEED_SAMPLE_MS && rendered >= 0 && dropped >= 0
}

private fun holdSpeedReduction(speed: Float, dropped: Int, rendered: Int, underruns: Long): Float = when {
    underruns >= 4 || (speed > 3f && dropped > rendered * 2) -> 1f
    speed <= 2.5f -> 0.25f
    else -> 0.5f
}

internal fun holdPlaybackSpeed(original: Float, distanceFraction: Float): Float {
    val initial = if (original < 2f) 2f else original + 0.5f
    return (initial + (distanceFraction * 20f).roundToInt() * 0.25f).coerceIn(0.5f, 4f)
}

internal fun dragSeekPosition(startMs: Long, durationMs: Long?, distanceFraction: Float): Long {
    // Limit sensitivity on films but let a full swipe cover a short clip.
    val span = minOf(durationMs ?: 120_000L, 120_000L)
    val offset = (span * distanceFraction / 1_000f).roundToLong() * 1_000L
    return (startMs + offset).coerceIn(0L, durationMs ?: Long.MAX_VALUE)
}

@OptIn(UnstableApi::class)
internal class PlayerTouchGestures(
    private val view: PlayerView,
    private val zoom: VideoZoomGestureState,
    private val scaleDetector: ScaleGestureDetector,
) {
    private enum class Mode { Idle, Tap, Speed, Scrub, Pan, Vertical, Ignore }

    var enabled = true
        set(value) {
            if (field && !value) cancel()
            field = value
        }

    private val config = ViewConfiguration.get(view.context)
    val feedback = PlayerGestureFeedback(view)
    private var mode = Mode.Idle
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var originMs = 0L
    private var targetMs = 0L
    private var durationMs: Long? = null
    private var owner: Player? = null
    private var original: PlaybackParameters? = null
    private var temporarySpeed = 0f
    private var holdLimit = 4f
    private var sampleStart = 0L
    private var initialRendered = 0
    private var initialDropped = 0
    private var initialFrameOffsetUs = 0L
    private var initialFrameCount = 0
    private var initialUnderruns = 0L
    private val beginSpeedSample = Runnable { localDecoder()?.let(::startSample) }
    private val sampleSpeed = Runnable { checkPlaybackHealth() }
    private var controlsVisibleOnDown = false
    private var pendingTapAt = -1L
    private var secondTap = false
    private var burst: EdgeBurst? = null
    private var preview: TimelineScrubState? = null
    private var restoreHiddenControls = false
    private val restoreControls = Runnable {
        if (restoreHiddenControls && !view.hasPlayerPopupMenu()) view.autoHidePlayerControls()
        restoreHiddenControls = false
    }
    private val controller by lazy { view.findViewById<PlayerControlView>(Media3R.id.exo_controller) }

    private data class EdgeBurst(
        val side: Int,
        val startMs: Long,
        val lastTargetMs: Long,
        val until: Long,
    )

    private fun fullControlsVisible() = view.hasVisiblePlayerControls() && !view.isSkipOnlyControllerMode()

    private val singleTap = Runnable {
        pendingTapAt = -1L
        if (view.hasPlayerPopupMenu() || view.player == null) return@Runnable
        view.removeCallbacks(restoreControls)
        restoreHiddenControls = false
        feedback.hide()
        // Edge taps wait for a possible second tap. The controls may change during that delay.
        if (!controlsVisibleOnDown || !fullControlsVisible()) {
            revealControlsAfterSingleTap()
            return@Runnable
        }
        togglePlaybackAfterSingleTap()
    }

    private fun revealControlsAfterSingleTap() {
        if (view.isSkipOnlyControllerMode()) view.setSkipOnlyControllerMode(false)
        view.showPlayerControls()
        view.clearPlayerControlFocusAfterTouch()
    }

    private fun togglePlaybackAfterSingleTap() {
        val pausing = view.player?.playWhenReady == true
        // Only a confirmed single tap is a click. A hold, scrub or second tap never gets here.
        val playPause = view.findViewById<View>(Media3R.id.exo_play_pause)
        if (playPause?.isEnabled != true || !playPause.performClick()) {
            view.togglePlayerPlayback(view.requestPlayCallback(), view.pausePlaybackCallback())
        }
        if (pausing) revealControlsAfterSingleTap() else view.hideVisiblePlayerControls()
    }
    private val hold = Runnable {
        val player = owner ?: return@Runnable
        if (mode != Mode.Tap || player !== view.player || !view.isAttachedToWindow ||
            view.hasPlayerPopupMenu() || !player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)
        ) return@Runnable
        burst = null
        mode = Mode.Speed
        original = player.playbackParameters
        adjustSpeed(0f)
    }

    fun handle(event: MotionEvent): Boolean {
        if (!enabled || view.player == null) return false
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN && !beginTouch(event)) return false
        if (action != MotionEvent.ACTION_DOWN && mode == Mode.Idle) return false

        scaleDetector.onTouchEvent(event)
        handleTouchAction(action, event)
        return true
    }

    private fun beginTouch(event: MotionEvent): Boolean {
        if (mode != Mode.Idle) cancel()
        if (view.isInsideInteractivePlayerControl(event)) {
            cancel()
            return false
        }
        begin(event)
        return true
    }

    private fun handleTouchAction(action: Int, event: MotionEvent) {
        when (action) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                // A pinch owns the sequence until the last pointer is up.
                stopHold()
                endPreview()
                burst = null
                mode = Mode.Ignore
                feedback.hide()
                view.hidePlayerControls()
            }
            MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) move(event)
            MotionEvent.ACTION_UP -> {
                if (mode == Mode.Tap || mode == Mode.Scrub) move(event)
                finish(event)
            }
            MotionEvent.ACTION_CANCEL -> cancel()
        }
    }

    private fun begin(event: MotionEvent) {
        view.setTag(R.id.yummy_player_last_touch_down_at, SystemClock.uptimeMillis())
        view.clearPlayerControlFocusAfterTouch()
        val controlsVisible = fullControlsVisible()
        val side = edge(event.x)
        burst = burst?.takeIf { it.side == side && event.eventTime <= it.until }
        val timeout = ViewConfiguration.getDoubleTapTimeout().toLong()
        secondTap = isSecondEdgeTap(event, side, timeout)
        handlePendingTap()
        controlsVisibleOnDown = controlsVisible
        mode = Mode.Tap
        startX = event.x
        startY = event.y
        lastX = startX
        lastY = startY
        owner = view.player
        view.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
    }

    private fun isSecondEdgeTap(event: MotionEvent, side: Int, timeout: Long): Boolean {
        return pendingTapAt >= 0L && event.eventTime - pendingTapAt in 0L..timeout &&
            side != 0 && side == edge(startX) &&
            abs(event.x - startX) <= config.scaledDoubleTapSlop &&
            abs(event.y - startY) <= config.scaledDoubleTapSlop
    }

    private fun handlePendingTap() {
        if (pendingTapAt < 0L) return
        view.removeCallbacks(singleTap)
        if (!secondTap) singleTap.run()
        pendingTapAt = -1L
    }

    private fun edge(x: Float): Int = when {
        x < view.width / 3f -> -1
        x > view.width * 2f / 3f -> 1
        else -> 0
    }

    private fun move(event: MotionEvent) {
        val dx = event.x - startX
        val dy = event.y - startY
        val width = view.width.coerceAtLeast(1)
        if (mode == Mode.Tap && !startMoving(dx, dy)) return
        moveInCurrentMode(event, dx, width)
    }

    private fun startMoving(dx: Float, dy: Float): Boolean {
        if (maxOf(abs(dx), abs(dy)) <= config.scaledTouchSlop) return false
        view.removeCallbacks(hold)
        burst = null
        mode = movementMode(dx, dy)
        return true
    }

    private fun movementMode(dx: Float, dy: Float): Mode = when {
        zoom.scale > 1f -> Mode.Pan
        abs(dx) > abs(dy) && prepareSeek() -> Mode.Scrub.also { beginPreview() }
        abs(dy) > abs(dx) -> Mode.Vertical
        else -> Mode.Ignore
    }

    private fun moveInCurrentMode(event: MotionEvent, dx: Float, width: Int) {
        when (mode) {
            Mode.Speed -> adjustSpeed(dx / width)
            Mode.Scrub -> updateScrubPreview(dx / width)
            Mode.Pan -> panVideo(event)
            else -> Unit
        }
    }

    private fun updateScrubPreview(distanceFraction: Float) {
        targetMs = dragSeekPosition(originMs, durationMs, distanceFraction)
        val state = preview ?: return
        if (state.pendingPositionMs == targetMs) return
        state.pendingPositionMs = targetMs
        view.renderTimelineScrubPosition(state)
        feedback.position(originMs, targetMs, durationMs)
    }

    private fun panVideo(event: MotionEvent) {
        zoom.offsetX += event.x - lastX
        zoom.offsetY += event.y - lastY
        lastX = event.x
        lastY = event.y
        view.applyVideoZoom(zoom)
    }

    private fun adjustSpeed(distance: Float) {
        applyHoldSpeed(holdPlaybackSpeed(original?.speed ?: return, distance).coerceAtMost(holdLimit))
    }

    private fun applyHoldSpeed(speed: Float) {
        val player = owner ?: return
        if (speed == temporarySpeed || player !== view.player) return
        temporarySpeed = speed
        player.setPlaybackSpeed(speed)
        feedback.speed(speed)
        view.removeCallbacks(beginSpeedSample)
        view.removeCallbacks(sampleSpeed)
        // Let the audio queued at the previous speed drain before measuring.
        if (speed > 2f) view.postDelayed(beginSpeedSample, SPEED_SETTLE_MS)
    }

    private fun localDecoder(): ExoPlayer? {
        val binding = view.tagValue<PlayerControllerBinding>(R.id.yummy_player_controller_binding)
        if (binding?.isRemotePlayback == true) return null
        return (binding?.player ?: owner) as? ExoPlayer
    }

    private fun startSample(player: ExoPlayer) {
        sampleStart = SystemClock.elapsedRealtime()
        val counters = player.videoDecoderCounters
        initialRendered = counters?.renderedOutputBufferCount ?: 0
        initialDropped = counters?.droppedBufferCount ?: 0
        initialFrameOffsetUs = counters?.totalVideoFrameProcessingOffsetUs ?: 0L
        initialFrameCount = counters?.videoFrameProcessingOffsetCount ?: 0
        initialUnderruns = player.loadDiagnostics()?.audioUnderruns ?: 0L
        view.postDelayed(sampleSpeed, SPEED_SAMPLE_MS)
    }

    private fun checkPlaybackHealth() {
        val player = localDecoder() ?: return
        if (!isCheckingCurrentHoldSpeed()) return
        val counters = player.videoDecoderCounters
        val frameOffset = averageFrameOffset(player, counters)
        val speed = sustainableHoldSpeed(
            temporarySpeed, SystemClock.elapsedRealtime() - sampleStart,
            (counters?.renderedOutputBufferCount ?: 0) - initialRendered,
            (counters?.droppedBufferCount ?: 0) - initialDropped,
            (player.loadDiagnostics()?.audioUnderruns ?: 0L) - initialUnderruns,
            averageFrameOffsetUs = frameOffset,
        )
        if (player.playWhenReady && speed < temporarySpeed) {
            // Keep the new ceiling only until release. A stationary finger must
            // not push the decoder straight back into the same overload.
            holdLimit = speed
            applyHoldSpeed(speed)
        } else startSample(player)
    }

    private fun isCheckingCurrentHoldSpeed(): Boolean {
        return mode == Mode.Speed && owner === view.player && owner?.playbackParameters?.speed == temporarySpeed
    }

    private fun averageFrameOffset(player: ExoPlayer, counters: DecoderCounters?): Long {
        val samples = (counters?.videoFrameProcessingOffsetCount ?: 0) - initialFrameCount
        if (counters == null || samples < 2 || !player.isPlaying) return 0L
        return (counters.totalVideoFrameProcessingOffsetUs - initialFrameOffsetUs) / samples
    }

    private fun stopHold() {
        view.removeCallbacks(beginSpeedSample)
        view.removeCallbacks(sampleSpeed)
        holdLimit = 4f
        view.removeCallbacks(hold)
        val player = owner
        val previous = original
        original = null
        if (player != null && previous != null && player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH) &&
            player.playbackParameters.speed == temporarySpeed
        ) {
            player.playbackParameters = previous
        }
        temporarySpeed = 0f
    }

    private fun prepareSeek(): Boolean {
        val player = owner ?: return false
        if (player !== view.player || !player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return false
        durationMs = resolvedPlaybackDurationMs(
            player.duration, player.contentDuration,
            view.tagValue<PlayerControllerBinding>(R.id.yummy_player_controller_binding)?.currentVideo?.durationSeconds,
        )
        originMs = player.currentPosition.coerceIn(0L, durationMs ?: Long.MAX_VALUE)
        view.clearTimelineScrubState()
        return true
    }

    private fun revealTimeline() {
        view.removeCallbacks(restoreControls)
        if (!view.hasVisiblePlayerControls() || view.isSkipOnlyControllerMode()) restoreHiddenControls = true
        if (view.isSkipOnlyControllerMode()) view.setSkipOnlyControllerMode(false)
        view.showPlayerControls()
    }

    private fun beginPreview() {
        revealTimeline()
        view.removeTaggedRunnable(R.id.yummy_player_controls_auto_hide_runnable)
        preview = TimelineScrubState(originMs)
        feedback.position(originMs, originMs, durationMs)
        // Media3 refreshes its position even with a stationary finger. Keep the
        // thumb and timestamp on the preview without seeking or polling per frame.
        controller?.setProgressUpdateListener { _, _ ->
            preview?.let(view::renderTimelineScrubPosition)
        }
    }

    private fun endPreview(committed: Boolean = false) {
        val state = preview ?: return
        preview = null
        controller?.setProgressUpdateListener(null)
        state.pendingPositionMs = view.player?.currentPosition?.coerceAtLeast(0L) ?: originMs
        view.renderTimelineScrubPosition(state)
        if (!committed && restoreHiddenControls) restoreControls.run()
        else view.keepVisiblePlayerControlsAwake()
    }

    private fun seekEdge(eventTime: Long) {
        val side = edge(startX)
        val start = burst?.startMs ?: originMs
        val previous = burst?.lastTargetMs ?: originMs
        targetMs = (previous + side * EDGE_SEEK_MS).coerceIn(0L, durationMs ?: Long.MAX_VALUE)
        revealTimeline()
        burst = EdgeBurst(side, start, targetMs, eventTime + GESTURE_FEEDBACK_MS)
        commitSeek()
    }

    private fun commitSeek() {
        val player = owner ?: return
        if (player !== view.player || !player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
            feedback.hide()
            return
        }
        if (targetMs != originMs) {
            player.seekTo(targetMs)
            view.tagValue<PlayerControllerBinding>(R.id.yummy_player_controller_binding)
                ?.onPlayerControlSeek?.invoke(targetMs)
        }
        feedback.position(burst?.startMs ?: originMs, targetMs, durationMs, edgeTap = burst != null)
        feedback.dismissSoon()
        if (restoreHiddenControls) view.postDelayed(restoreControls, GESTURE_FEEDBACK_MS)
    }

    private fun finish(event: MotionEvent) {
        stopHold()
        when (mode) {
            Mode.Tap -> when {
                (burst != null || secondTap) && prepareSeek() -> seekEdge(event.eventTime)
                burst != null -> burst = null
                edge(startX) == 0 || secondTap -> singleTap.run()
                else -> {
                    pendingTapAt = event.eventTime
                    view.postDelayed(singleTap, ViewConfiguration.getDoubleTapTimeout().toLong())
                }
            }
            Mode.Vertical -> {
                val dy = event.y - startY
                if (abs(dy) > maxOf(3 * config.scaledTouchSlop.toFloat(), 32f * view.resources.displayMetrics.density)) {
                    if (dy < 0f) {
                        revealTimeline()
                        restoreHiddenControls = false
                    } else view.hideVisiblePlayerControls()
                }
            }
            Mode.Speed -> feedback.hide()
            Mode.Scrub -> {
                commitSeek()
                endPreview(committed = true)
            }
            else -> Unit
        }
        owner = null
        mode = Mode.Idle
    }

    fun cancel() {
        stopHold()
        endPreview()
        view.removeCallbacks(restoreControls)
        restoreHiddenControls = false
        burst = null
        view.removeCallbacks(singleTap)
        pendingTapAt = -1L
        owner = null
        mode = Mode.Idle
        feedback.hide()
    }
}
