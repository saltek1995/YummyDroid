package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import me.yummydroid.app.ui.components.focusRing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.yield
import me.yummydroid.app.ui.components.animatedFocusBorder
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class DesktopFocusBorderTest {
    @Test
    fun onlyKeyboardNavigationDrawsTheRingOnAFocusedControl() = runBlocking(Dispatchers.Swing) {
        val focus = FocusRequester()
        val scene = ImageComposeScene(160, 60, Density(1f), coroutineContext = coroutineContext) {
            ClientInputProvider {
                Box(Modifier.fillMaxSize().observeNavigationInput()) {
                    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus)
                        .focusRing(RectangleShape, color = Color.Red).focusable())
                }
            }
        }
        var time = 0L
        suspend fun border(): Boolean {
            repeat(8) { yield(); scene.render(time).close(); time += 16_000_000L }
            return scene.render(time).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    val color = Color(pixels.getColor(80, 0))
                    color.red > .8f && color.green < .3f
                }
            }
        }
        fun arrow() {
            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.DirectionRight, KeyEventType.KeyUp))
        }
        try {
            scene.render(0).close()
            focus.requestFocus()
            assertTrue(!border(), "Programmatic entry should keep the ring hidden")
            arrow()
            assertTrue(border(), "Arrows show the ring")
            scene.sendPointerEvent(PointerEventType.Move, Offset(40f, 20f))
            scene.sendPointerEvent(PointerEventType.Move, Offset(45f, 20f))
            assertTrue(!border(), "Mouse movement hides it")
            arrow()
            assertTrue(border(), "Arrows restore it")
            scene.sendPointerEvent(PointerEventType.Press, Offset(45f, 20f),
                buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, Offset(45f, 20f),
                buttons = PointerButtons(), button = PointerButton.Primary)
            assertTrue(!border(), "Click leaves no ring")
        } finally {
            scene.close()
        }
    }

    @Test
    fun animatedFocusBorderMovesSmoothlyThroughEveryTurnWithoutMovingItsShape() = runBlocking(Dispatchers.Swing) {
        // The portrait and landscape shapes exercise different sweep-gradient arcs.
        listOf(140 to 210, 210 to 96).forEach { (width, height) ->
            val background = Color(0xFF101216)
            val edgePixels = borderPixels(width, height)
            val interiorPixels = listOf(width / 2 to height / 2, width / 2 - 18 to height / 2)
            val samples = edgePixels + interiorPixels
            val scene = ImageComposeScene(width, height, Density(1f), coroutineContext = coroutineContext) {
                Box(
                    Modifier.fillMaxSize()
                        .background(background)
                        .animatedFocusBorder(active = true, cornerRadius = 14.dp),
                )
            }
            var timeNanos = 0L

            suspend fun renderSamples(): IntArray {
                yield()
                timeNanos += 16_000_000L
                return scene.render(timeNanos).use { image ->
                    Bitmap.makeFromImage(image).use { pixels ->
                        IntArray(samples.size) { i -> pixels.getColor(samples[i].first, samples[i].second) }
                    }
                }
            }

            try {
                // Allow the border to mount and finish its initial 80 ms fade.
                repeat(10) { renderSamples() }
                var previous = renderSamples()
                val initial = previous
                var maxStep = 0
                var maxTravel = 0
                val backgroundArgb = background.toArgb()
                assertTrue(
                    previous.take(edgePixels.size).all { it.maxChannelDelta(backgroundArgb) > 8 },
                    "Focus border was not present for ${width}x$height",
                )
                assertTrue(
                    previous.drop(edgePixels.size).all { it == backgroundArgb },
                    "Focus border painted inside ${width}x$height",
                )

                // 270 x 16 ms spans all four former stop-sort seams and the 4,200 ms loop.
                repeat(270) {
                    val current = renderSamples()
                    edgePixels.indices.forEach { index ->
                        val delta = current[index].maxChannelDelta(previous[index])
                        maxStep = maxOf(maxStep, delta)
                        maxTravel = maxOf(maxTravel, current[index].maxChannelDelta(initial[index]))
                        assertTrue(
                            current[index].maxChannelDelta(backgroundArgb) > 8,
                            "Border silhouette moved at ${width}x$height, sample ${edgePixels[index]}",
                        )
                    }
                    interiorPixels.indices.forEach { index ->
                        assertEquals(
                            backgroundArgb,
                            current[edgePixels.size + index],
                            "Border moved into the interior at ${width}x$height, sample ${interiorPixels[index]}",
                        )
                    }
                    previous = current
                }
                assertTrue(maxTravel > 100, "Border did not rotate at ${width}x$height (range $maxTravel)")
                assertTrue(maxStep <= 16, "Border jumped by $maxStep at ${width}x$height")
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun newFocusJoinsTheCurrentPhaseAndRemovingFocusClearsTheOutline() = runBlocking(Dispatchers.Swing) {
        val width = 140
        val height = 210
        val background = Color(0xFF101216)
        val active = mutableStateOf(false)
        val scene = ImageComposeScene(width * 2, height, Density(1f), coroutineContext = coroutineContext) {
            Row(Modifier.fillMaxSize().background(background)) {
                val poster = Modifier.size(width.dp, height.dp)
                Box(poster.animatedFocusBorder(active = true))
                Box(poster.animatedFocusBorder(active = active.value))
            }
        }
        var timeNanos = 0L
        suspend fun advance(frames: Int) {
            repeat(frames) {
                yield()
                timeNanos += 16_000_000L
                scene.render(timeNanos).close()
            }
        }
        try {
            advance(52)
            active.value = true
            advance(12)
            scene.render(timeNanos + 1).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    for ((x, y) in borderPixels(width, height)) {
                        assertEquals(pixels.getColor(x, y), pixels.getColor(x + width, y), "Phase at $x,$y")
                    }
                }
            }
            active.value = false
            advance(3)
            scene.render(timeNanos + 1).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    for ((x, y) in borderPixels(width, height)) {
                        assertEquals(background.toArgb(), pixels.getColor(x + width, y))
                    }
                }
            }
        } finally {
            scene.close()
        }
    }

    private fun borderPixels(width: Int, height: Int): List<Pair<Int, Int>> = buildList {
        (14 until width - 14 step 19).forEach { x ->
            add(x to 1)
            add(x to height - 2)
        }
        (14 until height - 14 step 19).forEach { y ->
            add(1 to y)
            add(width - 2 to y)
        }
    }

    private fun Int.maxChannelDelta(other: Int): Int = maxOf(
        abs((this ushr 16 and 0xFF) - (other ushr 16 and 0xFF)),
        abs((this ushr 8 and 0xFF) - (other ushr 8 and 0xFF)),
        abs((this and 0xFF) - (other and 0xFF)),
    )
}
