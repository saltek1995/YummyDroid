package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.withOfflineFile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.availableVoiceEpisodeCount
import me.yummydroid.app.data.matchingSourceKey
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.sourceSelectionKey

class PlayerViewControlsTest {
    @Test
    fun castExcludesYummyFramesAndFilesButKeepsOtherSourcesOfTheSameDub() {
        val frame = sourceVideo(1, "Yummy", "Studio", "1", "https://yummyplayer.me/player/12/1")
        val sameVoice = sourceVideo(2, "Alloha", "Studio", "1", "https://example.test/1")
        val direct = frame.copy(id = 3, url = "https://cdn.test/video.mpd")
        val unlabelled = frame.copy(id = 4, player = "Player")
        val all = listOf(frame, sameVoice, direct, unlabelled)
        assertEquals(listOf(sameVoice), all.castVariants())
        assertEquals(4, all.size)
    }

    @Test
    fun availabilityKeepsGapsOffsetsAndSpecialsEvenWhenEverySourceHasTheSameEpisodes() {
        fun episode(number: String, id: Long) = sourceVideo(id, "Alloha", "Voice", number, "https://example.test/$id")
        val subset = listOf("10", "1", "3", "2", "5", "5.5", "Special").mapIndexed { index, number -> episode(number, index + 1L) }
        assertEquals("1-3, 5, 5.5, 10, Special", subset.availableEpisodeLabel(20))
        assertEquals("1-3, 5, 5.5, 10, Special", (subset + subset.first()).availableEpisodeLabel(7))
        assertEquals("1, 10", listOf(episode("1", 1), episode("10", 2)).availableEpisodeLabel(2))
        val late = (1107..1160).map { episode(it.toString(), it.toLong()) }
        assertEquals("1107-1160", late.availableEpisodeLabel(54))
        val sixth = episode("6", 6).copy(dubbing = "AniLibria")
        assertEquals("AniLibria • CVH • Episode 6", sixth.playerMetadata(listOf(sixth), "CVH", "Episode", "", "of"))
        assertEquals("AniLibria • CVH • Episode 6 (3, 6)", sixth.playerMetadata(listOf(sixth, sixth.copy(id = 3, episode = "3")), "CVH", "Episode", "", "of"))
    }

    @Test
    fun incompleteVoiceShowsRangesAgainstUnionOfEntireTitle() {
        fun episode(number: Int, voice: String) = sourceVideo(number.toLong() + if (voice == "Partial") 20 else 0, "Alloha", voice, number.toString(), "https://example.test/$voice/$number")
        val complete = (1..10).map { episode(it, "Complete") }
        val partial = listOf(2, 3, 4, 8, 10).map { episode(it, "Partial") }
        val options = playerVoiceSelectionOptions(
            (complete + partial).groupBy { it.matchingVoiceKey }, complete[1], defaultPlayerControlTexts,
        )
        assertTrue(options.first { it.key == complete.first().matchingVoiceKey }.label.endsWith("(10)"))
        assertTrue(options.first { it.key == partial.first().matchingVoiceKey }.label.endsWith("(2-4, 8, 10)"))
    }

    @Test
    fun localSourceCountsDistinctDownloadedEpisodesForSelectedVoice() {
        val local = (1..3).map { episode ->
            sourceVideo(episode.toLong(), "Alloha", "MiraiDUB", episode.toString(), "https://example.test/$episode",
                localPlaybackUrl = "file:///episode-$episode.mp4")
        }
        val sameEpisodeOtherSource = sourceVideo(4, "Kodik", "MiraiDUB", "1.0", "https://example.test/duplicate",
            localPlaybackUrl = "file:///duplicate.mp4")
        val otherVoice = sourceVideo(5, "Alloha", "Other", "4", "https://example.test/other",
            localPlaybackUrl = "file:///other.mp4")
        val online = sourceVideo(6, "Alloha", "MiraiDUB", "4", "https://example.test/online")
        val current = local.first()
        val options = (local + sameEpisodeOtherSource + otherVoice + online)
            .sourceOptionsFor(current, current.matchingVoiceKey)
        assertEquals("Local (1-3)", options.first { it.key == "local" }.label)
        assertEquals("Alloha (4)", options.first { it.key != "local" && it.video.player == "Alloha" }.label)
    }

    @Test
    fun sourceOptionsUseOnlySelectedVoiceAndCurrentEpisode() {
        val current = sourceVideo(
            id = 1,
            player = "Alloha",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://alloha.example/player?episode=2",
        )
        val duplicateAlloha = sourceVideo(
            id = 2,
            player = "Alloha",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://alloha.example/player?episode=2&mirror=1",
        )
        val cvh = sourceVideo(
            id = 3,
            player = "CVH",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://cvh.example/hls/episode-2.m3u8",
        )
        val otherVoice = sourceVideo(
            id = 4,
            player = "Kodik",
            dubbing = "DreamCast",
            episode = "2",
            url = "https://kodik.example/episode-2",
        )
        val otherEpisode = sourceVideo(
            id = 5,
            player = "Aksor",
            dubbing = "AniLibria",
            episode = "3",
            url = "https://aksor.example/episode-3",
        )

        val options = listOf(current, duplicateAlloha, cvh, otherVoice, otherEpisode)
            .sourceOptionsFor(current, current.matchingVoiceKey)

        assertEquals(listOf("CVH (№ 2)", "Alloha (№ 2)"), options.map { it.label })
        assertEquals(2, options.size)
        assertTrue(options.all { it.video.dubbing == "AniLibria" && it.video.episode == "2" })
    }

    @Test
    fun sourceOptionsFallBackToCurrentVideoWhenSelectedVoiceIsMissing() {
        val current = sourceVideo(
            id = 1,
            player = "Alloha",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://alloha.example/player?episode=2",
        )

        val options = listOf(current).sourceOptionsFor(current, selectedVoiceKey = "missing")

        assertEquals(listOf("Alloha (№ 2)"), options.map { it.label })
    }

    @Test
    fun sourceOptionsMarkSourcesWithResolvedSubtitles() {
        val alloha = sourceVideo(
            id = 1,
            player = "Alloha",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://alloha.example/player?episode=2",
        )
        val cvh = sourceVideo(
            id = 2,
            player = "CVH",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://cvh.example/hls/episode-2.m3u8",
        )

        val options = listOf(alloha, cvh)
            .sourceOptionsFor(
                alloha,
                alloha.matchingVoiceKey,
                sourceSubtitleSourceKeys = setOf(alloha.matchingSourceKey),
            )

        assertEquals(listOf("CVH (№ 2)", "Alloha (№ 2, Has subtitles)"), options.map { it.label })
    }

    @Test
    fun sourceOptionsMarkCurrentSourceWithResolvedSubtitleSelectionKey() {
        val current = sourceVideo(
            id = 1,
            player = "CVH",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://cvh.example/hls/episode-2.m3u8",
        )
        val alloha = sourceVideo(
            id = 2,
            player = "Alloha",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://alloha.example/player?episode=2",
        )

        val options = listOf(current, alloha)
            .sourceOptionsFor(
                currentVideo = current,
                selectedVoiceKey = current.matchingVoiceKey,
                sourceSubtitleSelectionKeys = setOf(current.sourceSelectionKey),
            )

        assertEquals(listOf("CVH (№ 2, Has subtitles)", "Alloha (№ 2)"), options.map { it.label })
    }

    @Test
    fun sourceOptionsMarkCurrentSourceWhenMedia3ReportsSubtitles() {
        val current = sourceVideo(
            id = 1,
            player = "CVH",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://cvh.example/hls/episode-2.m3u8",
        )
        val alloha = sourceVideo(
            id = 2,
            player = "Alloha",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://alloha.example/player?episode=2",
        )

        val options = listOf(current, alloha)
            .sourceOptionsFor(
                currentVideo = current,
                selectedVoiceKey = current.matchingVoiceKey,
            )
            .withCurrentSubtitleMarker(
                currentVideo = current,
                hasSubtitles = true,
                sourceSubtitleLabel = "Has subtitles",
            )

        assertEquals(listOf("CVH (№ 2, Has subtitles)", "Alloha (№ 2)"), options.map { it.label })
    }

    @Test
    fun sourceOptionsDoNotMarkCurrentSourceWithoutVerifiedSubtitles() {
        val current = sourceVideo(
            id = 1,
            player = "CVH",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://cvh.example/hls/episode-2.m3u8",
        )

        val options = listOf(current)
            .sourceOptionsFor(
                currentVideo = current,
                selectedVoiceKey = current.matchingVoiceKey,
            )
            .withCurrentSubtitleMarker(
                currentVideo = current,
                hasSubtitles = false,
                sourceSubtitleLabel = "Has subtitles",
            )

        assertEquals(listOf("CVH (№ 2)"), options.map { it.label })
    }

    @Test
    fun currentSourceSubtitleMarkerIsRemovedWhenSubtitleMenuCannotOpen() {
        val current = sourceVideo(
            id = 1,
            player = "CVH",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://cvh.example/hls/episode-2.m3u8",
        )

        val options = listOf(current)
            .sourceOptionsFor(
                currentVideo = current,
                selectedVoiceKey = current.matchingVoiceKey,
                sourceSubtitleSourceKeys = setOf(current.matchingSourceKey),
            )
            .withCurrentSubtitleMarker(
                currentVideo = current,
                hasSubtitles = false,
                sourceSubtitleLabel = "Has subtitles",
            )

        assertEquals(listOf("CVH (№ 2)"), options.map { it.label })
    }

    @Test
    fun sourceOptionsShowPerSourceEpisodeCountsInsideSelectedVoice() {
        val allohaVideos = (1..3).map { episode ->
            sourceVideo(
                id = episode.toLong(),
                player = "Alloha",
                dubbing = "MiraiDUB",
                episode = episode.toString(),
                url = "https://alloha.example/miraidub-$episode",
            )
        }
        val kodikVideos = (1..2).map { episode ->
            sourceVideo(
                id = 100L + episode,
                player = "Kodik",
                dubbing = "MiraiDUB",
                episode = episode.toString(),
                url = "https://kodik.example/miraidub-$episode",
            )
        }
        val otherVoiceVideos = (1..5).map { episode ->
            sourceVideo(
                id = 200L + episode,
                player = "CVH",
                dubbing = "AniDUB",
                episode = episode.toString(),
                url = "https://cvh.example/anidub-$episode",
            )
        }
        val current = allohaVideos.first { it.episode == "2" }

        val options = (allohaVideos + kodikVideos + otherVoiceVideos)
            .sourceOptionsFor(current, current.matchingVoiceKey)

        assertEquals(listOf("Kodik (1-2)", "Alloha (1-3)"), options.map { it.label })
    }

    @Test
    fun voiceEpisodeCountUsesUnionAcrossSources() {
        val videos = listOf(
            sourceVideo(
                id = 1,
                player = "CVH",
                dubbing = "MiraiDUB",
                episode = "1",
                url = "https://cvh.example/miraidub-1",
            ),
            sourceVideo(
                id = 2,
                player = "CVH",
                dubbing = "MiraiDUB",
                episode = "2",
                url = "https://cvh.example/miraidub-2",
            ),
            sourceVideo(
                id = 3,
                player = "Alloha",
                dubbing = "MiraiDUB",
                episode = "2",
                url = "https://alloha.example/miraidub-2",
            ),
            sourceVideo(
                id = 4,
                player = "Alloha",
                dubbing = "MiraiDUB",
                episode = "3",
                url = "https://alloha.example/miraidub-3",
            ),
        )

        assertEquals(3, videos.availableVoiceEpisodeCount())
    }

    @Test
    fun voiceSelectionKeepsTheEpisodeAndDistinguishesStreamingFromDownloads() {
        val current = sourceVideo(
            id = 1,
            player = "CVH",
            dubbing = "AniLibria",
            episode = "2",
            url = "https://cvh.example/anilibria-2",
        )
        val earlierEpisode = sourceVideo(
            id = 2,
            player = "Kodik",
            dubbing = "DreamCast",
            episode = "1",
            url = "https://kodik.example/dreamcast-1",
        )
        val onlineCurrentEpisode = sourceVideo(
            id = 3,
            player = "Kodik",
            dubbing = "DreamCast",
            episode = "2",
            url = "https://kodik.example/dreamcast-2",
        )
        val offlineCurrentEpisode = sourceVideo(
            id = 4,
            player = "Alloha",
            dubbing = "DreamCast",
            episode = "2",
            url = "https://alloha.example/dreamcast-2",
            localPlaybackUrl = "file:///storage/emulated/0/YummyDroid/dreamcast-2.mp4",
        )

        fun switchVoice(from: VideoVariant) = playerVoiceSelectionOptions(
            groups = listOf(from, earlierEpisode, onlineCurrentEpisode, offlineCurrentEpisode)
                .groupBy(VideoVariant::matchingVoiceKey),
            currentVideo = from,
            texts = defaultPlayerControlTexts,
        ).first { it.key == offlineCurrentEpisode.matchingVoiceKey }

        val dreamCast = switchVoice(current)
        assertEquals("2", dreamCast.replacement?.episode)
        assertEquals(onlineCurrentEpisode.id, dreamCast.replacement?.id)
        val local = switchVoice(current.copy(localPlaybackUrl = "file:///offline.mp4"))
        assertEquals(offlineCurrentEpisode.id, local.replacement?.id)
        assertTrue(dreamCast.label.contains("(2)"))
        assertTrue(dreamCast.label.contains(defaultPlayerControlTexts.downloaded))
    }

    @Test
    fun voiceSelectionCannotJumpToAnUnrelatedEpisode() {
        val current = sourceVideo(
            id = 1,
            player = "CVH",
            dubbing = "AniLibria",
            episode = "7",
            url = "https://cvh.example/anilibria-7",
        )
        val laterEpisode = sourceVideo(
            id = 2,
            player = "Kodik",
            dubbing = "DreamCast",
            episode = "10",
            url = "https://kodik.example/dreamcast-10",
        )
        val firstEpisode = sourceVideo(
            id = 3,
            player = "Alloha",
            dubbing = "DreamCast",
            episode = "1",
            url = "https://alloha.example/dreamcast-1",
        )

        val options = playerVoiceSelectionOptions(
            groups = listOf(current, laterEpisode, firstEpisode).groupBy(VideoVariant::matchingVoiceKey),
            currentVideo = current,
            texts = defaultPlayerControlTexts,
        )

        assertEquals(listOf(current), options.map { it.replacement })
    }

    @Test
    fun sortedForPlayerRequiresTheSelectedSourceAndVoice() {
        val videos = listOf(
            sourceVideo(
                id = 1,
                player = "CVH",
                dubbing = "MiraiDub",
                episode = "13",
                url = "https://cvh.example/miraidub-13",
            ),
            sourceVideo(
                id = 2,
                player = "Alloha",
                dubbing = "MiraiDUB",
                episode = "14",
                url = "https://alloha.example/miraidub-14",
            ),
            sourceVideo(
                id = 3,
                player = "CVH",
                dubbing = "AniDUB",
                episode = "14",
                url = "https://cvh.example/anidub-14",
            ),
        )
        val selectedGroup = videos.first { it.player == "CVH" && it.dubbing == "MiraiDub" }.groupKey
        val selectedVoice = videos.matchingVoiceKeyForGroup(selectedGroup)
        val selectedEpisodes = videos.sortedForPlayer(selectedGroup, selectedVoice)

        assertEquals(listOf("13"), selectedEpisodes.map { it.episode })
        assertTrue(selectedEpisodes.all { it.matchingVoiceKey == selectedVoice })
    }

    @Test
    fun adjacentEpisodeNeverSwitchesProviderOrVoice() {
        val videos = listOf(
            sourceVideo(
                id = 1,
                player = "CVH",
                dubbing = "MiraiDub",
                episode = "13",
                url = "https://cvh.example/miraidub-13",
            ),
            sourceVideo(
                id = 2,
                player = "Alloha",
                dubbing = "MiraiDUB",
                episode = "14",
                url = "https://alloha.example/miraidub-14",
            ),
            sourceVideo(
                id = 3,
                player = "CVH",
                dubbing = "AniDUB",
                episode = "14",
                url = "https://cvh.example/anidub-14",
            ),
        )
        val current = videos.first { it.episode == "13" }
        val next = findAdjacentPlayerVideo(
            currentVideo = current,
            allVideos = videos,
            selectedGroup = current.groupKey,
            forward = true,
        )

        assertEquals(null, next)
    }

    @Test
    fun sourceQualityOptionsUseResolutionOnlyKeys() {
        val options = listOf(
            SourceQuality(height = 1080, bitrate = 6_000_000),
            SourceQuality(height = 1080, bitrate = 2_500_000),
        ).sourceQualityOptions()

        assertEquals(1, options.size)
        assertEquals("1080p", options.single().label)
        assertEquals("source:1080", options.single().key)
        assertEquals("height:1080", options.single().qualityOptionIdentity())
        assertFalse(options.single().hasPlayableQualityConstraint())
    }

    @Test
    fun localPlaybackRetainsRemoteHeightsAndMergesTheMatchingTrackOnlyOnce() {
        val source = sourceVideo(
            1, "Kodik", "Voice", "1", "https://kodik.example/episode-1",
            listOf(SourceQuality(1080), SourceQuality(720)),
        )
        val file = OfflineVideoFile("file:///one.mp4", qualityTitle = "720p")
        val current = source.withOfflineFile(file)
        val online = listOf(source).sourceQualityOptionsFor(current)
        val local = current.localQualityOptions()
        val merged = mergeVideoQualityOptions(online + online, local + local, false, "Saved")
        assertEquals(listOf("1080p", "720p • Saved"), merged.map { it.label })
        assertEquals("source:720", merged.last().key)
        assertEquals(file, merged.last().localFile)
        assertEquals(listOf(file), mergeVideoQualityOptions(online, local, true).map { it.localFile })
    }

    @Test
    fun sourceQualityOptionsUseOnlyCurrentPlaybackSource() {
        val kodik = sourceVideo(
            id = 1,
            player = "Kodik",
            dubbing = "AniLibria",
            episode = "14",
            url = "https://kodik.example/episode-14",
            sourceQualities = listOf(SourceQuality(height = 720), SourceQuality(height = 480)),
        )
        val alloha = sourceVideo(
            id = 2,
            player = "Alloha",
            dubbing = "AniLibria",
            episode = "14",
            url = "https://alloha.example/episode-14",
            sourceQualities = listOf(SourceQuality(height = 1080)),
        )
        val otherEpisodeKodik = sourceVideo(
            id = 3,
            player = "Kodik",
            dubbing = "AniLibria",
            episode = "15",
            url = "https://kodik.example/episode-15",
            sourceQualities = listOf(SourceQuality(height = 1080)),
        )

        val differentVideo = kodik.copy(id = 9, sourceQualities = listOf(SourceQuality(height = 1080)))
        val options = listOf(kodik, alloha, otherEpisodeKodik, differentVideo).sourceQualityOptionsFor(kodik)

        assertEquals(listOf("720p", "480p"), options.map { it.label })
    }

    @Test
    fun resolvedStreamQualitiesReplaceUnverifiedSourceMetadata() {
        val options = resolvedOnlineQualityOptions(
            streamOptions = listOf(720, 480, 360).map { SourceQuality(height = it) }.sourceQualityOptions(),
            trackOptions = listOf(SourceQuality(height = 720)).sourceQualityOptions(),
            sourceOptions = listOf(SourceQuality(height = 1080)).sourceQualityOptions(),
        )

        assertEquals(listOf(720, 480, 360), options.map { it.height })
    }

    @Test
    fun playbackSubtitleShowsCurrentEpisodeOutOfUniqueEpisodeCount() {
        val videos = (1..13).flatMap { episode ->
            listOf(
                sourceVideo(
                    id = episode.toLong(),
                    player = "CVH",
                    dubbing = "AniLibria",
                    episode = episode.toString(),
                    url = "https://cvh.example/episode-$episode.m3u8",
                ),
                sourceVideo(
                    id = 100L + episode,
                    player = "Kodik",
                    dubbing = "AniLibria",
                    episode = episode.toString(),
                    url = "https://kodik.example/episode-$episode",
                ),
            )
        }
        val current = videos.first { it.episode == "8" }

        assertEquals(
            "AniLibria • CVH • Episode 8 of 13",
            current.playbackSubtitle(defaultPlayerControlTexts, videos),
        )
    }

    @Test
    fun playbackSubtitleCountsUnionWhenVoiceHasSparseSourceRanges() {
        val cvhVideos = (1..2).map { episode ->
            sourceVideo(
                id = episode.toLong(),
                player = "CVH",
                dubbing = "Animedia",
                episode = episode.toString(),
                url = "https://cvh.example/animedia-$episode",
            )
        }
        val allohaVideos = (2..3).map { episode ->
            sourceVideo(
                id = 100L + episode,
                player = "Alloha",
                dubbing = "Animedia",
                episode = episode.toString(),
                url = "https://alloha.example/animedia-$episode",
            )
        }
        val current = allohaVideos.first { it.episode == "3" }

        assertEquals(
            "Animedia \u2022 Alloha \u2022 Episode 3 of 3",
            current.playbackSubtitle(defaultPlayerControlTexts, cvhVideos + allohaVideos),
        )
    }

    @Test
    fun playbackSubtitleShowsLocalSourceWhenRequested() {
        val current = sourceVideo(
            id = 1,
            player = "CVH",
            dubbing = "AniLibria",
            episode = "1",
            url = "https://cvh.example/episode-1.m3u8",
        )

        assertEquals(
            "AniLibria \u2022 Local \u2022 Episode 1 of 1",
            current.playbackSubtitle(defaultPlayerControlTexts, listOf(current), isLocalPlayback = true),
        )
    }

    private fun sourceVideo(
        id: Long,
        player: String,
        dubbing: String,
        episode: String,
        url: String,
        sourceQualities: List<SourceQuality> = emptyList(),
        localPlaybackUrl: String = "",
    ): VideoVariant {
        return VideoVariant(
            id = id,
            animeId = 10,
            player = player,
            dubbing = dubbing,
            episode = episode,
            url = url,
            index = episode.toIntOrNull() ?: id.toInt(),
            durationSeconds = 1_440,
            views = 0,
            localPlaybackUrl = localPlaybackUrl,
            sourceQualities = sourceQualities,
        )
    }
}
