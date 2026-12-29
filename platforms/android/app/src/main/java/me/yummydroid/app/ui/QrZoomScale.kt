package me.yummydroid.app.ui

import kotlin.math.abs

/** Android camera zoom levels are indices into a device-specific table of percentages. */
internal class QrZoomScale private constructor(private val ratios: List<Int>, initial: Int) {
    var index = initial
        private set
    val percent: Int get() = ratios[index]

    // Keep unsnapped motion between events, including on cameras with very few levels.
    private var requested = percent.toDouble()

    fun scale(factor: Float) {
        if (!factor.isFinite() || factor <= 0f) return
        requested = (requested * factor).coerceIn(100.0, ratios.last().toDouble())
        index = nearest(requested)
    }

    private fun nearest(target: Double) = ratios.indices.minBy { abs(ratios[it] - target) }

    companion object {
        fun create(ratios: List<Int>?, maxIndex: Int, initialIndex: Int): QrZoomScale? {
            if (ratios == null || maxIndex !in 1 until ratios.size || initialIndex !in 0..maxIndex) return null
            val supported = ratios.take(maxIndex + 1)
            if (
                supported.first() != 100 || supported.last() <= 100 ||
                (1..maxIndex).any { supported[it] < supported[it - 1] }
            ) return null
            return QrZoomScale(supported, initialIndex)
        }
    }
}
