package me.yummydroid.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import java.awt.Canvas
import java.awt.Dimension
import java.awt.event.MouseEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing

class DesktopWindowSnapTest {
    @Test
    fun dragOnlyWindowDefersFullscreenToTheMonitorAndIgnoresVideoSizing() {
        var drags = 0
        val snap = object : DesktopWindowSnap {
            override fun beginDrag() { drags++ }
            override fun close() = Unit
        }
        snap.use {
            it.fitVideo(16.0 / 9)
            org.junit.Assert.assertNull(it.enterFullscreen())
            assertEquals(0, drags)
            it.beginDrag()
            assertEquals(1, drags)
        }
    }

    @Test
    fun smallDisplaysCanFitAQuarterWithoutChangingTheInitialSize() {
        val initial = initialWindowSize(Dimension(1024, 720))
        assertEquals(Dimension(976, 672), initial)
        assertEquals(Dimension(360, 260), minimumWindowSize(initial))
        assertEquals(Dimension(320, 220), minimumWindowSize(Dimension(320, 220)))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun titleClickExpandsButDraggingItOnlyMovesTheWindow() = runBlocking(Dispatchers.Swing) {
        val actions = mutableListOf<String>()
        val snap = object : DesktopWindowSnap {
            override fun beginDrag() { actions += "drag" }
            override fun close() = Unit
        }
        val scene = ImageComposeScene(320, 56, Density(1f), coroutineContext = coroutineContext) {
            Spacer(Modifier.fillMaxSize().windowCaptionInput(snap).clickable { actions += "expand" })
        }
        try {
            scene.render(0).close()
            for (end in listOf(25f, 160f)) {
                val pressed = PointerButtons(isPrimaryPressed = true)
                scene.sendPointerEvent(PointerEventType.Press, Offset(24f, 20f), buttons = pressed, button = PointerButton.Primary)
                scene.sendPointerEvent(PointerEventType.Move, Offset(end, 20f), buttons = pressed)
                scene.sendPointerEvent(PointerEventType.Release, Offset(end, 20f), buttons = PointerButtons(), button = PointerButton.Primary)
            }
            assertEquals(listOf("expand", "drag"), actions)
        } finally {
            scene.close()
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun doubleClickAndDragAreExclusiveAndSecondaryClickStillGoesBack() = runBlocking(Dispatchers.Swing) {
        val actions = mutableListOf<String>()
        val snap = object : DesktopWindowSnap {
            override fun beginDrag() { actions += "drag" }
            override fun close() = Unit
        }
        val scene = ImageComposeScene(320, 56, Density(1f), coroutineContext = coroutineContext) {
            Box(Modifier.fillMaxSize().secondaryClickBack { actions += "back" }) {
                Spacer(Modifier.fillMaxSize().windowCaptionInput(snap) { actions += "toggle" })
            }
        }
        val source = Canvas()
        val point = Offset(24f, 20f)
        fun press(count: Int) {
            val event = MouseEvent(source, MouseEvent.MOUSE_PRESSED, 0, 0, 24, 20, count, false, MouseEvent.BUTTON1)
            scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isPrimaryPressed = true),
                button = PointerButton.Primary, nativeEvent = event)
        }
        fun release() = scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(),
            button = PointerButton.Primary)
        try {
            scene.render(0).close()
            press(1)
            release()
            press(2)
            assertTrue(actions.isEmpty())
            release()
            assertEquals(listOf("toggle"), actions)
            press(1)
            release()
            press(2)
            for (x in listOf(160f, 180f)) scene.sendPointerEvent(PointerEventType.Move, Offset(x, point.y),
                buttons = PointerButtons(isPrimaryPressed = true))
            release()
            scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isSecondaryPressed = true),
                button = PointerButton.Secondary)
            scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Secondary)
            assertEquals(listOf("toggle", "drag", "back"), actions)
        } finally {
            scene.close()
        }
    }
}
