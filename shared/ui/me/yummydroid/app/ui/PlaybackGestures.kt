package me.yummydroid.app.ui

import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import kotlin.math.abs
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
            var reveal: Job? = null
            awaitPointerEventScope {
                var lastPosition: Offset? = null
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val cursor = event.changes.firstOrNull { it.type == PointerType.Mouse } ?: continue
                    val moved = cursor.position != lastPosition
                    lastPosition = cursor.position
                    if (cursor.pressed) {
                        reveal?.cancel()
                    } else if (moved && (event.type == PointerEventType.Move || event.type == PointerEventType.Enter)) {
                        // Compose can synthesize a move immediately before a press.
                        if (controls.visible) controls.show()
                        else if (reveal?.isActive != true) reveal = launch { withFrameNanos { controls.show() } }
                    }
                }
            }
        }
    }.pointerInput(this@PlaybackGestures) {
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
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

    fun Modifier.volumeWheel(engine: VideoEngine?, volume: PlayerVolume, enabled: Boolean): Modifier {
        if (!enabled || engine == null) return this
        return pointerInput(engine, volume) {
            awaitPointerEventScope {
                var remainder = 0f
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type != PointerEventType.Scroll) continue
                    val wheel = event.changes.firstOrNull { it.type == PointerType.Mouse && !it.isConsumed } ?: continue
                    val delta = wheel.scrollDelta
                    if (delta.y == 0f || abs(delta.x) > abs(delta.y)) continue
                    remainder -= delta.y
                    val steps = remainder.toInt()
                    remainder -= steps
                    if (steps != 0) volume.step(engine, steps)
                    wheel.consume()
                }
            }
        }
    }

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
                    val fullscreen = events.value.fullScreen
                    when {
                        !touchGestures || mouse -> fullscreen?.invoke() ?: controls.toggle()
                        it.x < size.width / 3 -> controls.seekBy(-step)
                        it.x > size.width * 2 / 3 -> controls.seekBy(step)
                        fullscreen != null -> fullscreen()
                        else -> controls.toggle()
                    }
                },
            )
        }.pointerInput(engine, controls) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!touchGestures || down.type == PointerType.Mouse) {
                    // A drag over the picture must not become a click on release.
                    do {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes
                            .firstOrNull { it.id == down.id } ?: break
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                            change.consume()
                            break
                        }
                    } while (change.pressed)
                    return@awaitEachGesture
                }
                if (engine == null) return@awaitEachGesture
                val initial = engine.state.value
                var mode = Mode.Tap
                var target: Long? = null
                var temporary: Float? = null
                val width = size.width.coerceAtLeast(1)
                val deadline = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
                var time = down.uptimeMillis
                try {
                    while (true) {
                        val event = if (mode == Mode.Tap && initial.phase == VideoPhase.Playing) {
                            withTimeoutOrNull((deadline - time).coerceAtLeast(1)) {
                                awaitPointerEvent(PointerEventPass.Initial)
                            }
                        } else awaitPointerEvent(PointerEventPass.Initial)
                        if (event == null) {
                            mode = Mode.Speed
                            temporary = holdPlaybackSpeed(initial.speed, 0f)
                            engine.setSpeed(temporary)
                            feedback = "$temporary×"
                            continue
                        }
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        time = change.uptimeMillis
                        if (change.isConsumed) break
                        val delta = change.position - down.position
                        if (event.changes.count { it.pressed } > 1) mode = Mode.Transform
                        if (mode == Mode.Tap && delta.getDistance() > viewConfiguration.touchSlop) {
                            mode = when {
                                zoom > 1f -> Mode.Transform
                                abs(delta.x) > abs(delta.y) && initial.seekable && initial.durationMs > 0 -> Mode.Seek
                                else -> Mode.Reveal
                            }
                        }
                        if (mode != Mode.Tap) event.changes.forEach { it.consume() }
                        if (!change.pressed) {
                            if (mode == Mode.Seek) target?.let(controls::seekTo)
                            break
                        }
                        when (mode) {
                            Mode.Transform -> {
                                zoom = (zoom * event.calculateZoom()).coerceIn(1f, 4f)
                                val pan = offset + event.calculatePan()
                                val limit = (zoom - 1f) / 2f
                                offset = Offset(
                                    pan.x.coerceIn(-width * limit, width * limit),
                                    pan.y.coerceIn(-size.height * limit, size.height * limit),
                                )
                            }
                            Mode.Seek -> {
                                target = dragSeekPosition(initial.positionMs, initial.durationMs, delta.x / width)
                                feedback = playerClock(target)
                            }
                            Mode.Speed -> {
                                val speed = holdPlaybackSpeed(initial.speed, delta.x / width)
                                if (speed != temporary) {
                                    temporary = speed
                                    engine.setSpeed(speed)
                                    feedback = "$speed×"
                                }
                            }
                            Mode.Reveal -> if (delta.y < 0 && !controls.visible) controls.show()
                            Mode.Tap -> Unit
                        }
                    }
                } finally {
                    if (temporary != null) engine.setSpeed(initial.speed)
                    feedback = null
                }
            }
        }
    }
}
