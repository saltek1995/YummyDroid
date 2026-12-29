package me.yummydroid.app.ui

import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopWindowIconTest {
    @Test
    fun taskbarIconsUseTheFullSquareWithoutStretchingOrClippingTheLogo() {
        val images = desktopWindowIcons().map { it as BufferedImage }
        assertEquals(listOf(16, 20, 24, 28, 32, 36, 40, 48, 56, 64, 72, 80, 96, 128, 256), images.map { it.width })
        for (image in images) {
            val size = image.width
            assertEquals(size, image.height)
            val pixels = 0 until size
            // At small sizes antialiasing distributes the thin outer ring across neighbouring pixels.
            val threshold = if (size < 32) 64 else 128
            fun visible(x: Int, y: Int) = image.getRGB(x, y) ushr 24 >= threshold
            val xs = pixels.filter { x -> pixels.any { y -> visible(x, y) } }
            val ys = pixels.filter { y -> pixels.any { x -> visible(x, y) } }
            assertTrue(xs.size >= size * .9 && ys.size >= size * .85, "Logo at $size px: ${xs.size} × ${ys.size}")
            assertTrue(kotlin.math.abs(xs.first() + xs.last() + 1 - size) <= 1 + size / 128)
            assertTrue(kotlin.math.abs(ys.first() + ys.last() + 1 - size) <= 1 + size / 128)
            if (size >= 32) {
                assertTrue(xs.first() > 0 && xs.last() < size - 1 && ys.first() > 0 && ys.last() < size - 1)
            }
        }
    }
}
