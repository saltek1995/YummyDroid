package me.yummydroid.app.ui

import androidx.compose.ui.unit.dp
import me.yummydroid.app.toPlaybackSelection
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingEpisodeKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopDetailsTest {
    private fun video(id: Long, episode: String, player: String, voice: String) = VideoVariant(
        id = id, animeId = 7L, player = player, dubbing = voice, episode = episode,
        url = "https://example.test/$id.mp4", index = id.toInt(), durationSeconds = 120, views = id,
    )

    private val saved = video(1L, "2", "Источник 1", "Перевод А")
    private val alternative = video(2L, "2", "Источник 2", "Перевод А")
    private val redubbed = video(3L, "2", "Источник 2", "Перевод Б")
    private val first = video(4L, "1", "Источник 2", "Перевод Б")
    private val history = PlaybackProgress(
        animeId = 7L, videoId = saved.id, episode = "2", groupKey = saved.groupKey,
        positionMs = 48_000L, durationMs = 120_000L, updatedAtMs = 1L,
    )

    @Test
    fun missingManualSourceCannotBeReplacedByHistoryOrAnotherProvider() {
        val chosen = redubbed.toPlaybackSelection(20L)
        val backup = redubbed.copy(id = 9L, player = "Другой источник")
        assertEquals(redubbed.groupKey, EpisodeCatalog(listOf(saved, redubbed)).initialGroup(history, chosen))
        assertEquals(chosen.groupKey, EpisodeCatalog(listOf(saved, backup)).initialGroup(history, chosen))
        assertEquals(chosen.groupKey, EpisodeCatalog(listOf(saved)).initialGroup(history, chosen))
    }

    @Test
    fun siteHistoryWithoutVideoIdResumesOnlyTheMatchingEpisodeOfThisTitle() {
        val site = history.copy(videoId = 0, groupKey = "", episode = "2.0")
        val sources = DesktopEpisodeSources(7L, listOf(first, saved.copy(animeId = 8L), alternative))
        assertEquals(alternative.groupKey, sources.initialGroup(site))
        assertEquals(HeroResumeTarget(alternative, 48_000L), sources.resume(site, sources.initialGroup(site)))
        assertNull(sources.resume(site.copy(episode = ""), null))
        assertNull(sources.resume(site.copy(episode = "3"), null))
    }

    @Test
    fun resumeUsesTheSavedSourceAndFollowsExplicitChangesOnTheSameEpisode() {
        val sources = DesktopEpisodeSources(7L, listOf(first, alternative, redubbed, saved))
        assertEquals(saved.groupKey, sources.initialGroup(history))
        assertEquals(saved.groupKey, sources.initialGroup(history.copy(groupKey = "")))
        for (target in listOf(saved, alternative, redubbed)) {
            assertEquals(HeroResumeTarget(target, 48_000L), sources.resume(history, target.groupKey))
            val presentation = sources.catalog.presentation(target.groupKey)
            assertEquals(listOf("1", "2"), presentation.displayVideos.map(VideoVariant::episode))
            assertEquals(target, presentation.displayVideos.last())
        }
        assertEquals(first, sources.catalog.videos.heroStartVideo(redubbed.groupKey))
    }

    @Test
    fun missingSourceRequiresAnExplicitChoiceEvenForTheSameVoice() {
        val foreign = saved.copy(animeId = 8L)
        val sources = DesktopEpisodeSources(7L, listOf(foreign, redubbed, alternative))
        val old = history.copy(episode = "2,0", positionMs = 122_000L)
        assertEquals(saved.groupKey, sources.initialGroup(old))
        assertNull(sources.resume(old, sources.initialGroup(old)))
        assertEquals(listOf(alternative), sources.catalog.sourceChoicesFor(alternative, saved.groupKey, false))
        assertEquals(HeroResumeTarget(alternative, 115_000L), sources.resume(old, alternative.groupKey))
        assertNull(sources.resume(history.copy(animeId = 8L), saved.groupKey))
        assertNull(sources.resume(history.copy(positionMs = 0L), saved.groupKey))
        assertEquals(listOf(redubbed, alternative), sources.downloads)
        assertNull(DesktopEpisodeSources(7L, listOf(redubbed)).resume(old, null))
    }

    @Test
    fun theGridKeepsTheSavedEpisodeOnScreenAfterResizing() {
        val videos = (1..88).map { video(it.toLong(), it.toString(), "Источник", "Озвучка") }
        val catalog = DesktopEpisodeSources(7L, videos.reversed()).catalog
        val episodes = catalog.presentation(null).displayVideos
        val anchor = checkNotNull(episodes.episodeIndexForKey(videos[67].matchingEpisodeKey))
        assertEquals(67, anchor)
        for (width in listOf(368.dp, 900.dp, 1260.dp)) {
            val layout = episodeLayoutAtAnchor(width, episodes.size, anchor, fontScale = 1f)
            assertTrue(anchor in layout.pageStart until layout.pageEnd)
        }
    }

    @Test
    fun resolvableEpisodePagesRequireDiscoveryBeforeDownload() {
        val empty = DesktopEpisodeSources(7L, emptyList())
        assertNull(empty.initialGroup(history))
        assertNull(empty.resume(history, null))
        assertNull(empty.catalog.videos.heroStartVideo(null))
        val embed = saved.copy(url = "https://example.test/player?file=video.mp4")
        val sources = DesktopEpisodeSources(7L, listOf(embed))
        assertEquals(embed, sources.catalog.videos.heroStartVideo(null))
        assertEquals(listOf(embed), sources.downloads)
        assertNull(desktopDownloadSource(embed))
        val frame = saved.copy(player = "Yummy", url = "https://yummyplayer.me/player/7/2")
        val interactive = DesktopEpisodeSources(7L, listOf(frame))
        assertEquals(frame, interactive.catalog.videos.heroStartVideo(null))
        assertTrue(interactive.downloads.isEmpty())
        assertNull(desktopDownloadSource(frame))
    }
}
