package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.NotificationCategory.Comments
import me.yummydroid.app.data.NotificationCategory.Episodes
import me.yummydroid.app.data.NotificationCategory.Messages
import me.yummydroid.app.data.NotificationCategory.News
import me.yummydroid.app.data.NotificationCategory.Other

class NotificationCategoryTest {
    private val preferences = InMemorySharedPreferences()
    private fun store(id: Long = 1L) = SubscriptionNotificationStore(preferences, id) { 0L }

    @Test
    fun typesTakePrecedenceOverSubtypesAndUnknownKindsGoToOther() {
        val episode = siteNotification(1)
        assertEquals(Episodes, episode.category())
        assertEquals(Comments, episode.copy(type = " COMMENT ").category())
        assertEquals(Messages, episode.copy(type = "user", subType = "new_message").category())
        assertEquals(News, episode.copy(type = "news").category())
        assertEquals(Other, episode.copy(type = "unknown", title = "Episode 7").category())
        assertEquals(Other, episode.copy(type = "", subType = "").category())
    }

    @Test
    fun categorySelectionPersistsPerProfileAndResetRestoresEverything() {
        assertTrue(store().disabledCategories().isEmpty())
        store().setDisabledCategories(setOf(Episodes, Comments))
        assertEquals(setOf(Episodes, Comments), store().disabledCategories())
        assertTrue(store(2).disabledCategories().isEmpty())
        store(2).setDisabledCategories(ProfileNotificationCategory.entries.toSet())
        assertEquals(ProfileNotificationCategory.entries.toSet(), store(2).disabledCategories())
        store().setDisabledCategories(emptySet())
        assertTrue(store().disabledCategories().isEmpty())
        store(0).setDisabledCategories(setOf(Other))
        assertTrue(store(0).disabledCategories().isEmpty())
    }

    @Test
    fun profileListAndRestoredSystemSummaryExcludeTheSameCategoriesWithoutMarkingRead() {
        val notices = listOf(
            siteNotification(1).copy(type = "comment"),
            siteNotification(2).copy(type = "future_type"),
            siteNotification(3, viewed = true).copy(type = "comment"),
        ) + (4L..30L).map { siteNotification(it) }
        val store = store()
        store.saveUnreadShadeItems(notices)
        store.setDisabledCategories(setOf(Episodes, Other))
        val disabled = store.disabledCategories()
        assertEquals(listOf(1L, 3L), notices.excludingCategories(disabled).map { it.id })
        val restored = store.unreadShadeItems()
        val filtered = notificationShadeSnapshot(notices.count { !it.viewed }, restored, disabled)
        assertEquals(1, filtered.count)
        assertEquals(listOf(1L), filtered.items.map { it.id })
        assertEquals(29, notices.count { !it.viewed })
        assertEquals(29, notificationShadeSnapshot(29, restored, emptySet()).count)
        assertEquals(0, notificationShadeSnapshot(29, restored, ProfileNotificationCategory.entries.toSet()).count)
    }

    @Test
    fun mutedEpisodesAreNotReplayedWhenTheCategoryIsEnabledAgain() {
        val store = store()
        val old = siteNotification(1)
        val muted = siteNotification(2)
        val fresh = siteNotification(3)
        assertTrue(store.episodeAlerts(listOf(old)).isEmpty())
        store.setDisabledCategories(setOf(Episodes))
        assertTrue(store.episodeAlerts(listOf(muted)).isEmpty())
        assertTrue(store.isSeen(muted))
        assertFalse(muted.viewed)
        store.setDisabledCategories(setOf(Comments))
        assertEquals(listOf(fresh), store.episodeAlerts(listOf(old, muted, fresh)))
    }

    @Test
    fun legacyItemsAndUnclassifiedCountsCannotRevealMutedNotifications() {
        val json = """[{"id":1,"title":"Old title","text":"","dateSeconds":100}]"""
        val legacy = decodeNotificationShadeItems(json)
        assertEquals(1, legacy.size)
        assertEquals(7, notificationShadeSnapshot(7, legacy, emptySet()).count)
        val muted = notificationShadeSnapshot(7, legacy, setOf(Episodes))
        assertEquals(0, muted.count)
        assertTrue(muted.items.isEmpty())
        assertEquals(0, notificationShadeSnapshot(7, emptyList(), setOf(Comments)).count)
    }
}
