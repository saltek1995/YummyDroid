package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.ProfileNotificationUpdate

class ProfileNotificationCoordinatorTest {
    @Test
    fun updateGatePostsForEachSupportedTrigger() {
        var now = 1_000L
        val gate = NotificationUpdateGate(minIntervalMs = 100L) { now }

        assertTrue(gate.shouldPost())
        assertFalse(gate.shouldPost())

        now = 1_050L
        assertTrue(gate.shouldPost(force = true))
        assertFalse(gate.shouldPost())

        now = 900L
        assertTrue(gate.shouldPost())

        now = 901L
        gate.reset()
        assertTrue(gate.shouldPost())

        now = 1_001L
        assertTrue(gate.shouldPost())
    }

    @Test
    fun onlyChangesConfirmedByTheSiteCancelSystemNotifications() {
        val notifications = listOf(siteNotification(7), siteNotification(8))
        assertEquals(listOf(7L), ProfileNotificationUpdate.MarkRead(7).cancelledNotificationIds(notifications))
        assertEquals(listOf(7L, 8L), ProfileNotificationUpdate.MarkAllRead.cancelledNotificationIds(notifications))
        assertEquals(listOf(7L), ProfileNotificationUpdate.Delete(setOf(7L)).cancelledNotificationIds(notifications))
        assertEquals(emptyList(), ProfileNotificationUpdate.Partial.cancelledNotificationIds(notifications))
    }
}
