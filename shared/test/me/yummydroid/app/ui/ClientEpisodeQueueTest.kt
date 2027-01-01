package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.PlaybackQualityPreferences
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.withOfflineFile
import me.yummydroid.app.player.playerSelection

class ClientEpisodeQueueTest {
    private fun episode(number: Int) = VideoVariant(
        id = number.toLong(), animeId = 12, player = "Alloha", playerId = 7, dubbing = "Studio",
        episode = number.toString(), index = number, url = "https://example.test/$number.mp4",
        durationSeconds = null, views = 0,
    )

    @Test
    fun firstEpisodeAndNumberedExtrasKeepSeparateChoicesAndProgress() {
        val first = episode(1)
        val saved = PlaybackProgress(first.animeId, first.id, groupKey = first.groupKey, episode = first.episode,
            positionMs = 41_000, durationMs = 90_000, updatedAtMs = 2)
        val extras = listOf("OVA #01", "OAD1", "ONA-1", "Special 1").mapIndexed { index, label ->
            episode(index + 3).copy(episode = label)
        }
        val pool = extras + first + episode(2)
        assertEquals(pool.size, EpisodeCatalog(pool).episodeCount)
        assertEquals(pool.toSet(), playerEpisodeQueue(first, pool).episodes.toSet())
        assertEquals(saved, EpisodeProgressIndex(listOf(saved)).progressFor(first))
        for (extra in extras) {
            assertNull(EpisodeProgressIndex(listOf(saved)).progressFor(extra))
            assertEquals(0L, first.playerSelection(extra, 41_000, PreferredQuality.Auto, true).positionMs)
        }
        assertEquals(extras.first().matchingEpisodeKey, first.copy(episode = "1 [ova]").matchingEpisodeKey)
        assertEquals(extras.last().matchingEpisodeKey, first.copy(episode = "Спецвыпуск 01").matchingEpisodeKey)
        for (label in listOf("Episode 01", "01 [Филлер]", "1 (recap)")) {
            assertEquals(first.matchingEpisodeKey, first.copy(episode = label).matchingEpisodeKey)
        }
    }

    @Test
    fun qualityReplayAndEpisodeChangesNeverOverwriteTheManualSource() {
        val preferences = PlaybackQualityPreferences()
        val first = episode(1)
        val second = episode(2)
        val alternative = first.copy(id = 3, player = "Kodik", playerId = 2)
        val voice = first.copy(id = 4, dubbing = "Other")
        val sources = mutableListOf<VideoVariant>()
        fun change(target: VideoVariant, replay: Boolean = false) =
            first.playerSelection(target, 15_000, PreferredQuality.P720, false, replay)
                .rememberPlaybackChange(preferences) { sources += it }
        assertFalse(change(first))
        assertEquals(PreferredQuality.P720, preferences.forAnime(first.animeId, PreferredQuality.Auto))
        assertFalse(change(first, replay = true))
        assertFalse(change(second))
        assertTrue(sources.isEmpty())
        assertTrue(change(alternative))
        assertTrue(change(voice))
        assertEquals(listOf(alternative, voice), sources)
        preferences.clear()
        assertEquals(PreferredQuality.Auto, preferences.forAnime(first.animeId, PreferredQuality.Auto))
    }

    @Test
    fun pendingChoicesAndStaleEpisodesDoNotTriggerAnotherHistoryLookup() {
        val first = episode(1)
        val next = episode(2)
        val request = first.playerSelection(next, 0, PreferredQuality.Auto, false)
        assertNull(first.planPlaybackChange(request, listOf(first, next), true) { error("pending choice") })
        assertNull(first.planPlaybackChange(request, listOf(first), false) { error("stale target") })
        val plan = checkNotNull(first.planPlaybackChange(request, listOf(first, next), false) { emptyList() })
        assertEquals(request, plan.change)
        assertNull(plan.offer)
    }

    @Test
    fun episodeChangesKeepOnline1080OverDownloaded720InBothCatalogLayouts() {
        val first = episode(1)
        val online = episode(2).copy(sourceQualities = listOf(SourceQuality(1080)))
        val saved = online.withOfflineFile(OfflineVideoFile("file:///2.mp4", qualityTitle = "720p"))
        val third = episode(3)
        for (videos in listOf(listOf(first, online, saved, third), listOf(first, saved, third))) {
            for (current in listOf(first, third)) {
                val item = PlayerItem("Title", current, videos, null, preferredQuality = PreferredQuality.P1080)
                val adjacent = findAdjacentPlayerVideo(current, videos, current.groupKey, forward = current == first)
                val listed = playerEpisodeQueue(current, videos).episodes[1]
                for (target in listOf(checkNotNull(adjacent), listed)) {
                    val change = item.selection(target, 15_000, playing = true)
                        .withRecordingQuality(videos)
                    assertEquals(online, change.video)
                    assertEquals(PreferredQuality.P1080, change.quality)
                    assertEquals(0L, change.positionMs)
                }
            }
        }
    }

    @Test
    fun equalQualityAndAutoNeverSwitchBetweenDownloadedAndOnlineEpisodes() {
        val first = episode(1)
        val online = episode(2)
        fun saved(video: VideoVariant) = video.withOfflineFile(
            OfflineVideoFile("file:///${video.id}.mp4", qualityTitle = "720p"),
        )
        val local = saved(first)
        val second = saved(online)
        for (pool in listOf(listOf(first, online, local, second), listOf(local, second))) {
            for ((current, expected) in listOf(first to online, local to second)) {
                val next = checkNotNull(findAdjacentPlayerVideo(current, pool, current.groupKey, true))
                assertEquals(expected, next)
                assertEquals(listOf(current, expected), playerEpisodeQueue(current, pool).episodes)
                for (quality in listOf(PreferredQuality.P720, PreferredQuality.Auto, PreferredQuality.P1080)) {
                    val request = current.playerSelection(next, 0, quality, true)
                    assertEquals(expected, request.withRecordingQuality(pool).video)
                }
                assertEquals(current, findAdjacentPlayerVideo(expected, pool, expected.groupKey, false))
            }
        }
        val explicit = online.playerSelection(second, 12_000, PreferredQuality.P1080, false)
        assertSame(explicit, explicit.withRecordingQuality(listOf(online, second)))
    }

    @Test
    fun localAutoAndExplicitQualityUseTheSameFilesInMergedAndSeparateRows() {
        fun VideoVariant.file(height: Int) = withOfflineFile(
            OfflineVideoFile("file:///$id-$height.mp4", qualityTitle = "${height}p"),
        )
        val first = episode(1).file(720)
        val second = episode(2)
        val high = second.file(1080)
        val low = second.file(720)
        for (pool in listOf(
            listOf(first, high, low), listOf(low, first, high), listOf(first, low.file(1080)),
        )) {
            val next = checkNotNull(findAdjacentPlayerVideo(first, pool, first.groupKey, true))
            val request = first.playerSelection(next, 12_000L, PreferredQuality.Auto, false)
            val change = checkNotNull(first.planPlaybackChange(request, pool, false, 720) { emptyList() }).change
            assertEquals(low.localPlaybackUrl, change.video.localPlaybackUrl)
            assertEquals(PreferredQuality.Auto, change.quality)
            assertEquals(0L, change.positionMs)
            assertEquals(first, findAdjacentPlayerVideo(change.video, pool, change.video.groupKey, false))
            val explicit = change.video.playerSelection(high, 32_000L, PreferredQuality.P1080, false)
            assertEquals(explicit, explicit.withRecordingQuality(pool, 720))
            val auto = high.playerSelection(high, 32_000L, PreferredQuality.Auto, false)
                .withRecordingQuality(pool, 720)
            assertEquals(low.localPlaybackUrl, auto.video.localPlaybackUrl)
            assertFalse(auto.playWhenReady)
            assertEquals(32_000L, auto.positionMs)
        }
    }

    @Test
    fun automaticLocalStepsStopAtMissingEpisodesProvidersAndVoicesWhileThePickerRetainsLaterDownloads() {
        fun local(number: Int) = episode(number).copy(localPlaybackUrl = "file:///$number.mp4")
        val first = local(1)
        val second = local(2)
        val third = local(3)
        for (middle in listOf(
            second.copy(player = "Other"), second.copy(playerId = 99L), second.copy(dubbing = "Other"), episode(2),
        )) {
            val pool = listOf(third, first, middle)
            assertEquals(listOf(first, third), playerEpisodeQueue(first, pool).episodes)
            assertNull(findAdjacentPlayerVideo(first, pool, first.groupKey, true))
            assertNull(findAdjacentPlayerVideo(third, pool, third.groupKey, false))
        }
        val available = listOf(first, second, third)
        val unavailable = listOf(episode(15).copy(episode = "1.5"))
        assertNull(findAdjacentPlayerVideos(first, available, first.groupKey, unavailable).second)
        assertEquals(null to third, findAdjacentPlayerVideos(second, available, second.groupKey, unavailable))
    }

    @Test
    fun unavailableEpisodeNeverChangesSourceOrSkipsToLaterEpisode() {
        val first = episode(1)
        val third = episode(3)
        val downloaded = episode(2).copy(url = "", localPlaybackUrl = "file:///2.mp4")
        val alternate = episode(2).copy(player = "Kodik", dubbing = "STUDIO")
        for (missing in listOf(
            downloaded, alternate, episode(2).copy(dubbing = "Other"), episode(2).copy(playerId = 8),
            episode(2).copy(playerId = 0, url = "https://mirror.test/2.mp4"),
        )) {
            val pool = listOf(first, missing, third)
            assertNull(findAdjacentPlayerVideo(first, pool, first.groupKey, true))
            assertNull(findAdjacentPlayerVideo(third, pool, third.groupKey, false))
            assertEquals(listOf(first, third), playerEpisodeQueue(first, pool).episodes)
            assertEquals(null to null, findAdjacentPlayerVideos(missing, pool, missing.groupKey))
            if (missing != downloaded) {
                val request = first.playerSelection(missing, 0, PreferredQuality.Auto, true)
                assertNull(first.planPlaybackChange(request, pool, false) { error("wrong source") })
            }
        }
    }

    @Test
    fun selectedProviderIsIndependentOfTheOrderOfOtherSources() {
        val current = episode(1)
        val preferred = episode(2)
        val download = preferred.copy(player = "Kodik", localPlaybackUrl = "content://offline/2")
        val mirror = preferred.copy(id = 22, player = "CVH")
        for (pool in listOf(listOf(download, mirror, preferred), listOf(preferred, download, mirror))) {
            assertSame(preferred, findAdjacentPlayerVideo(current, pool + current, current.groupKey, true))
        }
        val other = preferred.copy(dubbing = "Second voice")
        val alternatives = listOf(current, preferred, current.copy(dubbing = other.dubbing), other)
        assertSame(preferred, findAdjacentPlayerVideo(current, alternatives, other.groupKey, true))
    }

    @Test
    fun missingTitleSourceRequiresAChoiceInsteadOfPlayingTheDisplayedRow() {
        val pinned = episode(1)
        val available = episode(2).copy(player = "Other")
        val third = available.copy(id = 9, player = "Third")
        val differentVoice = available.copy(id = 10, dubbing = "Another")
        val catalog = EpisodeCatalog(listOf(pinned, available, third, differentVoice))
        assertEquals(emptyList(), catalog.sourceChoicesFor(pinned, pinned.groupKey, offline = false))
        assertEquals(listOf(available, third), catalog.sourceChoicesFor(available, pinned.groupKey, offline = false))
        assertEquals(emptyList(), catalog.sourceChoicesFor(available, available.groupKey, offline = false))
        assertEquals(pinned, catalog.videos.heroStartVideo(pinned.groupKey))
        val absent = listOf(available, third, differentVoice)
        assertNull(absent.heroStartVideo(pinned.groupKey))
        assertEquals(listOf(available, third), EpisodeCatalog(absent).sourceChoicesFor(available, pinned.groupKey, false))
    }

    @Test
    fun fixedSourceKeepsTheOriginalSelectionAndStopsAtUnavailablePositions() {
        val first = episode(1)
        val extra = episode(15).copy(episode = "1,5")
        val current = episode(2)
        val third = episode(3)
        val available = listOf(episode(5), third, current.copy(), first, extra)
        fun queue(videos: List<VideoVariant>, blocked: VideoVariant? = null) =
            clientEpisodeQueue(current, videos, EpisodeQueuePolicy.FixedSource, video = { it }) { it != blocked }

        val complete = queue(available)
        assertEquals(ClientEpisodeQueue(listOf(first, extra, current, third), 2), complete)
        assertSame(current, complete.episodes[complete.startIndex])
        assertEquals(ClientEpisodeQueue(listOf(current, third), 0), queue(available, extra))
        for (incompatible in listOf(
            extra.copy(dubbing = "STUDIO"), extra.copy(player = "Kodik"), extra.copy(playerId = 8),
        )) {
            assertEquals(ClientEpisodeQueue(listOf(current, third), 0), queue(available - extra + incompatible))
        }
        assertEquals(ClientEpisodeQueue(listOf(current), 0), queue(available - current + current.copy(id = 99)))
    }

    @Test
    fun fixedQueueValidationRejectsGapsTiesAndSourceChanges() {
        val first = episode(1)
        val second = episode(2)
        assertTrue(listOf(first, second).isConsistentFixedQueue { it })
        for (invalid in listOf(
            episode(3), first.copy(episode = "01.0"), second.copy(playerId = 8),
            second.copy(animeId = 20), second.copy(dubbing = "Other"),
        )) {
            assertFalse(listOf(first, invalid).isConsistentFixedQueue { it })
        }
        assertFalse(listOf(first, second).isConsistentFixedQueue { it.takeUnless { it == second } })
    }

    @Test
    fun recordingsRequireUniqueKeysAndOrderPositionsEvenWhenOnlyOneCopyIsReadable() {
        data class Saved(val video: VideoVariant, val readable: Boolean = true)
        val first = Saved(episode(1))
        val second = Saved(episode(2))
        val third = Saved(episode(3))
        fun queue(selected: Saved, files: List<Saved>) = clientEpisodeQueue(
            selected, files, EpisodeQueuePolicy.UniqueRecording, video = Saved::video, playable = Saved::readable,
        )
        val files = listOf(third, first, second)
        assertEquals(ClientEpisodeQueue(listOf(first, second, third), 1), queue(second, files))
        for (duplicate in listOf(
            Saved(episode(2).copy(id = 20, episode = "02.0"), readable = false),
            Saved(episode(2).copy(id = 21, episode = "Special")),
        )) {
            for (selected in files) {
                assertEquals(ClientEpisodeQueue(listOf(selected), 0), queue(selected, files + duplicate))
            }
        }
    }
}
