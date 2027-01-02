package me.yummydroid.app.ui

import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.player.*

/** Only the video is transformed. The timeline, subtitles menu and buttons keep their hit areas. */
internal class PlaybackGestures(private val touchGestures: Boolean) {
    var zoom by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var touching by mutableStateOf(false)
        private set
    var feedback by mutableStateOf<String?>(null)
        private set
    private var mouse = false

    // Observe the whole player without taking input from the timeline or buttons.
    fun Modifier.observe(controls: PlayerRemote, enabled: Boolean) = pointerInput(controls, enabled) {
        if (enabled) coroutineScope {
            awaitPointerEventScope { observeCursor(controls, this@coroutineScope) }
        }
    }.pointerInput(this@PlaybackGestures, controls, enabled) {
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (enabled) controls.cancelAutoSkip()
                mouse = down.type == PointerType.Mouse
                touching = true
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                    } while (event.changes.any { it.pressed })
                } finally {
                    touching = false
                }
            }
        } finally {
            touching = false
        }
    }

    private suspend fun AwaitPointerEventScope.observeCursor(controls: PlayerRemote, scope: CoroutineScope) {
        var reveal: Job? = null
        var lastPosition: Offset? = null
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type == PointerEventType.Scroll) controls.cancelAutoSkip()
            val cursor = event.changes.firstOrNull { it.type == PointerType.Mouse } ?: continue
            val moved = cursor.position != lastPosition
            lastPosition = cursor.position
            if (cursor.pressed) {
                reveal?.cancel()
            } else if (moved && event.isCursorMove()) {
                // Compose can synthesize a move immediately before a press.
                if (controls.visible) controls.show()
                else if (reveal?.isActive != true) reveal = scope.launch { withFrameNanos { controls.show() } }
            }
        }
    }

    private fun PointerEvent.isCursorMove() = type == PointerEventType.Move || type == PointerEventType.Enter

    private enum class Mode { Tap, Seek, Speed, Transform, Reveal }

    fun Modifier.surface(
        engine: VideoEngine?, controls: PlayerRemote, enabled: Boolean,
        step: Long, events: State<PlayerEvents>,
    ): Modifier {
        if (!enabled) return this
        return pointerInput(engine, controls, step) {
            detectTapGestures(
                onTap = {
                    if (!controls.visible) controls.show() else controls.toggle()
                },
                onDoubleTap = {
                    doubleTap(it, controls, step, events.value.fullScreen)
                },
            )
        }.pointerInput(engine, controls) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!touchGestures || down.type == PointerType.Mouse) {
                    consumeDrag(down)
                } else if (engine != null) {
                    trackTouch(down, engine, controls)
                }
            }
        }
    }

    private fun PointerInputScope.doubleTap(
        position: Offset, controls: PlayerRemote, step: Long, fullscreen: (() -> Unit)?,
    ) {
        val touch = touchGestures && !mouse
        when {
            touch && position.x < size.width / 3 -> controls.seekBy(-step)
            touch && position.x > size.width * 2 / 3 -> controls.seekBy(step)
            else -> fullscreen?.invoke() ?: controls.toggle()
        }
    }

    // A drag over the picture must not become a click on release.
    private suspend fun AwaitPointerEventScope.consumeDrag(down: PointerInputChange) {
        do {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                change.consume()
                break
            }
        } while (change.pressed)
    }

    private suspend fun AwaitPointerEventScope.trackTouch(
        down: PointerInputChange, engine: VideoEngine, controls: PlayerRemote,
    ) {
        val gesture = TouchGesture(engine, controls, size.width.coerceAtLeast(1))
        val deadline = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
        var time = down.uptimeMillis
        try {
            while (true) {
                val event = if (gesture.canHold) {
                    withTimeoutOrNull((deadline - time).coerceAtLeast(1)) {
                        awaitPointerEvent(PointerEventPass.Initial)
                    }
                } else awaitPointerEvent(PointerEventPass.Initial)
                if (event == null) {
                    gesture.holdSpeed(0f)
                    continue
                }
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                time = change.uptimeMillis
                if (change.isConsumed) break
                val delta = change.position - down.position
                gesture.classify(event, delta, viewConfiguration.touchSlop)
                if (!change.pressed) {
                    gesture.release()
                    break
                }
                gesture.move(event, delta, size.height)
            }
        } finally {
            gesture.finish()
        }
    }

    private inner class TouchGesture(
        private val engine: VideoEngine, private val controls: PlayerRemote, private val width: Int,
    ) {
        private val initial = engine.state.value
        private var mode = Mode.Tap
        private var target: Long? = null
        private var temporary: Float? = null
        val canHold get() = mode == Mode.Tap && initial.phase == VideoPhase.Playing

        fun classify(event: PointerEvent, delta: Offset, touchSlop: Float) {
            if (event.changes.count { it.pressed } > 1) mode = Mode.Transform
            if (mode == Mode.Tap && delta.getDistance() > touchSlop) {
                mode = when {
                    zoom > 1f -> Mode.Transform
                    abs(delta.x) > abs(delta.y) && initial.seekable && initial.durationMs > 0 -> Mode.Seek
                    else -> Mode.Reveal
                }
            }
            if (mode != Mode.Tap) event.changes.forEach { it.consume() }
        }

        fun move(event: PointerEvent, delta: Offset, height: Int) {
            when (mode) {
                Mode.Transform -> {
                    zoom = (zoom * event.calculateZoom()).coerceIn(1f, 4f)
                    val pan = offset + event.calculatePan()
                    val limit = (zoom - 1f) / 2f
                    offset = Offset(
                        pan.x.coerceIn(-width * limit, width * limit),
                        pan.y.coerceIn(-height * limit, height * limit),
                    )
                }
                Mode.Seek -> {
                    val position = dragSeekPosition(initial.positionMs, initial.durationMs, delta.x / width)
                    target = position
                    feedback = playerClock(position)
                }
                Mode.Speed -> holdSpeed(delta.x / width)
                Mode.Reveal -> if (delta.y < 0 && !controls.visible) controls.show()
                Mode.Tap -> Unit
            }
        }

        fun holdSpeed(fraction: Float) {
            mode = Mode.Speed
            val speed = holdPlaybackSpeed(initial.speed, fraction)
            if (speed == temporary) return
            temporary = speed
            engine.setSpeed(speed)
            feedback = "$speed×"
        }

        fun release() {
            if (mode == Mode.Seek) target?.let(controls::seekTo)
        }

        fun finish() {
            if (temporary != null) engine.setSpeed(initial.speed)
            feedback = null
        }
    }
}

private fun PointerEvent.verticalWheel(): PointerInputChange? {
    if (type != PointerEventType.Scroll) return null
    val wheel = changes.firstOrNull { it.type == PointerType.Mouse && !it.isConsumed } ?: return null
    val delta = wheel.scrollDelta
    if (delta.y == 0f || abs(delta.x) > abs(delta.y)) return null
    return wheel
}

internal fun Modifier.volumeWheel(engine: VideoEngine?, volume: PlayerVolume, enabled: Boolean): Modifier {
    if (!enabled || engine == null) return this
    return pointerInput(engine, volume) {
        awaitPointerEventScope {
            var remainder = 0f
            while (true) {
                val wheel = awaitPointerEvent().verticalWheel() ?: continue
                remainder -= wheel.scrollDelta.y
                val steps = remainder.toInt()
                remainder -= steps
                if (steps != 0) volume.step(engine, steps)
                wheel.consume()
            }
        }
    }
}
