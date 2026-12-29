package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class TitleMarkActionsTest {
    @Test
    fun removingTheStatusKeepsTheFavoriteAfterACommittedWriteAndFailedRead() = runBlocking {
        val requests = mutableListOf<String>()
        val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("Bearer viewer", request.header("Authorization"))
            requests += request.method + " " + request.url.encodedPath
            val response = when (requests.size) {
                1 -> """{"list":2,"is_favorite":true}"""
                2 -> "{}"
                else -> throw IOException("offline during refresh")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":$response}""".toResponseBody()).build()
        }.build())
        val marks = TitleMarkActions(api, "viewer")
        val initial = marks.load(42)
        assertEquals(UserAnimeMark(UserAnimeListMark.Watched, true), initial)
        val automatic = MarkIntent.ListMark(UserAnimeListMark.Watching, preserveWatched = true)
        assertFalse(automatic.changes(initial))
        assertEquals(initial, marks.commit(42, initial, automatic).value)
        val result = marks.commit(42, initial, MarkIntent.ListMark(null))
        assertNotNull(result.refreshFailure)
        assertEquals(UserAnimeMark(isFavorite = true), result.value)
        assertEquals(listOf("GET /anime/42/list", "DELETE /anime/42/list", "GET /anime/42/list"), requests)
    }

    @Test
    fun aSuccessfulRefreshWinsAndRejectedOrCancelledEditsNeverCommit() = runBlocking {
        val previous = UserAnimeMark(UserAnimeListMark.Planned)
        val latest = UserAnimeMark(UserAnimeListMark.Watching, true)
        val favorite = MarkIntent.Favorite(true)
        val marks = TitleMarkActions({ previous }) { id, _ ->
            when (id) {
                1L -> latest
                2L -> throw IOException("rejected")
                else -> throw CancellationException()
            }
        }
        val result = marks.commit(1, previous, favorite)
        assertNull(result.refreshFailure)
        assertEquals(latest, result.value)
        assertFailsWith<IOException> { marks.commit(2, previous, favorite) }
        assertFailsWith<CancellationException> { marks.commit(3, previous, favorite) }
        assertFalse(favorite.changes(latest))
        assertTrue(MarkIntent.Favorite(false).changes(latest))
    }

    @Test
    fun aCommittedRatingIsIndependentOfThePublicHistogram() = runBlocking {
        val edits = mutableListOf<Int?>()
        val ratings = TitleRatingActions { _, value ->
            edits += value
            if (value == 7) throw CommittedMutationRefreshException(IOException())
            AnimeRatingSummary(listOf(AnimeRatingBucket(6, 3), AnimeRatingBucket(10, 1)))
        }
        var confirmations = 0
        val confirm: suspend (Long) -> Int? = { confirmations++; 9 }
        val voted = ratings.commit(42, 8, confirm)
        assertEquals(9, voted.value.userRating)
        assertEquals(7.0, voted.value.average)
        val saved = ratings.commit(42, 7, confirm)
        assertNotNull(saved.refreshFailure)
        assertEquals(7, saved.value.userRating)
        val removed = ratings.commit(42, null, confirm)
        assertNull(removed.value.userRating)
        assertEquals(7.0, removed.value.average)
        assertFailsWith<IllegalArgumentException> { ratings.commit(42, 0) }
        assertFailsWith<IllegalArgumentException> { ratings.commit(42, 11) }
        assertEquals(1, confirmations)
        assertEquals(listOf(8, 7, null), edits)
    }
}
