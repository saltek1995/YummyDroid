package me.yummydroid.app

import kotlin.test.*
import me.yummydroid.app.data.*
import me.yummydroid.app.player.playerSelection

class OfflinePlaybackSelectionTest {
    private val video = VideoVariant(
        15, 42, "First", dubbing = "Voice", episode = "2", index = 2,
        url = "https://first.invalid/episode/2", durationSeconds = null, views = 0,
    )

    private fun VideoVariant.download(height: Int) = withOfflineFile(
        OfflineVideoFile("file:///$id-$height.mp4", qualityTitle = "${height}p"),
    )

    @Test fun automaticOfflinePlaybackSelectsTheFileForThisScreenWithoutChangingTheInventory() {
        val files = video.download(2160).download(720).download(1080)
        val selected = video.offlinePlaybackCandidates(listOf(files), PreferredQuality.Auto, screenHeightPx = 1080).single()
        assertEquals("file:///15-1080.mp4", selected.localPlaybackUrl)
        assertEquals("file:///15-2160.mp4", selected.forOfflineQuality(PreferredQuality.P2160, 720).localPlaybackUrl)
        assertEquals("file:///15-720.mp4", selected.forOfflineQuality(PreferredQuality.Auto, 480).localPlaybackUrl)
        assertEquals(3, selected.offlineFiles.size)
    }

    @Test fun offlinePlaybackUsesOnlyTheSelectedVideoAndSupportsLegacyTickets() {
        val exact = video.download(480).download(720)
        val same = video.copy(id = 16, url = "").download(1080)
        val lower = same.copy(id = 17).withoutLocalPlayback().download(360)
        val mirror = video.copy(id = 18, player = "Second").download(1080)
        val voice = video.copy(id = 19, dubbing = "Another").download(1080)
        val pool = listOf(voice, mirror, lower, same, exact, exact.copy(animeId = 99), exact.copy(episode = "3"), video)
        val ranked = video.offlinePlaybackCandidates(pool, PreferredQuality.P480)
        assertEquals(listOf(15L), ranked.map { it.id })
        assertEquals("file:///15-480.mp4", ranked.first().localPlaybackUrl)
        assertTrue(video.offlinePlaybackCandidates(pool - exact, PreferredQuality.Auto).isEmpty())
        val legacy = same.copy(id = 0)
        assertEquals(listOf(legacy), video.offlinePlaybackCandidates(listOf(legacy), PreferredQuality.Auto))
        val unnamed = exact.copy(url = "", player = "")
        assertEquals(video.id, video.offlinePlaybackCandidates(listOf(unnamed), PreferredQuality.Auto).single().id)
    }

    @Test fun localSourceUsesTheDisplayForAutoAndKeepsBothQualitiesInTheMenu() {
        val low = video.download(720)
        val high = video.download(1080)
        val mirror = video.copy(id = 16, player = "Second").download(2160)
        for (files in listOf(listOf(high, low, mirror), listOf(mirror, low.download(1080)))) {
            val selected = video.episodePlaybackSource(files, PreferredQuality.Auto, "local", false, 720)
            assertEquals(low.localPlaybackUrl, selected.localPlaybackUrl)
            val menu = selected.playbackQualityChoices(files, emptyList(), offlineOnly = true)
            assertEquals(listOf(1080, 720), menu.map { it.quality.height })
            assertEquals(listOf(high.localPlaybackUrl, low.localPlaybackUrl), menu.map { it.video.localPlaybackUrl })
            assertEquals(high.localPlaybackUrl,
                video.episodePlaybackSource(files, PreferredQuality.P1080, null, true, 720).localPlaybackUrl)
        }
    }

    @Test fun episodeSourceSelectsTheMatchingFileWithoutInventingAnOnlineStream() {
        val low = video.download(480)
        val high = video.download(1080)
        val merged = high.download(480)
        for (pool in listOf(listOf(low, high, video), listOf(merged))) {
            val selected = pool.first().episodePlaybackSource(pool, PreferredQuality.P1080, null, false)
            assertEquals(high.localPlaybackUrl, selected.localPlaybackUrl)
        }
        val savedOnly = low.copy(url = "")
        val unrelated = video.copy(dubbing = "Other")
        val external = video.copy(player = "YouTube").download(480)
        for (saved in listOf(savedOnly, external)) {
            assertEquals(saved, saved.episodePlaybackSource(listOf(saved, unrelated), PreferredQuality.P1080, null, false))
        }
    }

    @Test fun oneRowPerHeightSelectsTheDownloadAndCanReturnToNetworkWithoutResuming() {
        val network = video.copy(sourceQualities = listOf(SourceQuality(1080), SourceQuality(720), SourceQuality(720)))
        val local = video.copy(url = "").download(720).download(360)
        val variants = listOf(network, local, video.copy(id = 4, dubbing = "Other").download(480))
        val menu = network.playbackQualityChoices(variants, emptyList(), offlineOnly = false)
        assertEquals(listOf(1080, 720, 360), menu.map { it.quality.height })
        assertEquals("file:///15-720.mp4", menu[1].video.localPlaybackUrl)
        val back = menu[1].video.playbackQualityChoices(variants, emptyList(), offlineOnly = false).first()
        assertEquals(network, back.video)
        val switch = menu[1].video.playerSelection(back.video, 34_000L, back.quality, false)
        assertEquals(34_000L, switch.positionMs)
        assertFalse(switch.playWhenReady)
        val offline = local.playbackQualityChoices(variants, network.sourceQualities, offlineOnly = true)
        assertEquals(listOf(720, 360), offline.map { it.quality.height })
        assertTrue(offline.all { it.video.isOfflineAvailable })
    }
}
