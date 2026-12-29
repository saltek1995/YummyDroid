package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class DetailsBringIntoViewPolicyTest {
    @Test
    fun focusedContentStaysInsideGuardedEdges() {
        assertEquals(-36f, DetailsBringIntoViewSpec.calculateScrollDistance(20f, 100f, 1000f))
        assertEquals(56f, DetailsBringIntoViewSpec.calculateScrollDistance(900f, 100f, 1000f))
        assertEquals(0f, DetailsBringIntoViewSpec.calculateScrollDistance(100f, 100f, 1000f))
    }

    @Test
    fun oversizedCommentSettlesAtTheEnteringEdgeAndStaysStillWhileReading() {
        fun checkDistance(offset: Float, size: Float, expected: Float) {
            val distance = DetailsBringIntoViewSpec.calculateScrollDistance(offset, size, 1000f)
            assertEquals(expected, distance)
            assertEquals(0f, DetailsBringIntoViewSpec.calculateScrollDistance(offset - distance, size, 1000f))
        }
        checkDistance(800f, 2800f, 800f)
        checkDistance(-900f, 2800f, 0f)
        checkDistance(-2500f, 2800f, -700f)
        checkDistance(24f, 1000f, 24f)
        checkDistance(100f, 960f, 80f)
        checkDistance(0f, 888f, -56f)
    }
}
