package me.yummydroid.app.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Observe the content, leaving the scrollable tab strip and nested scrollers in charge of their own drags. */
internal fun Modifier.tabSwipe(
    motion: TabMotion,
    enabled: Boolean = true,
    onStep: (Int) -> Boolean,
): Modifier {
    return tabDrag(motion, enabled, { motion.index }, motion::drag, motion::release, onStep)
}

// Pager touch scrolling is native. A mouse drag needs explicit ownership so that
// releasing over a clickable poster cannot also open that poster.
internal fun Modifier.tabDrag(
    owner: Any,
    enabled: Boolean,
    index: () -> Int,
    drag: (Float) -> Unit,
    release: (Boolean) -> Unit,
    onStep: (Int) -> Boolean,
    mouseOnly: Boolean = false,
): Modifier {
    if (!enabled) return this
    return composed {
        val currentIndex by rememberUpdatedState(index)
        val onDrag by rememberUpdatedState(drag)
        val onRelease by rememberUpdatedState(release)
        val step by rememberUpdatedState(onStep)
        val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
        pointerInput(forward, owner, mouseOnly) {
            awaitEachGesture {
                val start = awaitFirstDown(requireUnconsumed = false)
                if (mouseOnly && start.type != PointerType.Mouse) return@awaitEachGesture
                if (start.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                val distance = (size.width * 0.16f).coerceIn(40.dp.toPx(), 88.dp.toPx())
                var dragging = false
                var accepted = false
                val initial = currentIndex()
                try {
                    while (currentIndex() == initial) {
                        val change = awaitPointerEvent().changes.singleOrNull() ?: break
                        if (change.id != start.id || change.isConsumed || currentIndex() != initial) break
                        val delta = change.position - start.position
                        val dx = abs(delta.x)
                        val dy = abs(delta.y)
                        if (!change.pressed) {
                            if (dragging && dx >= distance && dx > dy) {
                                accepted = step(if (delta.x < 0f) forward else -forward)
                            }
                            break
                        }
                        if (!dragging) {
                            if (maxOf(dx, dy) < viewConfiguration.touchSlop) continue
                            if (dx <= dy * 1.25f) break
                            dragging = true
                        }
                        onDrag(-forward * delta.x / size.width.coerceAtLeast(1))
                        change.consume()
                    }
                } finally {
                    if (dragging) onRelease(accepted)
                }
            }
        }
    }
}

/** Attach only to the outer controls of a row. Editors and modified shortcuts retain their keys. */
internal fun Modifier.tabEdge(
    left: Boolean = true,
    right: Boolean = true,
    onStep: (Int) -> Boolean,
): Modifier {
    if (!left && !right) return this
    return composed {
        val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
        onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown || event.isAltPressed || event.isCtrlPressed ||
                event.isMetaPressed || event.isShiftPressed
            ) return@onKeyEvent false
            when (event.key) {
                Key.DirectionLeft -> left && onStep(-forward)
                Key.DirectionRight -> right && onStep(forward)
                else -> false
            }
        }
    }
}
