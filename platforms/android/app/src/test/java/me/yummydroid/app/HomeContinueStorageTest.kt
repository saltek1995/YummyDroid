package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant

class HomeContinueStorageTest {
    private val progress = PlaybackProgress(42, 2, "Recent", "", "group", "2", 42_000, 120_000, 10)
    private val prefs = InMemorySharedPreferences()
    private val storage = HomeContinueStorage(prefs)

    @Test
    fun undoAndResetSurviveReopeningAndStayWithinTheViewer() {
        storage.hide(7, progress)
        storage.hide(7, progress.copy(animeId = 9))
        storage.hide(8, progress.copy(animeId = 14))
        storage.hide(null, progress.copy(animeId = 15))

        val reopened = HomeContinueStorage(prefs)
        assertEquals(listOf(42L, 9L), reopened.read(7).keys.toList())
        reopened.undo(7)
        assertEquals(setOf(42L), storage.read(7).keys)
        reopened.reset(7)
        assertTrue(storage.read(7).isEmpty())
        assertEquals(setOf(14L), storage.read(8).keys)
        assertEquals(setOf(15L), storage.read(null).keys)
    }

    @Test
    fun dismissingATitleHidesEarlierEpisodesUntilItIsWatchedAgain() {
        storage.hide(null, progress)
        val hidden = storage.read(null)
        assertTrue(progress.hiddenOnHome(hidden))
        assertTrue(progress.copy(videoId = 1, episode = "1", updatedAtMs = 9).hiddenOnHome(hidden))
        assertFalse(progress.copy(animeId = 11).hiddenOnHome(hidden))
        assertFalse(progress.copy(updatedAtMs = 11).hiddenOnHome(hidden))
        assertTrue(storage.read(7).isEmpty())
    }

    @Test
    fun continueNeverUsesAVideoIdReassignedToAnotherEpisodeOrTitle() {
        val video = VideoVariant(
            id = 2, animeId = 42, player = "Fixture", dubbing = "Voice", episode = "2",
            url = "", index = 2, durationSeconds = 120, views = 0,
        )
        assertTrue(video.matchesShelfProgress(progress))
        assertTrue(video.copy(id = 3, episode = "2.0").matchesShelfProgress(progress))
        assertFalse(video.copy(animeId = 44).matchesShelfProgress(progress))
        assertFalse(video.copy(episode = "3", index = 3).matchesShelfProgress(progress))
        assertTrue(video.matchesShelfProgress(progress.copy(episode = "")))
        assertFalse(video.copy(id = 3).matchesShelfProgress(progress.copy(episode = "")))
        assertNull(listOf(progress.copy(videoId = 0, episode = "")).latestUnfinishedAnime(emptyMap()))
    }
}
