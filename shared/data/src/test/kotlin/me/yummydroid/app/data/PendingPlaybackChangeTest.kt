package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
