package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class PendingPlaybackChangeTest {
    private val progress = PlaybackProgress(
        animeId = 8, videoId = 21, groupKey = "player|voice", episode = "3",
        positionMs = 12_000, durationMs = 80_000, updatedAtMs = 23_000,
    )

    @Test
    fun writesKeepTheObservedPositionAndAllPositiveMirrorsOnce() {
        val write = historyWrite(4, progress, listOf(22, 0, -1, 23, 22))
        assertEquals(PendingPlaybackChange(4, 8, progress, listOf(22, 23, 21), 23_000), write)
        assertEquals(emptyList(), historyWrite(4, progress.copy(videoId = 0), emptyList()).videoIds)
    }

    @Test
    fun resetAcknowledgementsSurviveRestartAndDoNotAuthorizeANewReset() {
        val first = historyReset(4, 8, listOf(21, 22), emptyList(), nowMs = 100)
        val partial = first.copy(acknowledgedVideoIds = listOf(21), supersededVideoIds = listOf(23))
        val restored = Json.decodeFromString<PendingPlaybackChange>(Json.encodeToString(partial))
        assertEquals(partial, restored)
        assertEquals(setOf(21L), restored.acknowledgedResetIds)
        val oldJson = Json.encodeToString(first.copy(sent = true))
        assertFalse("acknowledgedVideoIds" in oldJson)
        assertEquals(setOf(21L, 22L), Json.decodeFromString<PendingPlaybackChange>(oldJson).acknowledgedResetIds)
        val next = historyReset(4, 8, emptyList(), listOf(restored.markHistorySent()), nowMs = 200)
        assertEquals(listOf(21L, 22L, 23L), next.videoIds)
        assertTrue(next.supersededVideoIds.isEmpty())
        assertFalse(next.sent)
        assertTrue(next.acknowledgedResetIds.isEmpty())
    }

    @Test
    fun undoingAnotherEpisodeKeepsTheLatestQueuedPositionAcrossMirrorsInEitherOrder() {
        val earlier = historyWrite(4, progress, listOf(22))
        val resumed = progress.copy(videoId = 22, positionMs = 45_000, updatedAtMs = 30_000)
        val latest = historyWrite(4, resumed, listOf(21))
        val undo = progress.copy(episode = "4", videoId = 31)
        for (queue in listOf(listOf(earlier, latest), listOf(latest, earlier))) {
            val edit = assertNotNull(editEpisodeHistory(
                4, listOf(resumed, undo), queue, mapOf(undo to listOf(32)), watched = false, nowMs = 40_000,
            ))
            assertEquals(listOf(resumed), edit.history)
            assertEquals(latest, edit.pending.single { it.progress != null })
            assertEquals(setOf(31L, 32L), edit.pending.single { it.progress == null }.targetedVideoIds.toSet())
        }
    }

    @Test
    fun editingEpisodesKeepsTitleResetAndOnlyItsOwnAcknowledgements() {
        val title = historyReset(4, 8, listOf(20), emptyList(), nowMs = 100).markHistorySent()
        val pending = historyReset(4, 8, listOf(21, 22, 23), emptyList(), nowMs = 200).let {
            it.copy(targetedVideoIds = it.videoIds, acknowledgedVideoIds = listOf(21, 22))
        }
        val edit = assertNotNull(editEpisodeHistory(
            4, emptyList(), listOf(title, pending), mapOf(progress to listOf(21)), watched = true, nowMs = 300,
        ))
        assertEquals(title, edit.pending.single { it.slotKey == HISTORY_RESET_SLOT })
        val episodes = edit.pending.single { it.slotKey == HISTORY_EPISODES_SLOT }
        assertEquals(listOf(22L, 23L), episodes.targetedVideoIds)
        assertEquals(setOf(22L), episodes.acknowledgedResetIds)
        assertFalse(episodes.sent)
    }

    @Test
    fun replacementResetIncludesOnlyTheSameViewersTargetsForThatTitle() {
        val write = historyWrite(4, progress, listOf(22))
        val partial = write.copy(videoIds = listOf(22), targetedVideoIds = listOf(21, 22))
        val earlier = historyReset(4, 8, listOf(23, 0), emptyList(), nowMs = 100)
        val pending = listOf(
            partial, earlier.copy(sent = true), write.copy(profileId = 5, videoIds = listOf(90)),
            earlier.copy(animeId = 9, videoIds = listOf(91)),
        )
        val reset = historyReset(4, 8, listOf(24, 22, -1, 0, 24), pending, nowMs = 200)
        assertEquals(PendingPlaybackChange(4, 8, null, listOf(24, 22, 21, 23), 200), reset)
    }

    @Test
    fun resetFindsAReadOnlyPositionWithoutTakingOtherViewersOrTitles() {
        val local = SiteHistoryMode.Receive.position(4, progress, listOf(22))
        val pending = listOf(
            local, local.copy(profileId = 5, progress = progress.copy(videoId = 90)),
            local.copy(animeId = 9, progress = progress.copy(animeId = 9, videoId = 91)),
            local.copy(progress = progress.copy(animeId = 9, videoId = 92), videoIds = listOf(93)),
            local.copy(progress = progress.copy(videoId = -10)),
        )
        assertTrue(local.videoIds.isEmpty())
        assertEquals(listOf(21L), historyReset(4, 8, emptyList(), pending).videoIds)
    }

    @Test
    fun slotIdentityKeepsVoicesOwnersTitlesAndBothDeletionKindsSeparate() {
        val write = historyWrite(4, progress, emptyList())
        val reset = historyReset(4, 8, emptyList(), emptyList(), nowMs = 100)
        val episodes = reset.copy(targetedVideoIds = listOf(21))
        assertEquals(progress.progressSyncKey(), write.slotKey)
        assertEquals("reset", reset.slotKey)
        assertEquals("episodes", episodes.slotKey)
        assertTrue(write.sameSlot(historyWrite(4, progress.copy(videoId = 22, updatedAtMs = 30_000), emptyList())))
        assertTrue(episodes.sameSlot(episodes.copy(targetedVideoIds = listOf(22))))
        assertFalse(write.sameSlot(write.copy(progress = progress.copy(groupKey = "player|other"))))
        assertFalse(write.sameSlot(write.copy(progress = progress.copy(episode = "4"))))
        assertFalse(write.sameSlot(reset))
        assertFalse(reset.sameSlot(episodes))
        assertFalse(reset.sameSlot(reset.copy(profileId = 5)))
        assertFalse(reset.sameSlot(reset.copy(animeId = 9)))
    }
}
