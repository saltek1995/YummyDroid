package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class CommunityFeedPagingTest {
    @Test
    fun emptyAndRepeatedPagesRequireAnExplicitContinuationAndFailurePreservesOffset() = runBlocking {
        val offsets = mutableListOf<Int>()
        val feed = CommunityFeed<Long>(id = { it }) { offset ->
            offsets += offset
            when (offsets.size) {
                1 -> CommunityBatch(emptyList(), 10)
                2 -> CommunityBatch(listOf(3L), 20)
                3 -> CommunityBatch(listOf(3L), 30)
                4 -> throw IOException()
                else -> CommunityBatch(listOf(3L, 4L), 30)
            }
        }

        feed.load()
        assertTrue(feed.manualLoad)
        feed.load()
        assertFalse(feed.manualLoad)
        feed.load()
        assertTrue(feed.manualLoad)
        assertEquals(listOf(3L), feed.rows)
        feed.load()
        assertTrue(feed.failed)
        assertEquals(30, feed.nextOffset)
        feed.load()
        assertEquals(listOf(0, 10, 20, 30, 30), offsets)
        assertEquals(listOf(3L, 4L), feed.rows)
        assertNull(feed.nextOffset)
        assertFalse(feed.failed)
        assertFalse(feed.manualLoad)
    }
}
