package me.yummydroid.app

import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.historyWrite

class ClientPlaybackProgressTest {
    private val video = VideoVariant(
        id = 21, animeId = 8, player = "source", dubbing = "voice", episode = "3",
        url = "", index = 3, durationSeconds = null, views = 0,
    )

    @Test
    fun endNotificationObservesTheCommittedDurationEvenWhenTheLastTimestampIsShort() {
        val events = mutableListOf<String>()
        finishPlayback(39_988, 40_000, { position, duration -> events += "$position/$duration" }, { events += "end" })
        assertEquals(listOf("40000/40000", "end"), events)
        events.clear()
        finishPlayback(0, 0, { _, _ -> error("no progress") }, { events += "end" })
        assertEquals(listOf("end"), events)
    }

    @Test
    fun onlyMirrorsOfThePlayedEpisodeAndVoiceAreSyncedAndPermissionMayChangeBetweenCalls() = runBlocking {
        val progress = assertNotNull(PlaybackPosition(20_000, 40_000).toProgress(video, "", "", 17))
        val mirror = video.copy(id = 22, player = "mirror")
        val positions = progress.sitePositions(video, listOf(
            video, mirror, mirror, video.copy(id = 0), video.copy(id = 23, dubbing = "other"),
            video.copy(id = 24, episode = "4", index = 4), video.copy(id = 25, animeId = 9),
        ))
        assertEquals(listOf(21L, 22L), positions.map { it.videoId })
        assertEquals(progress.copy(videoId = 22, groupKey = mirror.groupKey), positions.last())
        assertTrue(progress.sitePositions(video.copy(id = 9), listOf(video)).isEmpty())
        assertEquals(listOf(progress), progress.sitePositions(video, emptyList()))
        val change = historyWrite(7, progress, (positions + positions).map { it.videoId })
        val sent = mutableListOf<Long>()
        var allowed = true
        assertEquals(PositionDelivery.Skipped, sendPendingPosition(
            change, { allowed }, { listOf(change) },
            send = {
                sent += it.videoId
                allowed = false
                true
            },
            markSent = { error("Permission was revoked") },
        ))
        assertEquals(listOf(21L), sent)
        sent.clear()
        assertEquals(PositionDelivery.Sent, sendPendingPosition(
            change, { true }, { listOf(change) }, { sent += it.videoId; true }, { it == change },
        ))
        assertEquals(listOf(21L, 22L), sent)
    }

    @Test
    fun unopenedEpisodeCannotClearHistoryButASeekCan() {
        assertNull(PlaybackPosition.observed(0, 40_000))
        assertEquals(PlaybackPosition(0, 40_000), PlaybackPosition.observed(0, 40_000, allowReset = true))
        assertNull(PlaybackPosition.observed(-1, 40_000, allowReset = true))
        assertEquals(PlaybackPosition(14, 0), PlaybackPosition.observed(14, Long.MIN_VALUE))

        val session = PlaybackProgressSession(1, fromMs = 0)
        assertNull(session.record(1, 0, 40_000))
        assertNull(session.record(1, 10, -1))
        assertNull(session.record(1, 0, 40_000))
        assertEquals(PlaybackPosition(20, 0), session.record(1, 20, 0))
        assertNull(session.record(2, 0, 40_000))
        assertEquals(PlaybackPosition(0, 40_000), session.record(1, 0, 40_000))
    }

    @Test
    fun resumingOrStartingOverOnlySeedsTheSelectedEpisode() {
        for (session in listOf(
            PlaybackProgressSession("selected", fromMs = 10),
            PlaybackProgressSession("selected", fromMs = 0, hasSavedPosition = true),
        )) {
            assertNull(session.record("other", 0, 40_000))
            assertEquals(PlaybackPosition(0, 40_000), session.record("selected", 0, 40_000))
        }
    }

    @Test
    fun completionUsesKnownDurationOrTheLastPositiveTimestamp() {
        val end = assertNotNull(PlaybackPosition.completed(39_988, 40_000))
        assertEquals(PlaybackPosition(40_000, 40_000), end)
        assertFalse(end.unfinished)
        assertFalse(assertNotNull(end.toProgress(video, "", "")).hasResumePosition())
        assertEquals(35_000L, end.safeResumePositionMs)
        assertEquals(PlaybackPosition(31, 31), PlaybackPosition.completed(31, 0))
        assertNull(PlaybackPosition.completed(0, 0))
    }

    @Test
    fun rawResumeAndExplicitEpisodeSeekHaveDifferentEndBoundaries() {
        val unknown = PlaybackPosition(42, 0)
        assertTrue(unknown.unfinished)
        assertEquals(42L, unknown.safeResumePositionMs)
        assertTrue(PlaybackPosition(39_999, 40_000).unfinished)
        assertEquals(35_000L, PlaybackPosition(39_999, 40_000).safeResumePositionMs)
        assertFalse(PlaybackPosition(40_001, 40_000).unfinished)
        assertNull(PlaybackPosition(1, 5_000).safeResumePositionMs)
        assertNull(PlaybackPosition(-1, 0).safeResumePositionMs)
    }

    @Test
    fun persistenceRetainsEpisodeIdentityAndAllowsOfflineProgressWithoutAVideoId() {
        val position = PlaybackPosition(42, 0)
        val row = assertNotNull(position.toProgress(video.copy(id = 0, episode = ""), "Title", "Poster", 17))
        assertEquals("index:3", row.episode)
        assertEquals(video.groupKey, row.groupKey)
        assertEquals(17L, row.updatedAtMs)
        assertTrue(row.hasResumePosition())
        assertFalse(row.copy(episode = "").hasResumePosition())
        assertNull(position.toProgress(video.copy(animeId = 0), "", ""))
        assertNull(PlaybackPosition(-1, 10).toProgress(video, "", ""))
    }
}
