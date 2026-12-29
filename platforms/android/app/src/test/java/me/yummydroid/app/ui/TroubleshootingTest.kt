package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.AppRoute
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.DownloadQueueSnapshot
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.DownloadTaskUi
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState

class TroubleshootingTest {
    @Test
    fun recordingIsOptInAndDisablingErasesTheSession() {
        val recorder = TroubleshootingRecorder { 0L }
        val offline = YummyDroidUiState(networkUnavailable = true)
        recorder.observe(offline)
        assertFalse(recorder.enabled)
        assertTrue(recorder.entries.isEmpty())
        recorder.record(true)
        recorder.observe(offline)
        assertEquals(TroubleshootingEvent.NetworkUnavailable, recorder.entries.last().event)
        recorder.record(false)
        recorder.observe(offline.copy(networkUnavailable = false))
        assertTrue(recorder.entries.isEmpty())
        recorder.record(true)
        recorder.observe(YummyDroidUiState())
        assertEquals(listOf(TroubleshootingEvent.Started), recorder.entries.map { it.event })
    }

    @Test
    fun recordsEachTransitionOnceAndUsesOnlyElapsedTime() {
        var time = 3_900_000L
        val recorder = TroubleshootingRecorder { time }
        recorder.record(true)
        val offline = YummyDroidUiState(networkUnavailable = true)
        time += 63_948
        recorder.observe(offline)
        recorder.observe(offline.copy(searchQuery = "private query"))
        assertEquals(2, recorder.entries.size)
        assertEquals("+01:03  Offline", recorder.entries.last().line("Offline"))
        recorder.clear()
        recorder.observe(offline)
        assertTrue(recorder.entries.isEmpty())
        time += 3_000
        recorder.observe(offline.copy(networkUnavailable = false))
        assertEquals(TroubleshootingEntry(3, TroubleshootingEvent.NetworkAvailable), recorder.entries.single())
    }

    @Test
    fun recordsOnlyKnownCategoriesAndDropsRawErrorsNamesAndIds() {
        val privateValue = "private-44903 https://example.test/secret?token=private"
        val recorder = TroubleshootingRecorder { 0L }
        val task = DownloadTaskUi(
            id = 44903, animeId = 44903, videoId = 44903, title = privateValue, episodeTitle = privateValue,
            message = privateValue, state = DownloadTaskState.Failed,
        )
        recorder.record(true)
        recorder.observe(
            YummyDroidUiState(
                route = AppRoute.Details(44903),
                auth = AuthUiState(error = privateValue),
                details = LoadState.Error(privateValue),
                downloadQueue = DownloadQueueSnapshot(listOf(task)),
                playerStream = LoadState.Error(privateValue),
            ),
        )
        assertEquals(
            listOf(
                TroubleshootingEvent.Started, TroubleshootingEvent.AccountError,
                TroubleshootingEvent.DetailsError, TroubleshootingEvent.DownloadFailed,
            ),
            recorder.entries.map { it.event },
        )
        val output = recorder.entries.joinToString { it.line(it.event.name) }
        for (sensitive in listOf("private", "44903", "token", "https")) assertFalse(sensitive in output)
    }

    @Test
    fun longSessionsKeepOnlyTheLastFortyEvents() {
        var time = 0L
        val recorder = TroubleshootingRecorder { time }
        recorder.record(true)
        repeat(100) {
            time += 1000
            recorder.observe(YummyDroidUiState(networkUnavailable = it % 2 == 0))
        }
        assertEquals(40, recorder.entries.size)
        assertEquals(61L, recorder.entries.first().seconds)
        assertEquals(100L, recorder.entries.last().seconds)
    }
}
