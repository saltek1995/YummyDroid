package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.RepositoryContent

class DesktopCollectionSearchTest {
    @Test
    fun invalidSearchNeverOpensTheCatalogAndLateResultsStayWithTheirOriginalQuery() = runBlocking {
        val requests = mutableListOf<String>()
        val api = offlineCommunityApi { request ->
            assertEquals("/anime", request.url.encodedPath)
            assertEquals("Bearer session", request.header("Authorization"))
            assertEquals("0", request.url.queryParameter("offset"))
            val term = assertNotNull(request.url.queryParameter("q"))
            requests += term
            if (term == "Первый") """[{"anime_id":1,"title":"Первый"}]""" else "[]"
        }
        val state = CollectionLookupState(desktopCollectionLookup(api, "session"))
        for (invalid in listOf("", "  ", " Я ")) {
            state.edit(invalid)
            assertFalse(state.canSearch)
            state.search()
            assertNull(state.results)
        }

        state.edit(" Первый ")
        state.search()
        val first = assertNotNull(state.results)
        assertFalse(state.canSearch)
        state.search()
        assertSame(first, state.results)
        state.edit("  А & Б+ ")
        assertNull(state.results)
        state.search()
        val second = assertNotNull(state.results)
        second.load()
        first.load()
        assertEquals(listOf("А & Б+", "Первый"), requests)
        assertEquals(1L, first.rows.single().id)
        assertSame(second, state.results)
        assertTrue(second.rows.isEmpty())
        assertFalse(second.failed)
        assertNull(second.nextOffset)
        state.edit("")
        assertNull(state.results)
    }

    @Test
    fun retriesCountAllServerRowsAndPreservePreviouslyLoadedTitles() = runBlocking {
        val offsets = mutableListOf<String>()
        val api = offlineCommunityApi { request ->
            assertEquals("Поиск", request.url.queryParameter("q"))
            assertEquals("24", request.url.queryParameter("limit"))
            offsets += assertNotNull(request.url.queryParameter("offset"))
            when (offsets.size) {
                1 -> (1..24).joinToString(prefix = "[", postfix = "]") {
                    when (it) {
                        1 -> """{"anime_id":0,"title":"Нет ID"}"""
                        2 -> """{"anime_id":2,"title":" "}"""
                        else -> """{"anime_id":3,"title":"Первый"}"""
                    }
                }
                2 -> throw IOException("offline")
                else -> """[{"anime_id":3,"title":"Первый"},{"anime_id":4,"title":"Второй"}]"""
            }
        }
        val state = CollectionLookupState(desktopCollectionLookup(api, "session"))
        state.edit("Поиск")
        state.search()
        val feed = assertNotNull(state.results)
        feed.load()
        assertEquals(listOf(3L), feed.rows.map { it.id })
        assertEquals(24, feed.nextOffset)
        feed.load()
        assertTrue(feed.failed)
        assertEquals("Первый", feed.rows.single().title)
        assertEquals(24, feed.nextOffset)
        feed.load()
        assertFalse(feed.failed)
        assertEquals(listOf(3L, 4L), feed.rows.map { it.id })
        assertNull(feed.nextOffset)
        feed.load()
        assertEquals(listOf("0", "24", "24"), offsets)
    }

    @Test
    fun filteredPagesUseTheirOwnCursorAndARepeatingPageStopsTheLookup() = runBlocking {
        val api = offlineCommunityApi { """[{"anime_id":7,"title":"Город"}]""" }
        val offsets = mutableListOf<Int>()
        val lookup = CollectionLookup { request ->
            offsets += request.offset
            val rows = if (request.offset == 0) emptyList() else request.load(api, null)
            RepositoryContent(rows, page = AnimePageCursor(request.offset + 31, canLoadMore = true))
        }
        val state = CollectionLookupState(lookup, "Город")
        state.search()
        val feed = assertNotNull(state.results)
        feed.load()
        assertTrue(feed.rows.isEmpty())
        assertEquals(31, feed.nextOffset)
        feed.load()
        assertEquals(7L, feed.rows.single().id)
        feed.load()
        assertNull(feed.nextOffset)
        feed.load()
        assertEquals(listOf(0, 31, 62), offsets)
    }
}
