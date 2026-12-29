package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClientSearchPreferencesTest {
    private val values = mutableMapOf<String, String>()

    private fun open() = object : ClientSearchPreferences() {
        override fun readString(key: String) = values[key]
        override fun writeString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    @Test
    fun previousKeysKeepGuestProfilesAndListsSeparate() {
        values["history"] = listOf("  Мой \t запрос ", "мой запрос", "", "Я").encodeAppJson()
        values["watch_history"] = listOf("Я", "я", "  Ещё  ").encodeAppJson()
        values["profile_11_history"] = listOf("First").encodeAppJson()
        values["profile_11_watch_history"] = listOf("A").encodeAppJson()
        val search = open()
        assertEquals(listOf("Мой запрос"), search.read())
        assertEquals(listOf("Я", "Ещё"), search.read(catalog = false))
        assertEquals(listOf("First"), search.read(11))
        assertEquals(listOf("A"), search.read(11, catalog = false))
        assertTrue(search.read(12).isEmpty())
        assertTrue(search.read(12, catalog = false).isEmpty())
        search.add("X", profileId = 12)
        search.add("X", profileId = 12, catalog = false)
        assertFalse("profile_12_history" in values)
        assertEquals(listOf("X").encodeAppJson(), values["profile_12_watch_history"])
        assertEquals(listOf("A"), open().read(11, catalog = false))
    }

    @Test
    fun immediateAndStoredEditsUseTheSameUndoPositionAndEightEntryLimit() {
        val search = open()
        for (index in 1..10) search.add("Title $index")
        val original = (10 downTo 3).map { "Title $it" }
        assertEquals(original, search.read())
        val reduced = original.editedSearchHistory("title   8", catalog = true, restoreAt = null)
        assertEquals(original - "Title 8", reduced)
        assertEquals(reduced, search.remove("  TITLE\t8 "))
        assertEquals(original, search.add("Title 8", index = 2))
        assertEquals(original, open().read())
        assertEquals("TITLE 8", search.add("TITLE   8", index = -1).first())
        assertEquals("Title 8", search.add("Title 8", index = Int.MAX_VALUE).last())
        assertEquals(8, open().read().size)
    }

    @Test
    fun catalogUsesTheViewersFiltersAndOnlyGuestsUseSettingsWithoutMarks() {
        val guest = BrowseFilters(genres = setOf("guest"), userMarks = setOf("0"), excludedUserMarks = setOf("1"))
        val saved = BrowseFilters(sort = AnimeSort.Year, sortForward = true, unfinishedOnly = true, userMarks = setOf("3"))
        values["profile_11_filters"] = saved.encodeAppJson()
        val search = open()
        assertEquals(saved.normalizedForCatalog(), search.restoreCatalogFilters(11, guest))
        assertEquals(BrowseFilters(), search.restoreCatalogFilters(12, guest))
        assertEquals(BrowseFilters(genres = setOf("guest")), search.restoreCatalogFilters(null, guest))
        search.saveFilters(11, saved, catalog = false)
        search.saveFilters(null, guest, catalog = false)
        search.saveFilters(11, BrowseFilters(unfinishedOnly = true))
        assertFalse("profile_11_filters" in values)
        assertEquals(saved, open().readFilters(11, catalog = false))
        assertEquals(guest, open().readFilters(null, catalog = false))
        assertEquals(BrowseFilters(), open().readFilters(12, catalog = false))
    }

    @Test
    fun malformedEntriesCannotExposeGuestDataAndTheNextEditRepairsThem() {
        val search = open()
        search.add("Guest")
        values["profile_22_history"] = "broken"
        values["profile_22_filters"] = "[]"
        assertTrue(search.read(22).isEmpty())
        assertEquals(BrowseFilters(), search.readFilters(22))
        search.add("Profile", profileId = 22)
        search.saveFilters(22, BrowseFilters(sortForward = true, fromYear = 2020))
        assertEquals(listOf("Profile"), open().read(22))
        assertEquals(BrowseFilters(fromYear = 2020), open().readFilters(22))
        assertEquals(listOf("Guest"), open().read())
    }
}
