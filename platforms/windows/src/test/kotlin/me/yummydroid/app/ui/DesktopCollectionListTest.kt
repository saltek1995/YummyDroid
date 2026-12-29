package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.CollectionAccess
import me.yummydroid.app.data.readCollection

class DesktopCollectionListTest {
    @Test
    fun titleFeedKeepsItsFilterOnRetryAndOnlySendsCredentialsForMine() = runBlocking {
        val requests = mutableListOf<String>()
        val api = offlineCommunityApi { request ->
            val offset = request.url.queryParameter("offset")
            requests += "${request.url.encodedPath}@$offset"
            assertEquals("24", request.url.queryParameter("limit"))
            when (request.url.encodedPath) {
                "/anime/17/collections" -> {
                    assertNull(request.header("Authorization"))
                    assertNull(request.url.queryParameter("owner_id"))
                    when (offset) {
                        "0" -> (1..24).joinToString(prefix = "[", postfix = "]") { """{"id":$it,"public":false}""" }
                        "24" -> if (requests.size == 2) throw IOException() else """[{"id":25,"title":"Лето"}]"""
                        else -> throw AssertionError("Unexpected offset $offset")
                    }
                }
                "/collection" -> {
                    assertEquals("Bearer active", request.header("Authorization"))
                    assertEquals("42", request.url.queryParameter("owner_id"))
                    """[{"id":8,"owner":{"id":42},"public":false}]"""
                }
                else -> throw AssertionError("Unexpected collection request")
            }
        }
        val access = CollectionAccess(42, "active")
        val feed = api.desktopCollectionFeed(null, access, animeId = 17)
        feed.load()
        assertTrue(feed.rows.isEmpty())
        assertEquals(24, feed.nextOffset)
        feed.load()
        assertTrue(feed.failed)
        assertEquals(24, feed.nextOffset)
        feed.load()
        assertFalse(feed.failed)
        assertEquals(25L, feed.rows.single().id)
        assertNull(feed.nextOffset)
        val mine = api.desktopCollectionFeed(42, access, animeId = 17)
        mine.load()
        assertEquals(8L, mine.rows.single().id)
        assertEquals(
            listOf("/anime/17/collections@0", "/anime/17/collections@24", "/anime/17/collections@24", "/collection@0"),
            requests,
        )
    }

    @Test
    fun countsFromOpenedCollectionsStayInTheCurrentListUntilInvalidation() = runBlocking {
        val requests = mutableListOf<String>()
        val api = offlineCommunityApi { request ->
            val path = request.url.encodedPath
            requests += path
            when (path) {
                "/collection" -> """[{"id":1,"animes":[]},{"id":2,"count":0}]"""
                "/collection/1" -> """{"id":1,"animes":[{"anime_id":4,"title":"Аниме"}]}"""
                else -> throw AssertionError("Unexpected collection request $path")
            }
        }
        val state = DesktopCollectionListState()
        val feed = api.desktopCollectionFeed(null, CollectionAccess(null, null))
        state.load(feed)
        val (first, second) = feed.rows
        assertNull(state.countFor(first))
        assertEquals(0, state.countFor(second))

        state.open(first.id)
        checkNotNull(state.selected).update(api.readCollection(first.id, null, null))
        state.selected = null
        state.search("зима")
        state.search("")
        assertEquals(1, state.countFor(first))
        assertEquals(0, state.countFor(second))
        assertNull(DesktopCollectionListState().countFor(first))
        state.invalidate()
        assertNull(state.countFor(first))
        assertEquals(listOf("/collection", "/collection/1"), requests)
    }

    @Test
    fun searchMatchesTitleAuthorAndDescriptionWithoutFetchingMorePages() = runBlocking {
        var calls = 0
        val api = offlineCommunityApi { request ->
            calls++
            assertNull(request.header("Authorization"))
            assertNull(request.url.queryParameter("owner_id"))
            """[{"id":1,"title":"Летний день"},{"id":2,"owner":{"nickname":"Лето"}},
                {"id":3,"description":"Зимний лес"},{"id":4,"title":"Осень","public":false}]"""
        }
        val feed = api.desktopCollectionFeed(null, CollectionAccess(42, "active"))
        feed.load()
        assertSame(feed.rows, feed.rows.matchingCollections("  "))
        assertEquals(listOf(1L, 2L), feed.rows.matchingCollections(" ЛЕТ ").map { it.id })
        assertEquals(3L, feed.rows.matchingCollections("ЛЕС").single().id)
        assertTrue(feed.rows.matchingCollections("осень").isEmpty())
        assertEquals(1, calls)
    }

    @Test
    fun onlyTheSignedInOwnerCanSeePrivateRows() = runBlocking {
        val headers = mutableListOf<String?>()
        val api = offlineCommunityApi { request ->
            headers += request.header("Authorization")
            assertEquals("17", request.url.queryParameter("owner_id"))
            """[{"id":1,"owner":{"id":17},"public":false},{"id":2,"owner":{"id":17},"public":true},
                {"id":3,"owner":{"id":42},"public":true}]"""
        }
        val mine = api.desktopCollectionFeed(17, CollectionAccess(17, "active"))
        mine.load()
        assertEquals(listOf(1L, 2L), mine.rows.map { it.id })
        val other = api.desktopCollectionFeed(17, CollectionAccess(42, "active"))
        other.load()
        assertEquals(2L, other.rows.single().id)
        for ((viewer, token) in listOf(17L to null, 17L to "  ", 0L to "active", null to "active")) {
            val access = CollectionAccess(viewer, token)
            assertNull(access.viewerId)
            assertNull(access.token)
            val guest = api.desktopCollectionFeed(17, access)
            guest.load()
            assertFalse(guest.failed)
            assertEquals(2L, guest.rows.single().id)
        }
        assertEquals(listOf("Bearer active", null, null, null, null, null), headers)
    }

    @Test
    fun refreshCountsFilteredPagesAndRetriesTheFailedRawOffset() = runBlocking {
        val offsets = mutableListOf<Int>()
        val api = offlineCommunityApi { request ->
            assertNull(request.header("Authorization"))
            val offset = checkNotNull(request.url.queryParameter("offset")).toInt()
            offsets += offset
            when (offset) {
                0 -> (1..24).joinToString(prefix = "[", postfix = "]") {
                    """{"id":$it,"owner":{"id":17},"public":false}"""
                }
                24 -> if (offsets.size == 2) throw IOException() else
                    (1..24).joinToString(prefix = "[", postfix = "]") { """{"id":26,"owner":{"id":17}}""" }
                48 -> """[{"id":27,"owner":{"id":17}}]"""
                else -> throw AssertionError("Unexpected offset $offset")
            }
        }
        val state = DesktopCollectionListState()
        val access = CollectionAccess(42, "active")
        val feed = api.desktopCollectionFeed(17, access)
        state.load(feed)
        assertTrue(feed.rows.isEmpty())
        assertEquals(24, feed.nextOffset)
        assertEquals(listOf(0), offsets)
        state.load(feed)
        assertTrue(feed.failed)
        assertTrue(feed.rows.isEmpty())
        assertEquals(24, feed.nextOffset)
        state.load(feed)
        assertFalse(feed.failed)
        assertEquals(26L, feed.rows.single().id)
        assertEquals(48, feed.nextOffset)

        state.search("зима")
        val refreshed = api.desktopCollectionFeed(17, access)
        state.load(refreshed)
        assertSame(refreshed, state.feed)
        assertEquals("зима", state.query)
        assertEquals(48, refreshed.nextOffset)
        state.load(refreshed)
        assertNull(refreshed.nextOffset)
        assertEquals(listOf(26L, 27L), refreshed.rows.map { it.id })
        assertEquals(listOf(0, 24, 24, 0, 24, 48), offsets)
    }
}
