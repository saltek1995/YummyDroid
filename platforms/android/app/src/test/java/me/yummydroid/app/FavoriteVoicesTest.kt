package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.yummydroid.app.data.VideoVariant

class PlaybackVoicePreferenceTest {
    @Test
    fun savedVoiceSurvivesSourceChangesAndKeepsProviderPriority() {
        val site = video(1, "CVH", "North")
        val otherSource = video(2, "Alloha", "South")
        val preferred = video(3, "Kodik", "SOUTH")
        val videos = listOf(site, otherSource, preferred)
        val selection = otherSource.toPlaybackSelection(10L)
        assertEquals(site.groupKey, selectInitialVideoGroup(videos, false))
        assertEquals(otherSource.groupKey, selectInitialVideoGroup(videos, false, selection))
        assertEquals(preferred.groupKey, selectInitialVideoGroup(listOf(site, preferred), false, selection))
        assertEquals(
            preferred.groupKey,
            resolveSelectedPlaybackGroup(videos, null, otherSource.groupKey, site.groupKey),
        )
    }

    @Test
    fun preferenceNeverSelectsAnUnavailableVoiceOffline() {
        val offline = video(1, "Kodik", "North").copy(localPlaybackUrl = "file:///local.mp4")
        val online = video(2, "CVH", "South")
        val selection = online.toPlaybackSelection(10L)
        assertEquals(offline.groupKey, selectInitialVideoGroup(listOf(online, offline), true, selection))
        assertNull(selectInitialVideoGroup(listOf(online), true, selection))
    }

    private fun video(id: Long, player: String, dubbing: String) = VideoVariant(
        id = id,
        animeId = 12L,
        player = player,
        dubbing = dubbing,
        episode = "1",
        url = "https://example.test/$id",
        index = 1,
        durationSeconds = null,
        views = 0L,
    )
}
