package me.yummydroid.app.data

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class PlaybackHistoryTest {
    private val first = PlaybackProgress(
        1, 11, groupKey = "Player|Voice", episode = "1", positionMs = 50, durationMs = 100, updatedAtMs = 1,
    )

    @Test
    fun incompletePagesCannotMasqueradeAsValidOrEmptyHistory() = runBlocking {
        val api = YummyAnimeApi(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val rows = when (request.url.queryParameter("offset")) {
                "0" -> """[{"anime_id":1},{"date":100}]"""
                "100" -> """[{"anime_id":1,"date":100},{"anime_id":2}]"""
                "200" -> """[{"anime_id":1,"date":100}]"""
                else -> "[]"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body("""{"response":$rows}""".toResponseBody()).build()
        }.build())
        assertFailsWith<IOException> { api.getWatchHistory("session", 100, 0) }
        assertFailsWith<IOException> { api.getWatchHistory("session", 100, 100) }
        assertEquals(1L, api.getWatchHistory("session", 100, 200).single().animeId)
        assertTrue(api.getWatchHistory("session", 100, 300).isEmpty())
    }

    @Test
    fun normalizedSnapshotAndJournalKeepOnlyTheCurrentViewersEpisodes() {
        val saved = first.copy(positionMs = -10, durationMs = -1)
        val newer = first.copy(videoId = 12, positionMs = 500, updatedAtMs = 3)
        val second = first.copy(animeId = 2, videoId = 22, episode = "2")
        val cached = listOf(saved, saved, first.copy(animeId = -1))
        val journal = listOf(
            historyWrite(7, newer, emptyList()).copy(sent = true),
            historyWrite(7, second, emptyList()),
            historyWrite(8, newer.copy(updatedAtMs = 4), emptyList()),
            historyWrite(7, newer.copy(updatedAtMs = 5), emptyList()).copy(animeId = 2),
        )
        val clean = saved.copy(positionMs = 0, durationMs = 0)
        val latest = newer.copy(positionMs = 100)
        assertEquals(listOf(clean), cached.withPendingHistory(null, journal))
        assertEquals(listOf(latest, second), cached.withPendingHistory(7, journal))
        assertEquals(listOf(latest), cached.withPendingHistory(7, journal, 1))
        assertEquals(listOf(second), emptyList<PlaybackProgress>().withPendingHistory(7, journal, 2))
        assertEquals(listOf(latest), listOf(latest).withPendingHistory(7, journal, 1))
        assertTrue(cached.withPendingHistory(-1, journal).isEmpty())
        val tie = newer.copy(positionMs = 21)
        assertEquals(
            mapOf(1L to listOf(tie), 2L to listOf(second)),
            (cached + newer + second + tie).normalizedHistoryByTitle(),
        )
    }

    @Test
    fun resetsHideOldRowsButKeepOtherVoicesAndLaterRewatches() {
        val otherVoice = first.copy(videoId = 12, groupKey = "Player|Other")
        val second = first.copy(animeId = 2, videoId = 21)
        val cached = listOf(first, otherVoice, second)
        val reset = historyReset(7, 1, listOf(11), emptyList(), nowMs = 3)
        val one = reset.copy(targetedVideoIds = listOf(11))
        assertEquals(listOf(otherVoice, second), cached.withPendingHistory(7, listOf(one)))
        assertEquals(listOf(second), cached.withPendingHistory(7, listOf(reset)))
        assertEquals(cached, cached.withPendingHistory(8, listOf(reset)))
        val rewatch = first.copy(updatedAtMs = 4)
        assertEquals(listOf(rewatch, second), (cached + rewatch).withPendingHistory(7, listOf(reset)))
        val edit = historyWrite(7, first.copy(updatedAtMs = 3), emptyList())
        assertEquals(listOf(edit.progress, second), cached.withPendingHistory(7, listOf(reset, edit)))
    }
}
