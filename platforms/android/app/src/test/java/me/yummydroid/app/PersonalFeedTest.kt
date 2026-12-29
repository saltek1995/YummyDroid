package me.yummydroid.app

import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.ui.feedSchedule

class PersonalFeedTest {
    @Test
    fun allSevenSectionsStartVisibleAndOnlyTheChosenViewerOptsIn() {
        val prefs = InMemorySharedPreferences()
        val store = PersonalFeedStorage(prefs)
        val defaults = store.load(null)
        assertEquals(7, defaults.visible.toSet().size)
        assertFalse(defaults.onLaunch)
        val changed = defaults.move(FeedSection.History, -defaults.order.lastIndex)
            .toggle(FeedSection.Upcoming).copy(onLaunch = true)
        store.save(42, changed)
        val reopened = PersonalFeedStorage(prefs)
        assertEquals(changed, reopened.load(42))
        assertEquals(FeedSection.History, reopened.load(42).visible.first())
        assertFalse(FeedSection.Upcoming in reopened.load(42).visible)
        assertEquals(defaults, reopened.load(43))
        assertEquals(defaults, reopened.load(null))
        assertEquals(changed.order, changed.toggle(FeedSection.Upcoming).visible)
    }

    @Test
    fun missingAndUnknownRowsAreRepairedAndTheLastSectionCannotBeHidden() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("guest_order", "Library,Library,Removed,History")
            .putStringSet("guest_hidden", FeedSection.entries.mapTo(mutableSetOf()) { it.name }).apply()
        val restored = PersonalFeedStorage(prefs).load(null)
        assertEquals(FeedSection.entries.toSet(), restored.visible.toSet())
        assertEquals(listOf(FeedSection.Library, FeedSection.History), restored.visible.take(2))
        assertEquals(restored, restored.move(FeedSection.Library, -1))
        val one = restored.order.fold(restored) { current, section -> current.toggle(section) }
        assertEquals(listOf(restored.order.last()), one.visible)
    }

    @Test
    fun retiredSectionsAreDroppedWithoutChangingOtherFeedPreferences() {
        val prefs = InMemorySharedPreferences()
        prefs.edit().putString("profile_42_order", "History,Continue,Library,Episodes,Latest")
            .putStringSet("profile_42_hidden", setOf("Continue", "Episodes", "Library"))
            .putBoolean("profile_42_launch", true).apply()
        val restored = PersonalFeedStorage(prefs).load(42)
        assertEquals(listOf(FeedSection.History, FeedSection.Latest), restored.visible.take(2))
        assertEquals(setOf(FeedSection.Library), restored.hidden)
        assertFalse(restored.order.any { it.name == "Continue" || it.name == "Episodes" })
        assertEquals(true, restored.onLaunch)
    }

    @Test
    fun aSingleRetiredSectionKeepsOtherSourcesHiddenAfterMigration() {
        val prefs = InMemorySharedPreferences()
        val store = PersonalFeedStorage(prefs)
        for ((removed, replacement) in mapOf("Episodes" to FeedSection.Schedule, "Continue" to FeedSection.History)) {
            prefs.edit().putString("guest_order", removed + "," + FeedSection.entries.joinToString(",") { it.name })
                .putStringSet("guest_hidden", FeedSection.entries.mapTo(mutableSetOf()) { it.name }).apply()
            val restored = store.load(null)
            assertEquals(listOf(replacement), restored.visible)
            store.save(null, restored)
            assertEquals(restored, store.load(null))
            assertFalse(removed in prefs.getString("guest_order", null).orEmpty())
        }
    }

    @Test
    fun scheduleOnlyShowsTheClosestFutureBroadcastPerUnfinishedTitle() {
        fun entry(id: Long, time: Long, aired: Int = 3) = ScheduleAnime(watchHistoryAnime(id), aired, 5, 0, time)
        val rows = feedSchedule(
            listOf(entry(1, 200), entry(2, 99), entry(3, 110), entry(3, 150), entry(4, 101, aired = 5)),
            Instant.ofEpochSecond(100), ZoneOffset.UTC,
        )
        assertEquals(listOf(3L, 1L), rows.map { it.id })
        assertEquals(110L, rows.first().airing?.time?.toEpochSecond())
        assertEquals(4, rows.first().airing?.number)
    }
}
