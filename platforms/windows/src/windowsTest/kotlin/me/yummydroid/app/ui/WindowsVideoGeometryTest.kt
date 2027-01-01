package me.yummydroid.app.ui

import java.awt.Dimension
import java.awt.Rectangle
import java.awt.geom.AffineTransform
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowsVideoGeometryTest {
    @Test
    fun roundedPortraitWidthCannotHideAMissingPixelOfWorkAreaHeight() {
        val minimum = minimumWindowSize(Dimension(120, 450))
        val current = Rectangle(25, 35, 180, 300)
        // Both 259 and 260 pixels of height round to 130 pixels of video width.
        val short = Rectangle(10, 20, 200, 259)
        assertEquals(current, fitVideoBounds(current, short, minimum, 0.5))

        val exact = Rectangle(10, 20, 200, 260)
        assertEquals(Rectangle(25, 20, 130, 260), fitVideoBounds(current, exact, minimum, 0.5))
    }

    @Test
    fun leavesTheWindowAloneWhenTheVideoCannotFitAtMinimumSize() {
        val current = Rectangle(40, 30, 500, 300)
        val work = Rectangle(0, 0, 640, 480)
        val minimum = Dimension(360, 260)
        assertEquals(current, fitVideoBounds(current, work, minimum, 3.0))
        assertEquals(current, fitVideoBounds(current, work, minimum, 0.5))
    }

    @Test
    fun fractionalTrackingMinimumAndBothFarEdgesUsePhysicalPixels() {
        val scale = AffineTransform.getScaleInstance(1.25, 1.5)
        val minimum = windowsTrackingMinimum(Dimension(359, 259), scale)
        assertEquals(Dimension(449, 389), minimum)
        val work = Rectangle(-1600, -1040, 1536, 960)
        val fitted = fitVideoBounds(Rectangle(-500, -120, 330, 401), work, minimum, 1.5)
        assertEquals(Rectangle(-648, -469, 584, 389), fitted)
        assertEquals(fitted, fitVideoBounds(fitted, work, minimum, 1.5))
    }

    @Test
    fun movingToAnotherDisplayPreservesWidthAndHonorsItsTaskbarInsets() {
        val previous = Rectangle(-1480, -1300, 960, 640)
        val work = Rectangle(40, 24, 1280, 720)
        val fitted = fitVideoBounds(previous, work, Dimension(360, 260), 16.0 / 9)
        assertEquals(Rectangle(40, 24, 960, 540), fitted)
    }
}
