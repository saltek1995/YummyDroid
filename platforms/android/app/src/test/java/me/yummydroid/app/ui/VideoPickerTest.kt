package me.yummydroid.app.ui

import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.VideoVariant

class VideoPickerTest {
    private fun buildVideoPickerPresentation(videos: List<VideoVariant>, selectedGroup: String?) =
        EpisodeCatalog(videos).presentation(selectedGroup)

    @Test
    fun sortingNumberedEpisodesOnlyResolvesSourcesForReadPages() {
        val reads = IntArray(1000)
        val choices = (1000 downTo 1).map { number ->
            val base = video(number.toLong(), "CVH", "A", number.toString())
            val variants = object : AbstractList<VideoVariant>() {
                override val size = 2
                override fun get(index: Int): VideoVariant {
                    reads[number - 1]++
                    return if (index == 0) base else base.copy(player = "Kodik")
                }
            }
            EpisodeChoice(variants, base.groupKey, base.downloadPlanVoiceKey)
        }
        reads.fill(0)
        val ordered = choices.sortedWith(EpisodeChoice.ordering)
        ordered.take(24).forEach { it.selected }
        assertTrue(reads.take(24).all { it > 0 })
        assertTrue(reads.drop(24).all { it == 0 })
        val before = reads.toList()
        ordered.take(24).forEach { it.selected }
        assertEquals(before, reads.toList())
        assertEquals("1000", ordered.last().selected.episode)
        assertTrue(reads.last() > 0)
    }

    @Test
    fun pageSelectionMatchesPlayerOrderForSpecialsTiesAndIncompleteVoices() {
        val base = video(1, "CVH", "A", "1", views = 10)
        val variants = listOf(
            base, base.copy(id = 2, episode = "1.0", dubbing = "B"),
            base.copy(id = 3, episode = "Special", index = 3),
            base.copy(id = 4, episode = "Special", index = 5, dubbing = "B"),
            base.copy(id = 5, episode = "3", index = 3),
            base.copy(id = 6, episode = "2,5", index = 2, dubbing = "B"),
            base.copy(id = 7, episode = "", index = 0),
            base.copy(id = 8, episode = "2", index = 2, localPlaybackUrl = "file:///2.mp4"),
            base,
        )
        val catalog = EpisodeCatalog(variants)
        for (group in listOf(base.groupKey, variants[1].groupKey, null)) {
            val result = catalog.presentation(group)
            val reference = variants.groupBy(VideoVariant::matchingEpisodeKey).values.map {
                it.preferredEpisodeVariant(result.selectedSourceKey, result.selectedVoiceKey)!!
            }.sortedForPlayer()
            assertEquals(reference, result.displayVideos)
            assertEquals(20L, result.episodeViewsByKey["1"])
            assertEquals(reference.indexOfFirst { it.episode == "2,5" }, episodeJumpIndex(result.displayVideos, "2.5"))
        }
    }

    @Test
    fun pageProgressMatchesFullScanForNumericAliasesAndConflictingSources() {
        val saved = progress(1000, 10000)
        val history = listOf(
            saved.copy(videoId = 12L, groupKey = "Other|MiraiDub", episode = "1,0"),
            saved.copy(videoId = 13L, episode = "01"),
            saved.copy(videoId = 14L, groupKey = "", episode = "Special"),
            saved.copy(videoId = 15L, episode = ""),
        )
        val index = EpisodeProgressIndex(history)
        val base = video(100, "CVH", "MiraiDub", "1")
        for (variant in listOf(base, base.copy(episode = "Series 1"), base.copy(episode = " Special "),
            base.copy(id = 15, episode = "5"), base.copy(episode = "6"), base.copy(dubbing = "other"))) {
            assertEquals(history.progressFor(variant), index.progressFor(variant))
        }
    }

    @Test
    fun largeTitleKeepsAllEpisodesPreferredVoiceAndViewTotals() {
        val videos = (1..1181).flatMap { episode ->
            (0..4).flatMap { voice ->
                listOf("Kodik", "Alloha", "CVH").mapIndexed { source, player ->
                    video((episode * 100 + voice * 10 + source).toLong(), player, "Voice $voice", episode.toString(), views = 1)
                }
            }
        }.reversed()
        val selected = videos.first { it.dubbing == "Voice 2" }
        val presentation = buildVideoPickerPresentation(videos, selected.groupKey)
        assertEquals((1..1181).map(Int::toString), presentation.displayVideos.map { it.episode })
        assertTrue(presentation.displayVideos.all { it.groupKey == selected.groupKey })
        assertTrue(presentation.episodeViewsByKey.values.all { it == 15L })
    }

    @Test
    fun downloadedEpisodeIndexMatchesCandidateSelectionAcrossSourcesAndEpisodeFormats() {
        val online = video(1, "CVH", "Voice A", "1")
        val downloaded = video(2, "Alloha", "Voice B", "1").copy(
            episode = "1.0",
            localPlaybackUrl = "file:///downloads/episode.mp4",
        )
        val sameVoice = video(3, "CVH", "Voice B", "1")
        val fallback = downloaded.copy(id = 4, episode = "2")
        val videos = listOf(online, downloaded, sameVoice, fallback)
        val selected = buildVideoPickerPresentation(videos, online.groupKey)
        assertEquals(fallback, selected.displayVideos.last())
        assertEquals(emptyMap(), indexDownloadedEpisodeVariants(videos, selected.selectedVoiceKey))
        assertEquals(sameVoice.downloadPlanVoiceKey, videos.pickerVoiceKey(sameVoice.groupKey))
        val index = indexDownloadedEpisodeVariants(videos, sameVoice.downloadPlanVoiceKey)
        assertEquals(listOf(downloaded), index[online.matchingEpisodeKey])
        assertEquals(listOf(fallback), index[fallback.matchingEpisodeKey])
        assertEquals(null, emptyList<VideoVariant>().pickerVoiceKey(null))
    }

    @Test
    fun episodeFocusWaitsUntilTargetPageIsSettled() {
        assertFalse(shouldRestoreEpisodeGridFocus(null, 1, 1, scrollInProgress = false))
        assertFalse(shouldRestoreEpisodeGridFocus(2, 1, 0, scrollInProgress = false))
        assertFalse(shouldRestoreEpisodeGridFocus(2, 1, 1, scrollInProgress = true))
        assertTrue(shouldRestoreEpisodeGridFocus(2, 1, 1, scrollInProgress = false))
    }

    @Test
    fun presentationKeepsSelectedSourceVoiceFallbackAndEpisodeViews() {
        val preferred = video(1, "CVH", "MiraiDub", "1", views = 10)
        val voiceFallback = video(2, "Alloha", "MiraiDUB", "2", views = 20)
        val anotherVoice = video(3, "Alloha", "AniDUB", "1", views = 30)

        val presentation = buildVideoPickerPresentation(
            videos = listOf(preferred, voiceFallback, anotherVoice),
            selectedGroup = preferred.groupKey,
        )

        assertEquals(preferred.groupKey, presentation.selectedSourceKey)
        assertEquals(preferred.downloadPlanVoiceKey, presentation.selectedVoiceKey)
        assertEquals(listOf("1", "2"), presentation.displayVideos.map(VideoVariant::episode))
        assertEquals(40L, presentation.episodeViewsByKey[preferred.matchingEpisodeKey])
        assertEquals(20L, presentation.episodeViewsByKey[voiceFallback.matchingEpisodeKey])
    }

    @Test
    fun presentationIncludesAllEpisodesWhenDefaultVoiceHasOnlyEightOfTwelve() {
        val preferred = (1..8).map { episode ->
            video(episode.toLong(), "CVH", "AniMount", episode.toString())
        }
        val completeVoice = (1..12).map { episode ->
            video(100L + episode, "Alloha", "AniDUB", episode.toString())
        }
        val videos = completeVoice.reversed() + preferred.reversed()

        val initial = buildVideoPickerPresentation(videos, selectedGroup = null)
        val selected = buildVideoPickerPresentation(videos, preferred.first().groupKey)
        val changed = buildVideoPickerPresentation(videos, completeVoice.first().groupKey)

        val episodes = (1..12).map(Int::toString)
        assertEquals(episodes, initial.displayVideos.map(VideoVariant::episode))
        assertEquals(episodes, selected.displayVideos.map(VideoVariant::episode))
        assertEquals(episodes, changed.displayVideos.map(VideoVariant::episode))
        assertEquals(preferred, selected.displayVideos.take(8))
        assertEquals(completeVoice.drop(8), selected.displayVideos.drop(8))
        assertEquals(completeVoice, changed.displayVideos)
    }

    @Test
    fun presentationCombinesDisjointEpisodesAndDeduplicatesEpisodeFormats() {
        val first = video(1, "CVH", "AniMount", "1")
        val firstOtherVoice = video(2, "Alloha", "AniDUB", "1").copy(episode = "1.0")
        val second = video(3, "Alloha", "AniDUB", "2")
        val third = video(4, "CVH", "AniMount", "3")
        val presentation = buildVideoPickerPresentation(
            listOf(third, second, firstOtherVoice, first),
            selectedGroup = first.downloadPlanVoiceKey,
        )

        assertEquals(listOf(first, second, third), presentation.displayVideos)
    }

    @Test
    fun presentationAcceptsVoiceKeyWhenSourceGroupIsUnavailable() {
        val preferred = video(1, "CVH", "MiraiDub", "1")
        val voiceFallback = video(2, "Alloha", "MiraiDUB", "2")
        val anotherVoice = video(3, "Alloha", "AniDUB", "1")

        val presentation = buildVideoPickerPresentation(
            videos = listOf(preferred, voiceFallback, anotherVoice),
            selectedGroup = preferred.downloadPlanVoiceKey,
        )

        assertNull(presentation.selectedSourceKey)
        assertEquals(preferred.downloadPlanVoiceKey, presentation.selectedVoiceKey)
        assertEquals(listOf("1", "2"), presentation.displayVideos.map(VideoVariant::episode))
    }

    @Test
    fun phoneUsesTwoCompactColumnsAndKeepsTheSelectedEpisodeVisibleAfterReflow() {
        val width = 360.dp - EpisodeGridHorizontalPadding * 2
        val portrait = episodeLayoutAtAnchor(width, 1181, 1180, 1f)
        assertEquals(2, portrait.columns)
        assertEquals(8, portrait.pageSize)
        assertEquals(56.dp, portrait.cardHeight)
        assertEquals(248.dp, portrait.heightFor(portrait.pageSize))
        assertEquals(1176, portrait.pageStart)
        assertEquals(1181, portrait.pageEnd)
        assertEquals(184.dp, portrait.pageContentHeight)
        val landscape = episodeLayoutAtAnchor(768.dp, 1181, 1180, 1f)
        assertEquals(4, landscape.columns)
        val largeText = episodeLayoutAtAnchor(width, 1181, 1180, 1.6f)
        assertEquals(1, largeText.columns)
        assertTrue(largeText.cardHeight > portrait.cardHeight)
        for (page in listOf(landscape, largeText)) {
            assertTrue(1180 in page.pageStart until page.pageEnd)
        }
    }

    @Test
    fun episodeJumpAcceptsNumberedRecapsAndPrefersAnExactEpisode() {
        val recap = video(1, "CVH", "A", "12").copy(episode = "12 [рекап]")
        val regular = video(2, "CVH", "A", "12")
        val videos = EpisodeCatalog(listOf(recap)).presentation(null).displayVideos
        assertEquals(0, episodeJumpIndex(videos, "12"))
        assertEquals(0, episodeJumpIndex(videos, "12,0"))
        assertEquals(1, episodeJumpIndex(listOf(recap, regular), "12"))
        assertNull(episodeJumpIndex(videos, "1"))
    }

    @Test
    fun savedEpisodeUsesItsNormalizedKeyAfterFilteringOrSelectingADifferentVoice() {
        val first = video(1, "CVH", "A", "1")
        val saved = video(2, "CVH", "A", "17")
        val alternate = saved.copy(id = 3, dubbing = "B", episode = "017.0")
        val catalog = EpisodeCatalog(listOf(first, saved, alternate))
        val selected = catalog.presentation(alternate.groupKey).displayVideos
        assertEquals(alternate, selected.last())
        assertEquals(1, selected.episodeIndexForKey(saved.matchingEpisodeKey))
        assertEquals(0, selected.drop(1).episodeIndexForKey(saved.matchingEpisodeKey))
        assertNull(selected.take(1).episodeIndexForKey(saved.matchingEpisodeKey))
        assertNull(selected.episodeIndexForKey(null))
    }

    @Test
    fun gridLayoutPreservesColumnLimitsAndFourRowPages() {
        assertEquals(1, episodeGridColumns(100.dp))
        assertEquals(2, episodeGridColumns(304.dp))
        assertEquals(5, episodeGridColumns(2_000.dp))

        val layout = episodeGridLayout(
            width = 1_920.dp,
            itemCount = 41,
            requestedPage = 99,
        )

        assertEquals(5, layout.columns)
        assertEquals(20, layout.pageSize)
        assertEquals(3, layout.pageCount)
        assertEquals(2, layout.normalizedPage)
        assertEquals(40, layout.pageStart)
        assertEquals(41, layout.pageEnd)
        assertEquals(58.dp, layout.pageContentHeight)
        assertEquals(256.dp, layout.heightFor(layout.pageSize))
        assertEquals(1, layout.itemCount(page = 2, total = 41))
    }

    @Test
    fun shortLastPageUsesOnlyItsRowsAndRetainsDpadRowAcrossPages() {
        val first = episodeGridLayout(568.dp, 16, 0)
        val last = episodeGridLayout(568.dp, 16, 1)
        assertEquals(12, last.pageStart)
        assertEquals(12, last.pageSize)
        assertEquals(3, first.activeColumns)
        assertEquals(2, last.activeColumns)
        assertEquals(120.dp, last.pageContentHeight)
        assertEquals(2, VisualGridPage(12, 3).horizontalTarget(5, 4, VisualGridDirection.Right, 2))
        assertEquals(5, VisualGridPage(4, 2).horizontalTarget(2, 12, VisualGridDirection.Left, 3))
    }

    @Test
    fun singlePageGridBalancesShortSeasonsWithoutLeavingAnOrphanRow() {
        assertEquals(2, episodeGridLayout(568.dp, 4, 0).columns)
        assertEquals(4, episodeGridLayout(868.dp, 4, 0).columns)
        assertEquals(4, episodeGridLayout(868.dp, 8, 0).columns)
        assertEquals(5, episodeGridLayout(868.dp, 21, 0).columns)
    }

    @Test
    fun singlePageGridUsesActualRowsAndCompactCardHeight() {
        val layout = episodeGridLayout(
            width = 320.dp,
            itemCount = 3,
            requestedPage = 0,
        )

        assertEquals(2, layout.columns)
        assertTrue(layout.compactCards)
        assertEquals(1, layout.pageCount)
        assertEquals(120.dp, layout.pageContentHeight)
    }

    @Test
    fun progressFractionKeepsMinimumVisibilityAndBounds() {
        assertEquals(0f, progress(positionMs = 0L, durationMs = 100_000L).watchProgressFraction())
        assertEquals(0.08f, progress(positionMs = 1_000L, durationMs = 100_000L).watchProgressFraction())
        assertEquals(0.08f, progress(positionMs = 1_000L, durationMs = 0L).watchProgressFraction())
        assertEquals(1f, progress(positionMs = 150_000L, durationMs = 100_000L).watchProgressFraction())
    }

    @Test
    fun resumePositionStaysBeforeKnownDurationEnd() {
        assertEquals(
            95_000L,
            progress(positionMs = 99_000L, durationMs = 100_000L).safeResumePositionMs(),
        )
        assertNull(progress(positionMs = 3_000L, durationMs = 4_000L).safeResumePositionMs())
        assertEquals(
            12_000L,
            progress(positionMs = 12_000L, durationMs = 0L).safeResumePositionMs(),
        )
        assertNull(progress(positionMs = -1L, durationMs = 0L).safeResumePositionMs())
    }

    @Test
    fun playbackBindingPreservesDisabledResumeAndDirectActions() {
        val video = video(1, "CVH", "MiraiDub", "1")
        val directPlays = mutableListOf<Long>()
        val resumePlays = mutableListOf<Pair<Long, Long>>()
        val binding = EpisodePlaybackBinding(
            selectedVoice = video.downloadPlanVoiceKey,
            forcedOfflineMode = false,
            onPlayVideo = { selected -> directPlays += selected.id },
            onPlayVideoWithResumeChoice = { selected, position -> resumePlays += selected.id to position },
        )

        binding.play(video, progress(positionMs = 20_000L, durationMs = 100_000L), enabled = false)
        binding.play(video, progress(positionMs = 20_000L, durationMs = 100_000L), enabled = true)
        binding.play(video, progress(positionMs = 0L, durationMs = 100_000L), enabled = true)

        assertEquals(listOf(video.id to 20_000L), resumePlays)
        assertEquals(listOf(video.id), directPlays)
    }

    @Test
    fun gridNavigatorKeepsHorizontalInputInsideEpisodeBlockAtOuterPageEdges() {
        val firstPage = episodeGridLayout(width = 320.dp, itemCount = 9, requestedPage = 0)
        val middlePage = episodeGridLayout(width = 320.dp, itemCount = 17, requestedPage = 1)
        val lastPage = episodeGridLayout(width = 320.dp, itemCount = 9, requestedPage = 1)
        val changedPages = mutableListOf<Int>()
        val focusedSlots = mutableListOf<Int>()

        fun navigator(layout: EpisodeGridLayout, visible: Int) = EpisodeGridNavigator(
            layout = layout,
            totalItemCount = 9,
            visibleItemCount = visible,
            requestFocusAt = { focusSlot ->
                focusedSlots += focusSlot
                true
            },
            onChangePage = { page, _ ->
                changedPages += page
                true
            },
        )

        assertTrue(navigator(firstPage, 8).handleDirection(0, Key.DirectionLeft))
        assertTrue(navigator(firstPage, 8).handleDirection(1, Key.DirectionRight))
        assertTrue(navigator(lastPage, 1).handleDirection(0, Key.DirectionRight))
        assertEquals(listOf(1), changedPages)

        assertTrue(
            navigator(middlePage, 8).handlePagerControlDirection(
                EpisodeNextPageFocusSlot,
                Key.DirectionLeft,
            ),
        )
        assertEquals(listOf(EpisodeJumpFocusSlot), focusedSlots)
        assertTrue(navigator(middlePage, 8).handlePagerControlDirection(EpisodeJumpFocusSlot, Key.DirectionLeft))
        assertEquals(listOf(EpisodeJumpFocusSlot, EpisodePreviousPageFocusSlot), focusedSlots)
        focusedSlots.clear()
        assertTrue(navigator(firstPage, 8).handlePagerControlDirection(EpisodeJumpFocusSlot, Key.DirectionLeft))
        assertTrue(navigator(lastPage, 1).handlePagerControlDirection(EpisodeJumpFocusSlot, Key.DirectionRight))
        assertTrue(
            navigator(firstPage, 8).handlePagerControlDirection(
                EpisodeNextPageFocusSlot,
                Key.DirectionRight,
            ),
        )
        assertTrue(focusedSlots.isEmpty())
    }

    @Test
    fun pagerControlFocusStaysOnAnAvailableControlAfterPageChange() {
        assertEquals(
            EpisodeNextPageFocusSlot,
            episodePageControlFocusSlot(EpisodePreviousPageFocusSlot, targetPage = 0, pageCount = 3),
        )
        assertEquals(
            EpisodePreviousPageFocusSlot,
            episodePageControlFocusSlot(EpisodeNextPageFocusSlot, targetPage = 2, pageCount = 3),
        )
        assertEquals(
            EpisodeNextPageFocusSlot,
            episodePageControlFocusSlot(EpisodeNextPageFocusSlot, targetPage = 1, pageCount = 3),
        )
    }

    @Test
    fun bottomEpisodeRowAlwaysEntersAvailablePagerControlsBeforeLaterBlocks() {
        assertEquals(
            EpisodeNextPageFocusSlot,
            episodePagerControlFocusSlotForCard(localIndex = 6, columns = 2, page = 0, pageCount = 3),
        )
        assertEquals(
            EpisodePreviousPageFocusSlot,
            episodePagerControlFocusSlotForCard(localIndex = 6, columns = 2, page = 1, pageCount = 3),
        )
        assertEquals(
            EpisodeNextPageFocusSlot,
            episodePagerControlFocusSlotForCard(localIndex = 7, columns = 2, page = 1, pageCount = 3),
        )
        assertEquals(
            EpisodePreviousPageFocusSlot,
            episodePagerControlFocusSlotForCard(localIndex = 0, columns = 2, page = 2, pageCount = 3),
        )
    }

    @Test
    fun pagerControlsReturnToCorrespondingEdgeOfLastEpisodeRow() {
        assertEquals(
            6,
            episodeCardFocusSlotAbovePagerControl(
                EpisodePreviousPageFocusSlot,
                visibleItemCount = 8,
                columns = 2,
            ),
        )
        assertEquals(
            7,
            episodeCardFocusSlotAbovePagerControl(
                EpisodeNextPageFocusSlot,
                visibleItemCount = 8,
                columns = 2,
            ),
        )
    }

    @Test
    fun gridNavigatorRoutesBottomRowThroughPagerControls() {
        val layout = episodeGridLayout(width = 320.dp, itemCount = 17, requestedPage = 0)
        val focusedSlots = mutableListOf<Int>()
        val navigator = EpisodeGridNavigator(
            layout = layout,
            totalItemCount = 17,
            visibleItemCount = 8,
            requestFocusAt = { focusSlot ->
                focusedSlots += focusSlot
                true
            },
            onChangePage = { _, _ -> false },
        )

        assertTrue(navigator.handleDirection(localIndex = 6, Key.DirectionDown))
        assertEquals(listOf(EpisodeNextPageFocusSlot), focusedSlots)
        assertTrue(navigator.handlePagerControlDirection(EpisodeNextPageFocusSlot, Key.DirectionUp))
        assertEquals(listOf(EpisodeNextPageFocusSlot, 7), focusedSlots)
    }

    @Test
    fun eachVoiceAppearsOnceWhileTheSavedPlayerRemainsAvailableForPlayback() {
        val first = video(1, "First", "Studio", "1")
        val secondVoice = video(2, "First", "Voice B", "1")
        val secondSource = video(3, "Second", "STUDIO", "1")
        val unnamed = listOf(first.copy(dubbing = ""), secondSource.copy(dubbing = ""))
        val catalog = EpisodeCatalog(listOf(first, secondVoice, secondSource) + unnamed)
        assertEquals(listOf(listOf(first, secondSource), listOf(secondVoice), unnamed), catalog.voices.values.toList())
        assertEquals(secondSource, catalog.presentation(secondSource.groupKey).displayVideos.single())
        assertEquals(unnamed.last(), catalog.presentation(unnamed.last().groupKey).displayVideos.single())
    }

    @Test
    fun aRemovedSourceOffersEachRemainingPlayerOnceForTheChosenVoice() {
        val previous = video(1, "Kodik", "North", "1")
        val first = video(2, "Alloha", "South", "1")
        val next = video(3, "Alloha", "South", "2")
        val alternate = video(4, "CVH", "South", "1")
        val catalog = EpisodeCatalog(listOf(first, next, alternate, video(5, "CVH", "North", "1")))
        val choices = catalog.sourceChoicesForVoice(first.downloadPlanVoiceKey, previous.groupKey)
        assertEquals(listOf(first, alternate), choices)
        assertEquals(listOf(first, next), catalog.presentation(choices.first().groupKey).displayVideos)
    }

    @Test
    fun changingVoiceKeepsAnAvailableSourceAndRequiresAChoiceWhenItIsMissing() {
        val current = video(1, "Kodik", "North", "1")
        val alternate = video(2, "Alloha", "South", "1")
        val priority = video(3, "CVH", "South", "1")
        val same = video(4, "Kodik", "South", "1")
        val cached = alternate.copy(localPlaybackUrl = "file:///offline.mp4")
        val catalog = EpisodeCatalog(listOf(current, alternate, priority, same, cached))
        assertEquals(same.groupKey, catalog.groupForVoice(same.downloadPlanVoiceKey, current.groupKey))
        assertEquals(priority.groupKey, catalog.groupForVoice(same.downloadPlanVoiceKey, null))
        assertEquals(same, catalog.presentation(same.groupKey).displayVideos.single())
        assertTrue(catalog.sourceChoicesForVoice(same.downloadPlanVoiceKey, current.groupKey).isEmpty())
        val missing = EpisodeCatalog(listOf(current, alternate, priority))
        assertEquals(listOf(alternate, priority), missing.sourceChoicesForVoice(same.downloadPlanVoiceKey, current.groupKey))
    }

    private fun video(
        id: Long,
        player: String,
        dubbing: String,
        episode: String,
        views: Long = 0L,
    ): VideoVariant {
        return VideoVariant(
            id = id,
            animeId = 10L,
            player = player,
            dubbing = dubbing,
            episode = episode,
            url = "https://example.com/$id",
            index = episode.toInt(),
            durationSeconds = 1_440,
            views = views,
        )
    }

    private fun progress(positionMs: Long, durationMs: Long): PlaybackProgress {
        return PlaybackProgress(
            animeId = 10L,
            videoId = 1L,
            groupKey = "CVH|MiraiDub",
            episode = "1",
            positionMs = positionMs,
            durationMs = durationMs,
            updatedAtMs = 0L,
        )
    }
}
