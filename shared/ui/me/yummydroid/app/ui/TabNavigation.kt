package me.yummydroid.app.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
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
        val callbacks = rememberUpdatedState(TabDragCallbacks(index, drag, release, onStep))
        val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
        pointerInput(forward, owner, mouseOnly) {
            awaitEachGesture {
                val start = awaitFirstDown(requireUnconsumed = false)
                if (mouseOnly && start.type != PointerType.Mouse) return@awaitEachGesture
                if (start.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                trackTabDrag(start, forward, callbacks)
            }
        }
    }
}

private class TabDragCallbacks(
    val index: () -> Int,
    val drag: (Float) -> Unit,
    val release: (Boolean) -> Unit,
    val step: (Int) -> Boolean,
)

private suspend fun AwaitPointerEventScope.trackTabDrag(
    start: PointerInputChange,
    forward: Int,
    callbacks: State<TabDragCallbacks>,
) {
    val distance = (size.width * 0.16f).coerceIn(40.dp.toPx(), 88.dp.toPx())
    val gesture = TabDragGesture(start.position, forward, distance)
    val initial = callbacks.value.index()
    try {
        while (callbacks.value.index() == initial) {
            val change = awaitPointerEvent().changes.singleOrNull() ?: break
            if (change.id != start.id || change.isConsumed || callbacks.value.index() != initial) break
            if (!gesture.update(change, size.width, viewConfiguration.touchSlop, callbacks.value)) break
        }
    } finally {
        if (gesture.dragging) callbacks.value.release(gesture.accepted)
    }
}

private class TabDragGesture(private val start: Offset, private val forward: Int, private val distance: Float) {
    var dragging = false
        private set
    var accepted = false
        private set

    fun update(change: PointerInputChange, width: Int, touchSlop: Float, callbacks: TabDragCallbacks): Boolean {
        val delta = change.position - start
        if (!change.pressed) {
            if (dragging) accepted = commit(delta, callbacks)
            return false
        }
        if (!dragging) {
            val dx = abs(delta.x)
            val dy = abs(delta.y)
            if (maxOf(dx, dy) < touchSlop) return true
            if (dx <= dy * 1.25f) return false
            dragging = true
        }
        callbacks.drag(-forward * delta.x / width.coerceAtLeast(1))
        change.consume()
        return true
    }

    private fun commit(delta: Offset, callbacks: TabDragCallbacks): Boolean {
        val dx = abs(delta.x)
        return dx >= distance && dx > abs(delta.y) && callbacks.step(if (delta.x < 0f) forward else -forward)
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
            val step = event.tabEdgeStep(left, right, forward) ?: return@onKeyEvent false
            onStep(step)
        }
    }
}

private fun KeyEvent.tabEdgeStep(left: Boolean, right: Boolean, forward: Int): Int? {
    if (type != KeyEventType.KeyDown || !unmodified()) return null
    return when (key) {
        Key.DirectionLeft -> if (left) -forward else null
        Key.DirectionRight -> if (right) forward else null
        else -> null
    }
}
