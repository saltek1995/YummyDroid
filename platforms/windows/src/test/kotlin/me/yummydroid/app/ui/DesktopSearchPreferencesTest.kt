package me.yummydroid.app.ui

import java.util.prefs.AbstractPreferences
import java.util.prefs.Preferences
import me.yummydroid.app.data.BrowseFilters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopSearchPreferencesTest {
    private val store = object : AbstractPreferences(null, "") {
        private val values = mutableMapOf<String, String>()

        override fun getSpi(key: String) = values[key]
        override fun putSpi(key: String, value: String) { values[key] = value }
        override fun removeSpi(key: String) { values.remove(key) }
        override fun keysSpi() = values.keys.toTypedArray()
        override fun childrenNamesSpi() = emptyArray<String>()
        override fun childSpi(name: String): AbstractPreferences = error("Unexpected child $name")
        override fun removeNodeSpi() = values.clear()
        override fun syncSpi() = Unit
        override fun flushSpi() = Unit
    }

    @Test
    fun largeValuesSurviveReopeningAndShrinkingLeavesNoPrivateFragments() {
        val search = DesktopSearchPreferences(store)
        val query = "Тайтл".repeat(Preferences.MAX_VALUE_LENGTH)
        val filters = BrowseFilters(creatorTitles = mapOf("22" to query), unfinishedOnly = true)
        search.add(query, profileId = Long.MAX_VALUE)
        search.saveFilters(Long.MAX_VALUE, filters, catalog = false)
        search.add("Guest")
        val reopened = DesktopSearchPreferences(store)
        assertEquals(listOf(query), reopened.read(Long.MAX_VALUE))
        assertEquals(filters, reopened.readFilters(Long.MAX_VALUE, catalog = false))
        assertEquals(BrowseFilters(), reopened.readFilters(Long.MAX_VALUE))
        reopened.remove(query, profileId = Long.MAX_VALUE)
        reopened.saveFilters(Long.MAX_VALUE, BrowseFilters(), catalog = false)
        assertEquals(listOf("Guest"), DesktopSearchPreferences(store).read())
        assertTrue(DesktopSearchPreferences(store).read(Long.MAX_VALUE).isEmpty())
        assertEquals(2, store.keys().size)
        assertTrue(store.keys().none { store.get(it, "").contains("Тайтл") })
    }

    @Test
    fun aMissingPartDoesNotExposeAPartialQuery() {
        val query = "Q".repeat(2 * Preferences.MAX_VALUE_LENGTH + 1)
        DesktopSearchPreferences(store).add(query)
        store.remove(store.keys().single { it.endsWith(".1") })
        val reopened = DesktopSearchPreferences(store)
        assertTrue(reopened.read().isEmpty())
        reopened.add("New")
        assertEquals(listOf("New"), DesktopSearchPreferences(store).read())
        assertEquals(1, store.keys().size)
    }

    @Test
    fun guestCatalogFiltersSurviveASettingsRestartEvenWhenLargerThanOneValue() {
        val settings = DesktopPreferences(store)
        val filters = BrowseFilters(
            creators = setOf("42"),
            creatorTitles = mapOf("42" to "Тайтл".repeat(Preferences.MAX_VALUE_LENGTH)),
        )
        settings.save(settings.current.copy(savedBrowseFilters = filters))
        assertEquals(filters, DesktopPreferences(store).current.savedBrowseFilters)
        settings.save(settings.current.copy(savedBrowseFilters = BrowseFilters()))
        assertTrue(store.keys().none { it.startsWith("client.browse_filters.") })
    }

    @Test
    fun absentPlatformStorageKeepsEditsLocalToThisInstance() {
        val search = DesktopSearchPreferences()
        search.add("Guest")
        search.add("A", profileId = 11, catalog = false)
        assertEquals(listOf("Guest"), search.read())
        assertEquals(listOf("A"), search.read(11, catalog = false))
        assertTrue(search.read(11).isEmpty())
        assertTrue(DesktopSearchPreferences().read().isEmpty())
    }
}
