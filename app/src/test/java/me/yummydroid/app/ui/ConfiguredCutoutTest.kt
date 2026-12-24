package me.yummydroid.app.ui

import android.app.Application
import android.graphics.Path
import android.graphics.Rect
import android.view.Surface
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConfiguredCutoutTest {
    @Test
    fun systemOutlineUsesNativePanelCoordinatesAndTracksRotation() {
        val spec = "M 180,6 h 32 v 32 h -32 Z"
        fun bounds(rotation: Int) = parseCutoutSpec(spec, 840, 720, rotation, 1f, 2f)
        assertEquals(listOf(Rect(600, 6, 632, 38)), bounds(Surface.ROTATION_0))
        assertEquals(listOf(Rect(6, 208, 38, 240)), bounds(Surface.ROTATION_90))
        assertEquals(listOf(Rect(208, 682, 240, 714)), bounds(Surface.ROTATION_180))
        assertEquals(listOf(Rect(682, 600, 714, 632)), bounds(Surface.ROTATION_270))
    }

    @Test
    fun scaledAndEdgeAnchoredPathsAndInvalidOverlays() {
        fun read(spec: String) = parseCutoutSpec(spec, 840, 720, 0, 0.5f, 2f)
        assertEquals(listOf(Rect(16, 0, 48, 32)), read("M32,0h64v64h-64Z @left"))
        assertEquals(listOf(Rect(795, 0, 825, 30)), read("M-45,0h30v30h-30Z @right @dp"))
        assertTrue(read("not a path").isEmpty())
        assertTrue(read("M0,0h8v8h-8Z @unsupported").isEmpty())
        assertTrue(read("M-840,0h1680v64h-1680Z").isEmpty())
    }

    @Test
    fun contoursAreMeasuredSeparately() {
        val outline = Path().apply {
            addCircle(40f, 20f, 15f, Path.Direction.CW)
            addCircle(810f, 700f, 16f, Path.Direction.CW)
        }
        assertEquals(listOf(Rect(25, 5, 55, 35), Rect(794, 684, 826, 716)), outline.cameraBounds())
    }

    @Test
    fun rememberedCoordinatesCannotLeakBetweenPanelsRotationsOrWindows() {
        val panels = CutoutPanelHistory()
        val key = CutoutPanel(0, IntSize(840, 720), 0, IntRect(0, 0, 840, 720))
        val exact = CutoutSnapshot(key.window, 0, listOf(IntRect(600, 6, 632, 38)), true)
        panels.record(key, exact)
        panels.record(key, CutoutSnapshot(key.window))
        assertEquals(exact, panels.lastKnown(key))
        assertNull(panels.lastKnown(key.copy(size = IntSize(410, 720))))
        assertNull(panels.lastKnown(key.copy(rotation = Surface.ROTATION_180)))
        assertNull(panels.lastKnown(key.copy(window = IntRect(400, 0, 840, 720))))
        assertNull(panels.lastKnown(key.copy(id = 1)))
    }

    @Test
    fun ambiguousFirmwarePathsNeverSelectOrCacheTheCoverAsTheInnerCamera() {
        val main = "M-20,0h40v40h-40Z"
        val inner = "M190,0h40v40h-40Z"
        fun parse(spec: String) = parseCutoutSpec(spec, 840, 720, Surface.ROTATION_0, 1f, 1f)
        assertTrue(selectPanelOutline(listOf(main, inner), main, ::parse).isEmpty())
        assertEquals(parse(inner), selectPanelOutline(listOf(inner, inner), main, ::parse))
        assertEquals(parse(main), selectPanelOutline(emptyList(), main, ::parse))
        val old = listOf(Rect(185, 0, 225, 40))
        for (paths in listOf(listOf(main, inner), listOf(inner, main))) {
            assertEquals(listOf(Rect(610, 0, 650, 40)),
                selectPanelOutline(paths, main, ::parse, IntSize(410, 720), old))
        }
        assertTrue(selectPanelOutline(emptyList(), main, ::parse, IntSize(410, 720), old).isEmpty())
        val panels = CutoutPanelHistory()
        val key = CutoutPanel(0, IntSize(840, 720), 0, IntRect(0, 0, 840, 720))
        panels.record(key, CutoutSnapshot(key.window, 0, listOf(IntRect(400, 0, 440, 40)),
            precise = true, fromConfiguration = true))
        assertNull(panels.lastKnown(key))
    }
}
