package me.yummydroid.app

import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.DownloadSourcePolicy
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadSourceKey

class DownloadRetrySourcesTest {
    private val original = VideoVariant(
        id = 1, animeId = 32, episode = "1", index = 1, player = "Player", dubbing = "Voice A",
        url = "https://media.example.test/1.mp4?expired", durationSeconds = null, views = 0,
        sourceQualities = listOf(SourceQuality(1080)),
    )
    private val renewed = original.copy(url = "https://media.example.test/1.mp4?new")
    private val mirror = original.copy(id = 2, url = "https://media.example.test/2.mp4")

    @Test
    fun retryAndRepeatedAttemptAfterCooldownRefreshOnlyTheSelectedVideo() = runBlocking {
        var refreshes = 0
        val sources = DownloadRetrySources(
            listOf(original), original, PreferredQuality.P1080, DownloadSourcePolicy.ProviderResolver,
        ) {
            if (++refreshes == 1) listOf(mirror, renewed) else listOf(renewed)
        }
        assertEquals(original, sources.forAttempt(1) { false }?.selected)
        assertEquals(0, refreshes)
        val retry = sources.forAttempt(2) { false }!!
        assertEquals(renewed, retry.selected)
        assertEquals(listOf(renewed), retry.candidates)
        assertEquals(renewed, sources.forAttempt(2) { false }?.selected)
        assertEquals(2, refreshes)
    }

    @Test
    fun restoredTicketUsesTheSavedSourceKeyWhenTheUrlWasDiscarded() = runBlocking {
        val ticket = original.copy(url = "")
        val current = renewed.copy(sourceQualities = emptyList())
        val sources = DownloadRetrySources(
            listOf(ticket), ticket, PreferredQuality.P1080, DownloadSourcePolicy.Mp4ProviderResolver,
            refreshOnStart = true, requestedSourceKey = original.downloadSourceKey,
        ) { listOf(mirror, current.copy(url = "https://other.example.test/1.mp4"), current) }
        assertEquals(DownloadAttemptSources(current, listOf(current)), sources.forAttempt(1) { false })
    }

    @Test
    fun aRemovedOrIneligibleSourceCannotBringBackItsOriginalAddress() = runBlocking {
        for (offered in listOf(
            emptyList(),
            listOf(mirror),
            listOf(renewed.copy(player = "Other")),
            listOf(renewed.copy(playerId = 4)),
            listOf(renewed.copy(url = "https://other.example.test/1.mp4")),
            listOf(renewed.copy(animeId = 33)),
            listOf(renewed.copy(episode = "2")),
            listOf(renewed.copy(dubbing = "Voice B")),
            listOf(renewed.copy(url = "")),
            listOf(mirror, renewed.copy(sourceQualities = listOf(SourceQuality(720)))),
        )) {
            val sources = DownloadRetrySources(
                listOf(original, mirror), original, PreferredQuality.P1080, DownloadSourcePolicy.ProviderResolver,
                refreshOnStart = true,
            ) { offered }
            assertNull(sources.forAttempt(1) { false })
        }
    }

    @Test
    fun aRefreshTimeoutRetriesTheLookupAndNeverTransfersTheExpiredUrl() = runBlocking {
        var refreshes = 0
        val sources = DownloadRetrySources(
            listOf(original), original, PreferredQuality.P1080, DownloadSourcePolicy.ProviderResolver,
            refreshOnStart = true,
        ) {
            if (++refreshes == 1) throw SocketTimeoutException()
            listOf(renewed)
        }
        val transfers = mutableListOf<VideoVariant>()
        val result = DownloadExecutionLimits().execute(
            shouldStop = { false }, wait = {},
        ) { attempt ->
            val selected = sources.forAttempt(attempt) { false }!!.selected
            transfers += selected
            Result.success(selected)
        }
        assertEquals(renewed, result?.result?.getOrThrow())
        assertEquals(2, refreshes)
        assertEquals(listOf(renewed), transfers)
    }

    @Test
    fun aFailedLookupIsDistinctFromNoMatchAndCannotRetryOnlyBecauseOfOldMirrors() = runBlocking {
        val failure = IOException("refresh failed")
        val sources = DownloadRetrySources(
            listOf(original, mirror), original, PreferredQuality.P1080, DownloadSourcePolicy.ProviderResolver,
            refreshOnStart = true,
        ) { throw failure }
        val outcome = DownloadExecutionLimits().execute(
            shouldStop = { false }, wait = { error("stale mirrors") },
        ) { attempt ->
            Result.success(sources.forAttempt(attempt) { false })
        }
        assertSame(failure, outcome?.result?.exceptionOrNull())
    }

    @Test
    fun aPauseBeforeLookupAndAViewerChangeDuringLookupBothStopResolution() = runBlocking {
        var stopped = true
        var calls = 0
        val sources = DownloadRetrySources(
            listOf(original), original, PreferredQuality.Auto, DownloadSourcePolicy.ProviderResolver,
            refreshOnStart = true,
        ) {
            calls++
            stopped = true
            listOf(renewed)
        }
        assertNull(sources.forAttempt(1) { stopped })
        assertEquals(0, calls)
        stopped = false
        assertNull(sources.forAttempt(1) { stopped })
        assertEquals(1, calls)
    }

    @Test
    fun cancellationDuringRefreshEscapesTheScheduler() = runBlocking {
        val sources = DownloadRetrySources(
            listOf(original), original, PreferredQuality.Auto, DownloadSourcePolicy.ProviderResolver,
            refreshOnStart = true,
        ) { throw CancellationException() }
        assertFailsWith<CancellationException> {
            DownloadExecutionLimits().execute(shouldStop = { false }, wait = { error("cancelled") }) { attempt ->
                Result.success(sources.forAttempt(attempt) { false })
            }
        }
        Unit
    }
}
