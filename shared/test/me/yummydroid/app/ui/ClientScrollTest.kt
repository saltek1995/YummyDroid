package me.yummydroid.app.ui

import androidx.compose.ui.input.key.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClientScrollTest {
    @Test fun pageKeysRetainAnOverlapInBothDirections() {
        assertEquals(340f, pageScrollDistance(Key.PageDown, 400))
        assertEquals(-340f, pageScrollDistance(Key.PageUp, 400))
    }

    @Test fun otherKeysAndUnmeasuredPagesRemainAvailableForNavigation() {
        assertNull(pageScrollDistance(Key.DirectionDown, 400))
        assertNull(pageScrollDistance(Key.PageDown, 0))
        assertNull(pageScrollDistance(Key.PageUp, -1))
    }
}
