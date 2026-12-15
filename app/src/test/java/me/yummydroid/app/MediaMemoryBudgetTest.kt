package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaMemoryBudgetTest {
    @Test
    fun lowRamFlagAndSmallHeapsBothConstrainPlaybackWhileLeavingRegularDevicesUnchanged() {
        val mib = 1024 * 1024
        assertEquals(MediaMemoryBudget(0.15, 16 * mib), mediaMemoryBudget(false, 64))
        assertEquals(MediaMemoryBudget(0.15, 32 * mib), mediaMemoryBudget(false, 128))
        assertEquals(MediaMemoryBudget(0.15, 48 * mib), mediaMemoryBudget(true, 256))
        assertNull(mediaMemoryBudget(false, 256).videoTargetBytes)
        assertEquals(0.32, mediaMemoryBudget(false, 256).imageFraction)
    }
}
