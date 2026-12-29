package me.yummydroid.app.ui

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AnimeCollectionSummary
import me.yummydroid.app.data.AnimePageCursor
import me.yummydroid.app.data.CollectionEntry
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.RepositoryContent

class CommunityCollectionsTest {
    @Test
    fun resolvingTheSeedTitlePreservesTheDraftAndDoesNotCountAsEditingMembership() = runBlocking {
        val edit = CollectionEdit(newCollectionDraft(ContentLanguage.Ukrainian, 17))
        edit.resolveEntryTitle(17) { id ->
            assertEquals(17L, id)
            "Маяк"
        }
        assertEquals(listOf(CollectionEntry(17, "Маяк")), edit.draft.entries)
        assertFalse(edit.hasEdits())
        val removed = CollectionEdit(newCollectionDraft(ContentLanguage.Ukrainian, 17))
        removed.resolveEntryTitle(17) {
            removed.draft = removed.draft.withoutEntry(17).copy(title = "Новый список")
            "Маяк"
        }
        assertTrue(removed.draft.entries.isEmpty())
        assertEquals("Новый список", removed.draft.title)
        assertEquals(ContentLanguage.Ukrainian, removed.draft.language)
    }

    private val emptyPage = CollectionPage<AnimeCollectionSummary>()

    private suspend fun CollectionPage<AnimeCollectionSummary>.loadCollections(
        fetch: suspend (Int, Int) -> List<AnimeCollectionSummary>,
    ) = load("failed", AnimeCollectionSummary::id) { offset, limit -> RepositoryContent(fetch(offset, limit)) }

    @Test
    fun aFilteredPageKeepsTheRepositoryCursorAndStopsIfItDoesNotAdvance() = runBlocking {
        val hidden = emptyPage.load("failed", AnimeCollectionSummary::id) { _, _ ->
            RepositoryContent(emptyList(), page = AnimePageCursor(37, true))
        }
        assertTrue(hidden.paging.canLoadMore)
        val visible = hidden.requestMore().load("failed", AnimeCollectionSummary::id) { offset, _ ->
            assertEquals(37, offset)
            RepositoryContent(listOf(collection(12)), page = AnimePageCursor(37, true))
        }
        assertEquals(12L, visible.items.single().id)
        assertFalse(visible.paging.canLoadMore)
    }

    @Test
    fun filterMatchesTitleCreatorAndDescriptionOnEveryLoadedPage() {
        val items = listOf(
            collection(1).copy(ownerName = "Anna"),
            collection(2).copy(title = "The Journeys of ANNA"),
            collection(3).copy(description = "Includes Anna and friends"),
            collection(4),
        )
        assertEquals(items.take(3), items.matchingCollections(" anna "))
        assertEquals(items, items.matchingCollections("  "))
        assertTrue(items.matchingCollections("Bob").isEmpty())
    }

    @Test
    fun pagingCountsServerRowsEvenWhenCollectionsOverlapAndStopsOnRepeatedPages() = runBlocking {
        val requests = mutableListOf<Int>()
        val first = emptyPage.loadCollections { offset, limit ->
            requests += offset
            assertEquals(24, limit)
            (1L..24L).map(::collection)
        }
        val second = first.requestMore().loadCollections { offset, _ ->
            requests += offset
            (24L..47L).map(::collection)
        }
        assertTrue(second.paging.canLoadMore)
        assertEquals((1L..47L).toList(), second.items.map { it.id })
        val repeated = second.requestMore().loadCollections { offset, _ ->
            requests += offset
            (24L..47L).map(::collection)
        }
        assertFalse(repeated.paging.canLoadMore)
        assertFalse(repeated.requestMore().paging.isLoadingMore)
        assertEquals(second.items, repeated.items)
        assertEquals(listOf(0, 24, 48), requests)
    }

    @Test
    fun missingIdsDoNotCreateBrokenLinksOrMoveTheCursorBackwards() = runBlocking {
        val result = emptyPage.loadCollections { _, _ ->
            listOf(collection(0), collection(2), collection(2))
        }
        assertEquals(listOf(2L), result.items.map { it.id })
        assertEquals(3, result.paging.nextOffset)
        assertFalse(result.paging.canLoadMore)
    }

    @Test
    fun retryRetainsPreviousResultsAndUsesTheFailedOffset() = runBlocking {
        val first = emptyPage.loadCollections { _, _ -> (1L..24L).map(::collection) }
        val failed = first.requestMore().loadCollections { _, _ -> throw IOException() }
        assertEquals(first.items, failed.items)
        assertEquals("failed", failed.paging.error)
        assertFalse(failed.paging.isLoadingMore)
        val retry = failed.requestMore()
        assertNull(retry.paging.error)
        assertTrue(retry.paging.isLoadingMore)
        val last = retry.loadCollections { offset, _ ->
            assertEquals(24, offset)
            listOf(collection(25))
        }
        assertFalse(last.paging.canLoadMore)
        assertEquals(25, last.items.size)
    }

    @Test
    fun anEmptyResponseIsDistinctFromAnInitialFailure() = runBlocking {
        val failure = emptyPage.loadCollections { _, _ -> throw IOException() }
        assertTrue(failure.items.isEmpty())
        assertEquals("failed", failure.paging.error)
        val empty = failure.requestMore().loadCollections { offset, _ ->
            assertEquals(0, offset)
            emptyList()
        }
        assertTrue(empty.items.isEmpty())
        assertNull(empty.paging.error)
        assertFalse(empty.paging.canLoadMore)
        assertFalse(empty.paging.isLoadingMore)
    }

    @Test
    fun cancellationIsNotReportedAsAnError() {
        assertFailsWith<CancellationException> {
            runBlocking { emptyPage.loadCollections { _, _ -> throw CancellationException() } }
        }
    }

    private fun collection(id: Long) = AnimeCollectionSummary(
        id = id, title = "Collection $id", description = "", ownerName = "", posterUrl = "",
        animeCount = 1, views = 0, likes = 0, dislikes = 0, createdAtSeconds = 0,
    )
}
