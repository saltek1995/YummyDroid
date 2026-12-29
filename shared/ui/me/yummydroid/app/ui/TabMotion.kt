package me.yummydroid.app.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal val TabSlideEasing = CubicBezierEasing(0.25f, 0f, 0.45f, 1f)

@Composable
internal fun rememberTabMotion(index: Int, count: Int): TabMotion {
    val scope = rememberCoroutineScope()
    val motion = remember(count) { TabMotion(index, count, scope) }
    SideEffect { motion.select(index) }
    return motion
}

/** The visible portion of two pages. Indices are in screen order before RTL mirroring. */
internal data class TabFrame(val left: Int, val right: Int = left, val fraction: Float = 0f) {
    fun contains(page: Int) = page == left || page == right
}

/** Selection belongs to the screen. Only the selected page owns a live list and focus tree. */
@Stable
internal class TabMotion(initial: Int, val count: Int, private val scope: CoroutineScope) {
    var index by mutableIntStateOf(initial)
        private set
    var position by mutableFloatStateOf(initial.toFloat())
        private set
    var frame by mutableStateOf(TabFrame(initial))
        private set
    private var animation: Job? = null
    private var dragOrigin: TabFrame? = null
    private var dragPosition = 0f

    fun select(next: Int) {
        if (next == index) return
        dragOrigin = null
        index = next
        settle()
    }

    fun drag(pages: Float) {
        val origin = dragOrigin ?: frame.also {
            animation?.cancel()
            dragOrigin = it
            dragPosition = position
        }
        position = (dragPosition + pages).coerceIn(0f, (count - 1).toFloat())
        // Taking over a running slide starts at its visible seam, not at the destination.
        val delta = position - dragPosition
        frame = when {
            origin.left != origin.right -> origin.copy(fraction = (origin.fraction + delta).coerceIn(0f, 1f))
            delta > 0f -> TabFrame(index, index + 1, delta.coerceAtMost(1f))
            delta < 0f -> TabFrame(index - 1, index, (1f + delta).coerceAtLeast(0f))
            else -> origin
        }
    }

    fun release(accepted: Boolean) {
        if (dragOrigin == null) return
        dragOrigin = null
        if (!accepted) settle()
    }

    private fun settle() {
        animation?.cancel()
        val target = index
        val initial = position
        val shown = frame
        val origin = when {
            shown.fraction <= 0f -> TabFrame(shown.left)
            shown.fraction >= 1f -> TabFrame(shown.right)
            else -> shown
        }
        val moving = origin.left != origin.right
        val forward = when (target) {
            origin.left -> false
            origin.right -> true
            else -> target > initial
        }
        val via = if (forward) origin.right else origin.left
        val remaining = when {
            !moving -> 0f
            forward -> 1f - origin.fraction
            else -> origin.fraction
        }
        val travel = remaining + if (via == target) 0f else 1f
        if (travel == 0f) {
            position = target.toFloat()
            frame = TabFrame(target)
            return
        }
        // On repeated arrows finish the visible pair and slide in only the latest target.
        // Never replace a partly visible page with a full-width snapshot of the last selection.
        val duration = if (moving) {
            (travel * 320f).roundToInt().coerceIn(90, 420)
        } else 400 + 100 * (abs(target - via) - 1).coerceIn(0, 2)
        val easing = if (moving) TabRetargetEasing else TabSlideEasing
        animation = scope.launch {
            animate(0f, travel, animationSpec = tween(duration, easing = easing)) { distance, _ ->
                position = initial + (target - initial) * (distance / travel)
                frame = when {
                    distance >= travel -> TabFrame(target)
                    distance < remaining -> origin.copy(
                        fraction = if (forward) origin.fraction + distance else origin.fraction - distance,
                    )
                    forward -> TabFrame(via, target, distance - remaining)
                    else -> TabFrame(target, via, 1f - (distance - remaining))
                }
            }
        }
    }
}

private val TabRetargetEasing = CubicBezierEasing(0.25f, 0.32f, 0.4f, 1f)

internal interface TabRecording {
    val width: Int
    fun record(scope: ContentDrawScope): Boolean
    fun draw(scope: DrawScope)
}

private class PageFrame(val layer: GraphicsLayer) {
    var index = -1
    private val software: TabRecording? = softwareTabRecording()
    private var recorded: TabRecording? = null
    val width get() = recorded?.width ?: layer.size.width

    fun record(scope: ContentDrawScope) {
        recorded = software?.takeIf { it.record(scope) }
        if (recorded == null) with(scope) { layer.record { scope.drawContent() } }
    }

    fun draw(scope: DrawScope) {
        recorded?.draw(scope) ?: with(scope) { drawLayer(layer) }
    }
}

/** Two visible recordings plus one live destination when input interrupts a slide. */
private class PageLayers(vararg val frames: PageFrame) {
    fun record(scope: ContentDrawScope, index: Int, visible: TabFrame): PageFrame {
        val current = find(index) ?: frames.first { !visible.contains(it.index) }
        current.index = index
        current.record(scope)
        return current
    }

    fun find(index: Int) = frames.firstOrNull { it.index == index }
}

internal fun Modifier.tabPage(motion: TabMotion): Modifier = if (motion.count < 2) this else composed {
    val first = rememberGraphicsLayer()
    val second = rememberGraphicsLayer()
    val third = rememberGraphicsLayer()
    val layers = remember(motion, first, second, third) {
        PageLayers(PageFrame(first), PageFrame(second), PageFrame(third))
    }
    val bars = LocalShelfOverlayInsets.current
    expandShelfViewport(bars).drawWithContent {
        if (size.width < 1f || size.height < 1f) return@drawWithContent
        val frame = motion.frame
        val current = layers.record(this, motion.index, frame)
        val width = size.width.roundToInt()
        val left = layers.find(frame.left)?.takeIf { it.width == width }
        val right = layers.find(frame.right)?.takeIf { it.width == width }
        if (frame.left == frame.right) {
            // Selection can recompose before the animation receives its first frame.
            (left ?: current).draw(this)
        } else if (left == null && right == null || (!frame.contains(motion.index) && (left == null || right == null))) {
            current.draw(this)
        } else clipRect {
            // On a first swipe the destination is created on release. Keep the existing
            // page under the finger so that committing the swipe never jumps ahead.
            val sign = if (layoutDirection == LayoutDirection.Rtl) -1 else 1
            val offset = (frame.fraction * width).roundToInt() * sign
            if (left != null && frame.fraction < 1f) translate(left = -offset.toFloat()) { left.draw(this) }
            if (right != null && frame.fraction > 0f) translate(left = (width * sign - offset).toFloat()) { right.draw(this) }
        }
    }.padding(bars)
}
