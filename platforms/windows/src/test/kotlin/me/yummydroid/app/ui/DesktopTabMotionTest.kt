package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.yield
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalComposeUiApi::class)
class DesktopTabMotionTest {
    @Test
    fun tappingThenDraggingBackShowsBothPagesDuringEachSlide() = runBlocking(Dispatchers.Swing) {
        var selected by mutableIntStateOf(0)
        val steps = mutableListOf<Int>()
        lateinit var motion: TabMotion
        val scene = ImageComposeScene(240, 128, Density(1f), coroutineContext = coroutineContext) {
            motion = rememberTabMotion(index = selected, count = 2)
            Column {
                Box(Modifier.size(240.dp, 32.dp).clickable { selected = 1 })
                Box(
                    Modifier.size(240.dp, 96.dp)
                        .tabSwipe(motion = motion) { step ->
                            steps += step
                            selected += step
                            true
                        }
                        .tabPage(motion),
                ) {
                    key(selected) {
                        Box(Modifier.fillMaxSize().background(if (selected == 0) Color.Red else Color.Blue))
                    }
                }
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
        fun assertPageColors(left: Color, right: Color) {
            scene.render(timeNanos).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    assertEquals(left.toArgb(), pixels.getColor(60, 80), "Left quarter at ${motion.position}")
                    assertEquals(right.toArgb(), pixels.getColor(180, 80), "Right quarter at ${motion.position}")
                }
            }
        }
        val held = PointerButtons(isPrimaryPressed = true)
        fun press(point: Offset) =
            scene.sendPointerEvent(PointerEventType.Press, point, buttons = held, button = PointerButton.Primary)
        fun release(point: Offset) =
            scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Primary)
        try {
            advance(3)
            assertPageColors(Color.Red, Color.Red)
            val tab = Offset(120f, 16f)
            press(tab)
            release(tab)
            advance(12)
            assertEquals(1, selected)
            assertTrue(motion.position in 0.25f..0.75f)
            assertPageColors(Color.Red, Color.Blue)
            advance(20)
            assertPageColors(Color.Blue, Color.Blue)

            val start = Offset(40f, 80f)
            val short = Offset(68f, 80f)
            press(start)
            scene.sendPointerEvent(PointerEventType.Move, short, buttons = held)
            advance(2)
            assertTrue(motion.position in 0.8f..0.98f)
            release(short)
            advance(16)
            assertEquals(1f, motion.position)
            assertTrue(steps.isEmpty())
            assertPageColors(Color.Blue, Color.Blue)

            val end = Offset(136f, 80f)
            press(start)
            scene.sendPointerEvent(PointerEventType.Move, short, buttons = held)
            scene.sendPointerEvent(PointerEventType.Move, end, buttons = held)
            advance(2)
            assertEquals(1, selected)
            assertTrue(steps.isEmpty())
            assertEquals(0.6f, motion.position, 0.05f)
            assertPageColors(Color.Red, Color.Blue)
            release(end)
            advance(32)
            assertEquals(listOf(-1), steps)
            assertEquals(0, selected)
            assertEquals(0f, motion.position)
            assertPageColors(Color.Red, Color.Red)
        } finally {
            scene.close()
        }
    }

    @Test
    fun retargetingAnInterruptedSlideKeepsTheRecordedPagesAndNeverLeavesAGap() = runBlocking(Dispatchers.Swing) {
        var selected by mutableIntStateOf(0)
        lateinit var motion: TabMotion
        val colors = listOf(Color.Red, Color.Blue, Color.Green)
        val allowedColors = colors.map { it.toArgb() }.toSet()
        val scene = ImageComposeScene(240, 96, Density(1f), coroutineContext = coroutineContext) {
            motion = rememberTabMotion(index = selected, count = colors.size)
            Box(Modifier.size(240.dp, 96.dp).tabPage(motion)) {
                key(selected) {
                    Box(Modifier.fillMaxSize().background(colors[selected]))
                }
            }
        }
        var timeNanos = 0L
        suspend fun advanceFrame() {
            yield()
            timeNanos += 16_000_000L
            scene.render(timeNanos).close()
        }
        fun assertNoUncoveredStrip() {
            scene.render(timeNanos).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    listOf(8, 48, 96, 144, 192, 232).forEach { x ->
                        assertTrue(pixels.getColor(x, 48) in allowedColors, "Uncovered strip at x=$x, position=${motion.position}")
                    }
                }
            }
        }
        try {
            advanceFrame()
            selected = 1
            for (frame in 0 until 30) {
                advanceFrame()
                assertNoUncoveredStrip()
                if (motion.position in 0.3f..0.6f) break
            }
            assertTrue(motion.position in 0.3f..0.6f, "Expected a mid-slide position, got ${motion.position}")

            selected = 2
            advanceFrame()
            scene.render(timeNanos).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    assertEquals(Color.Red.toArgb(), pixels.getColor(60, 48), "Left quarter snapped after retargeting")
                    assertEquals(Color.Blue.toArgb(), pixels.getColor(180, 48), "Right quarter snapped after retargeting")
                }
            }
            assertNoUncoveredStrip()

            repeat(44) {
                advanceFrame()
                assertNoUncoveredStrip()
            }
            assertEquals(2, selected)
            assertEquals(2f, motion.position, 0.001f)
            scene.render(timeNanos).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    assertEquals(Color.Green.toArgb(), pixels.getColor(120, 48))
                }
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun repeatedReversalsDirectJumpsAndRetargetsFinishOnTheLatestTab() = runBlocking(Dispatchers.Swing) {
        var selected by mutableIntStateOf(0)
        lateinit var motion: TabMotion
        val colors = listOf(Color.Red, Color.Blue, Color.Green, Color.Yellow)
        val allowedColors = colors.map { it.toArgb() }.toSet()
        val scene = ImageComposeScene(240, 96, Density(1f), coroutineContext = coroutineContext) {
            motion = rememberTabMotion(index = selected, count = colors.size)
            Box(Modifier.size(240.dp, 96.dp).tabPage(motion)) {
                key(selected) { Box(Modifier.fillMaxSize().background(colors[selected])) }
            }
        }
        var timeNanos = 0L
        suspend fun advanceFrame() {
            yield()
            timeNanos += 16_000_000L
            scene.render(timeNanos).close()
        }
        fun assertNoUncoveredStrip() {
            scene.render(timeNanos).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    listOf(8, 64, 120, 176, 232).forEach { x ->
                        assertTrue(pixels.getColor(x, 48) in allowedColors, "Uncovered strip at x=$x, position=${motion.position}")
                    }
                }
            }
        }
        try {
            advanceFrame()
            selected = 3 // Direct jump across several tabs.
            repeat(5) { advanceFrame(); assertNoUncoveredStrip() }
            selected = 1
            repeat(5) { advanceFrame(); assertNoUncoveredStrip() }
            selected = 3
            repeat(5) { advanceFrame(); assertNoUncoveredStrip() }
            selected = 0
            repeat(5) { advanceFrame(); assertNoUncoveredStrip() }
            selected = 2 // The latest retarget must win after the previous reversals.
            repeat(44) { advanceFrame(); assertNoUncoveredStrip() }

            assertEquals(2, selected)
            assertEquals(2f, motion.position, 0.001f)
            scene.render(timeNanos).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    assertEquals(Color.Green.toArgb(), pixels.getColor(120, 48))
                }
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun startingASmallHorizontalDragMidSlideKeepsTheVisualPosition() = runBlocking(Dispatchers.Swing) {
        var selected by mutableIntStateOf(0)
        lateinit var motion: TabMotion
        val colors = listOf(Color.Red, Color.Blue, Color.Green)
        val scene = ImageComposeScene(240, 96, Density(1f), coroutineContext = coroutineContext) {
            motion = rememberTabMotion(index = selected, count = colors.size)
            Box(
                Modifier.size(240.dp, 96.dp)
                    .tabSwipe(motion = motion) { false }
                    .tabPage(motion),
            ) {
                key(selected) { Box(Modifier.fillMaxSize().background(colors[selected])) }
            }
        }
        var timeNanos = 0L
        suspend fun advanceFrame() {
            yield()
            timeNanos += 16_000_000L
            scene.render(timeNanos).close()
        }
        val held = PointerButtons(isPrimaryPressed = true)
        fun press(point: Offset) =
            scene.sendPointerEvent(PointerEventType.Press, point, buttons = held, button = PointerButton.Primary)
        fun release(point: Offset) =
            scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Primary)
        try {
            advanceFrame()
            selected = 1
            for (frame in 0 until 30) {
                advanceFrame()
                if (motion.position in 0.3f..0.6f) break
            }
            assertTrue(motion.position in 0.3f..0.6f, "Expected a mid-slide position, got ${motion.position}")
            val beforeDrag = motion.position
            val start = Offset(120f, 48f)
            val smallMove = Offset(132f, 48f)
            press(start)
            scene.sendPointerEvent(PointerEventType.Move, smallMove, buttons = held)
            advanceFrame()

            assertTrue(
                motion.position in (beforeDrag - 0.12f)..(beforeDrag + 0.12f),
                "Starting a small drag moved the page from $beforeDrag to ${motion.position}",
            )
            release(smallMove)
        } finally {
            scene.close()
        }
    }
}
