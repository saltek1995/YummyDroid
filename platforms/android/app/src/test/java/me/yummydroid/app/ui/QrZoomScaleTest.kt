package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class QrZoomScaleTest {
    @Test
    fun createRequiresAUsableCameraTable() {
        assertNull(QrZoomScale.create(null, maxIndex = 2, initialIndex = 0))
        assertNull(QrZoomScale.create(listOf(90, 150, 200), maxIndex = 2, initialIndex = 0))
        assertNull(QrZoomScale.create(listOf(100, 150, 130), maxIndex = 2, initialIndex = 0))
        assertNull(QrZoomScale.create(listOf(100, 150), maxIndex = 2, initialIndex = 0))
        assertNull(QrZoomScale.create(listOf(100, 150, 200), maxIndex = 2, initialIndex = 3))
    }

    @Test
    fun createIgnoresEntriesAfterTheCameraMaximum() {
        val scale = scaleOf(listOf(100, 150, 200, 250), maxIndex = 2, initialIndex = 2)

        assertEquals(2, scale.index)
        assertEquals(200, scale.percent)
        scale.scale(4f)
        assertEquals(2, scale.index)
    }

    @Test
    fun repeatedPercentagesAreUsableIfZoomActuallyChanges() {
        assertNull(QrZoomScale.create(listOf(100, 100), maxIndex = 1, initialIndex = 0))
        val scale = scaleOf(listOf(100, 100, 125, 125, 150), maxIndex = 4, initialIndex = 0)
        scale.scale(1.5f)
        assertEquals(4, scale.index)
        scale.scale(0.5f)
        assertEquals(0, scale.index)
    }

    @Test
    fun scaleChoosesNearestSupportedEntryAndAccumulatesSmallGestures() {
        val nearest = scaleOf(listOf(100, 125, 150, 200), maxIndex = 3, initialIndex = 0)
        nearest.scale(1.45f)
        assertEquals(2, nearest.index)

        val cumulative = scaleOf(listOf(100, 125, 150, 200), maxIndex = 3, initialIndex = 0)
        repeat(12) { cumulative.scale(1.01f) }
        assertEquals(1, cumulative.index)
        assertEquals(125, cumulative.percent)
    }

    @Test
    fun scalingClampsThenReversesFromTheClampedValue() {
        val scale = scaleOf(listOf(100, 125, 200, 250, 300), maxIndex = 4, initialIndex = 3)

        scale.scale(2f)
        assertEquals(4, scale.index)
        scale.scale(0.4f)
        assertEquals(1, scale.index)
    }

    @Test
    fun invalidFactorsAreIgnoredWithoutChangingTheGesture() {
        val scale = scaleOf(listOf(100, 150, 200, 250), maxIndex = 3, initialIndex = 1)

        scale.scale(Float.NaN)
        scale.scale(Float.POSITIVE_INFINITY)
        scale.scale(0f)
        assertEquals(1, scale.index)

        scale.scale(1.4f)
        assertEquals(200, scale.percent)
        scale.scale(0.1f)
        assertEquals(100, scale.percent)
    }

    private fun scaleOf(ratios: List<Int>, maxIndex: Int, initialIndex: Int): QrZoomScale =
        requireNotNull(QrZoomScale.create(ratios, maxIndex, initialIndex))
}
