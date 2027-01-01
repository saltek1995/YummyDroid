package me.yummydroid.app.ui

import android.app.Activity
import android.app.Application
import android.content.res.Resources
import android.graphics.Path
import android.graphics.Rect
import android.util.DisplayMetrics
import android.view.Surface
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.Insets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConfiguredCutoutTest {
    @Test
    @Config(sdk = [27, 35])
    @Suppress("DEPRECATION")
    fun cameraOnlyInFirmwareIsReadWithoutAnySafeInsetOrHingeFeature() {
        val app = RuntimeEnvironment.getApplication()
        val display = app.getSystemService(WindowManager::class.java).defaultDisplay
        val mode = display.mode
        val panel = Rect(0, 0, mode.physicalWidth, mode.physicalHeight)
        val resources = object : Resources(app.assets, app.resources.displayMetrics, app.resources.configuration) {
            override fun getIdentifier(name: String?, defType: String?, defPackage: String?): Int = when {
                defPackage != "android" -> 0
                name == "config_mainBuiltInDisplayCutoutForUDC" && defType == "string" -> 1
                name == "config_displayCutoutPathArray" && defType == "array" -> 2
                else -> 0
            }

            // The first entry belongs to the open panel. Only the cover has a conventional cutout.
            override fun getStringArray(id: Int) = arrayOf("", "M 0,0 H -13 V 40 H 13 V 0 Z @dp")
            override fun getString(id: Int) = "M 50,0 M 50,8 a 12,12 0 1,0 0,24 a 12,12 0 1,0 0,-24 z @dp"
        }
        val density = DisplayMetrics.DENSITY_DEVICE_STABLE / 160f
        val cameras = resources.configuredCutout(display, panel, emptyList(), null)
        assertEquals(1, cameras.size, "panel=$panel rotation=${display.rotation} density=$density modes=${display.supportedModes.toList()}")
        val camera = cameras.single()
        assertEquals(panel.exactCenterX() + 50 * density, camera.exactCenterX(), 1f)
        assertEquals(20 * density, camera.exactCenterY(), 1f)
        assertEquals(24 * density, camera.width().toFloat(), 2f)
    }

    @Test
    fun android15UsesVisibleCutoutRectsInWindowCoordinatesWhenOtherSourcesAreEmpty() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val root = activity.get().window.decorView
            val frame = IntRect(50, 0, 320, 470)
            val mask = WindowInsets.Type.displayCutout()
            val insets = WindowInsets.Builder().setFrame(frame.width, frame.height)
                .setVisible(mask, true)
                .setInsets(mask, android.graphics.Insets.of(0, 30, 0, 0))
                .setBoundingRectsIgnoringVisibility(mask, listOf(Rect(0, 0, frame.width, 40)))
                .setBoundingRects(mask, listOf(Rect(175, 4, 201, 30)))
                .build()
            assertEquals(listOf(IntRect(175, 4, 201, 30)), root.readCutouts(frame, insets, null).bounds,
                "frame=${insets.frame} visible=${insets.getBoundingRects(mask)} all=${insets.getBoundingRectsIgnoringVisibility(mask)}")
            val resized = IntRect(0, 0, 800, 720)
            assertTrue(root.readCutouts(resized, insets, null).bounds.isEmpty())
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test
    fun innerCameraUsesStableDensityAndFollowsAllRotations() {
        val spec = "M 243.047619,0 M 243.047619,6.857143 a 14.857143,14.857143 0 1,0 0,29.714286 " +
            "a 14.857143,14.857143 0 1,0 0,-29.714286 z @dp"
        fun check(rotation: Int, expected: Rect) {
            val bounds = parseCutoutSpec(spec, CutoutTransform(IntSize(2448, 1848), rotation, 1f, 420f / 160f)).single()
            // Path bounds round outwards, while the platform rounds the cutout to the nearest pixel.
            assertTrue(bounds.contains(expected), "Camera at $rotation: $bounds")
            assertTrue(bounds.width() <= expected.width() + 2 && bounds.height() <= expected.height() + 2)
        }
        check(Surface.ROTATION_0, Rect(1823, 18, 1901, 96))
        check(Surface.ROTATION_90, Rect(18, 547, 96, 625))
        check(Surface.ROTATION_180, Rect(547, 1752, 625, 1830))
        check(Surface.ROTATION_270, Rect(1752, 1823, 1830, 1901))
    }

    @Test
    fun systemOutlineUsesNativePanelCoordinatesAndTracksRotation() {
        val spec = "M 180,6 h 32 v 32 h -32 Z"
        fun bounds(rotation: Int) = parseCutoutSpec(spec, CutoutTransform(IntSize(840, 720), rotation, 1f, 2f))
        assertEquals(listOf(Rect(600, 6, 632, 38)), bounds(Surface.ROTATION_0))
        assertEquals(listOf(Rect(6, 208, 38, 240)), bounds(Surface.ROTATION_90))
        assertEquals(listOf(Rect(208, 682, 240, 714)), bounds(Surface.ROTATION_180))
        assertEquals(listOf(Rect(682, 600, 714, 632)), bounds(Surface.ROTATION_270))
    }

    @Test
    fun scaledAndEdgeAnchoredPathsAndInvalidOverlays() {
        fun read(spec: String) = parseCutoutSpec(spec, CutoutTransform(IntSize(840, 720), 0, 0.5f, 2f))
        assertEquals(listOf(Rect(16, 0, 48, 32)), read("M32,0h64v64h-64Z @left"))
        assertEquals(listOf(Rect(795, 0, 825, 30)), read("M-45,0h30v30h-30Z @right @dp"))
        assertTrue(read("not a path").isEmpty())
        assertTrue(read("M0,0h8v8h-8Z @unsupported").isEmpty())
        assertTrue(read("M-840,0h1680v64h-1680Z").isEmpty())
    }

    @Test
    fun compoundDefinitionsStartAtEachVerticalAnchor() {
        val path = "M-12,0h24v30h-24Z @bottom M-24,-20h48v20h-48Z " +
            "@center_vertical @right M-18,-16h18v32h-18Z @bind_right_cutout"
        assertEquals(
            listOf(Rect(388, 0, 412, 30), Rect(376, 1180, 424, 1200), Rect(782, 584, 800, 616)),
            parseCutoutSpec(path, CutoutTransform(IntSize(800, 1200), Surface.ROTATION_0, 1f, 1f)),
        )
    }

    @Test
    @Config(sdk = [27])
    fun oreoPanelOutlineRotatesAndIsClippedToTheWindowOnlyOnce() {
        fun notch(rotation: Int) = parseCutoutSpec("M-162,0h324v80h-324Z", CutoutTransform(IntSize(1080, 2280), rotation, 1f, 1f))
            .single().let { IntRect(it.left, it.top, it.right, it.bottom) }
        val portrait = notch(Surface.ROTATION_0)
        assertEquals(IntRect(378, 0, 702, 80), portrait)
        assertEquals(IntRect(0, 378, 80, 702), notch(Surface.ROTATION_90))
        assertEquals(IntRect(378, 2200, 702, 2280), notch(Surface.ROTATION_180))
        assertEquals(IntRect(2200, 378, 2280, 702), notch(Surface.ROTATION_270))
        val subWindow = IntRect(540, 20, 1080, 2280)
        val snapshot = resolveWindowCutouts(subWindow, listOf(portrait), emptyList(), Insets.NONE)
        assertEquals(listOf(IntRect(0, 0, 162, 60)), snapshot.bounds)
    }

    @Test
    @Config(sdk = [27], qualifiers = "w360dp-h760dp-port-xxhdpi")
    fun oreoNotchFeatureWithoutCoordinatesDoesNotReserveAnEdge() {
        val app = RuntimeEnvironment.getApplication()
        val feature = "com.oppo.feature.screen.heteromorphism"
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val root = activity.get().window.decorView
            val frame = IntRect(0, 0, 1080, 2280)
            assertTrue(root.readCutouts(frame, null, null).bounds.isEmpty())
            shadowOf(app.packageManager).setSystemFeature(feature, true)
            val snapshot = root.readCutouts(frame, null, null)
            assertTrue(snapshot.bounds.isEmpty())
            assertEquals(Insets.NONE, snapshot.safe)
        } finally {
            activity.pause().stop().destroy()
        }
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
        fun parse(spec: String) = parseCutoutSpec(spec, CutoutTransform(IntSize(840, 720), Surface.ROTATION_0, 1f, 1f))
        assertTrue(selectPanelOutline(listOf(main, inner), main, ::parse).isEmpty())
        assertTrue(selectPanelOutline(listOf("", inner), main, ::parse).isEmpty())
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
