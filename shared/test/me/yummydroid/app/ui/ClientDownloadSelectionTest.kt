package me.yummydroid.app.ui

import androidx.compose.ui.unit.dp
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey
import me.yummydroid.app.downloadNumber
import me.yummydroid.app.preferredQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientDownloadSelectionTest {
    @Test
    fun downloadPageKeepsItsAnchorAcrossResizeAndClampsAfterCatalogChanges() {
        assertEquals(1, downloadEpisodeLayout(280.dp, 1, 0, 1f).pageCount)
        assertEquals(1, downloadEpisodeLayout(640.dp, 12, 0, 1f).pageCount)
        val last = downloadEpisodeLayout(640.dp, 13, 12, 1f)
        assertEquals(2, last.pageCount)
        assertEquals(12, last.pageStart)
        assertEquals(13, last.pageEnd)
        val clamped = downloadEpisodeLayout(640.dp, 13, 1180, 1f)
        assertEquals(last, clamped)
        for ((width, columns) in listOf(280 to 1, 420 to 2, 640 to 3)) {
            val page = downloadEpisodeLayout(width.dp, 1181, 42, 1f)
            assertEquals(columns * 4, page.pageSize)
            assertTrue(42 in page.pageStart until page.pageEnd)
        }
        assertEquals(8, downloadEpisodeLayout(640.dp, 1181, 42, 1.5f).pageSize)
    }

    @Test
    fun downloadPageUsesActualNumbersAndDoesNotLimitTheSelectionToVisibleEpisodes() {
        val episodes = listOf(6, 8, 9, 10, 52, 53).map(::video)
        val source = downloadVoiceChoices(episodes, null, setOf(8L), setOf(9L)).single()
        val index = requireNotNull(episodeJumpIndex(source.episodes, "53"))
        val page = downloadEpisodeLayout(300.dp, episodes.size, index, 1f)
        assertEquals("52-53", source.episodes.episodePageNumbers(page.pageStart, page.pageEnd))
        assertEquals(setOf(6L, 10L, 52L, 53L), source.range("6-53"))
        assertNull(episodeJumpIndex(source.episodes, "51"))
    }

    private fun video(number: Int) = VideoVariant(
        id = number.toLong(), animeId = 7L, player = "Кино", playerId = 11L, dubbing = "Студия",
        episode = number.toString(), index = number, url = "https://example.test/$number.mp4",
        durationSeconds = null, views = 0L,
    )

    @Test
    fun oneRowPerVoiceIncludesComplementaryEpisodesFromEveryPlayer() {
        val selected = video(2)
        val namesake = video(3).copy(playerId = 12L)
        val otherPlayer = video(4).copy(player = "Kodik", playerId = 13L)
        val redubbed = video(5).copy(dubbing = "Перевод")
        val videos = listOf(otherPlayer, selected, namesake, redubbed)
        val sources = downloadVoiceChoices(videos, selected.groupKey, emptySet())
        assertEquals(listOf("Студия", "Перевод"), sources.map { it.label })
        assertEquals(listOf(selected, namesake, otherPlayer), sources.first().episodes)
        assertEquals(listOf(namesake), sources.first().selected(setOf(namesake.id)))
        assertEquals(listOf(redubbed),
            downloadVoiceChoices(videos, redubbed.downloadPlanVoiceKey, emptySet()).first().episodes)
    }

    @Test
    fun anExistingAlternativeCoversItsEpisodeAcrossPlayersOfTheSameVoice() {
        val first = video(1)
        val alternate = video(11).copy(episode = "01.0")
        val otherPlayer = video(12).copy(episode = "1", playerId = 12L)
        val videos = listOf(first, first.copy(), alternate, video(2), otherPlayer)
        val sources = downloadVoiceChoices(videos, first.groupKey, setOf(alternate.id))
        val source = sources.first()
        assertEquals(2, source.episodes.size)
        assertEquals(setOf(2L), source.available)
        assertEquals(listOf(video(2)), source.selected(videos.mapTo(hashSetOf(), VideoVariant::id)))
        assertEquals(setOf(2L), source.range("1-2"))
        assertEquals(alternate, sources.single().episodes.first())
        val queuedAndSaved = downloadVoiceChoices(videos, first.groupKey, setOf(alternate.id), setOf(first.id)).single()
        assertTrue(queuedAndSaved.episodes.first().id in queuedAndSaved.downloaded)
        assertEquals(setOf(2L), queuedAndSaved.available)
    }

    @Test
    fun nevafilmAppearsOnceAndKeepsTheOriginalFileFromThePreferredPlayer() {
        val aksor = video(1).copy(player = "Плеер Aksor", dubbing = "Невафильм")
        val kodik = aksor.copy(id = 3, player = "Плеер Kodik", playerId = 19L)
        val choice = downloadVoiceChoices(listOf(aksor, kodik), kodik.groupKey, emptySet()).single()
        assertEquals("Невафильм", choice.label)
        assertEquals(1, choice.episodes.size)
        assertEquals(listOf(kodik), choice.selected(choice.available))
    }

    @Test
    fun anIndexedFallbackDoesNotDuplicateAnExplicitEpisodeOrMatchByFileId() {
        val indexed = video(2).copy(episode = "")
        val unnumbered = video(3).copy(episode = "", index = 0)
        val explicit = video(22).copy(episode = "02")
        val source = downloadVoiceChoices(listOf(indexed, unnumbered, explicit), null, setOf(explicit.id)).single()
        assertEquals(2, source.episodes.size)
        assertEquals(emptySet<Long>(), source.range("2-3"))
        assertEquals(listOf(unnumbered), source.selected(source.available))
    }

    @Test
    fun skipsConflictingFileIdsAndDeduplicatesNormalizedEpisodeNumbers() {
        val first = video(1)
        val collision = video(2)
        val ambiguous = listOf(
            collision, collision.copy(episode = "3"),
            video(4), video(4).copy(playerId = 17L),
            video(5), video(5).copy(dubbing = "Иная"),
        )
        assertTrue(downloadVoiceChoices(ambiguous, null, emptySet()).isEmpty())
        val source = downloadVoiceChoices(ambiguous + listOf(
            video(11).copy(episode = "01,0"), first, first.copy(episode = "01"),
        ), null, emptySet()).single()
        assertEquals(listOf(first), source.selected(source.available))
    }

    @Test
    fun rangeSelectsAvailableWholeNumbersAndReturnsThemInPlaybackOrder() {
        val indexed = video(8).copy(episode = "")
        val special = video(7).copy(episode = "OVA")
        val extra = video(21).copy(episode = "2,5")
        val videos = listOf(indexed, video(6), extra, video(2), video(1), video(5), special)
        val source = downloadVoiceChoices(videos, null, setOf(2L)).single()
        assertEquals(setOf(1L, 5L, 6L, 8L), source.range("8, 01 – 5; 5—6"))
        assertEquals(listOf(video(1), video(5), video(6), indexed),
            source.selected(checkNotNull(source.range("1-2147483647"))))
        assertEquals(listOf(video(1), extra, video(5), video(6), special, indexed), source.selected(source.available))
        assertEquals(emptySet<Long>(), source.range("2-4"))
    }

    @Test
    fun partialOrInvalidRangesCannotQueueAnAccidentalSubset() {
        val source = downloadVoiceChoices(listOf(video(1), video(2)), null, emptySet()).single()
        for (text in listOf("", " ", "1-", "-2", "2–1", "1,", "1--2", "1, 2a", "1.5", "1-2147483648")) {
            assertNull(text, source.range(text))
        }
    }

    @Test
    fun exactGridSelectionPinsTheChosenProviderForSpecialsAndFractions() {
        val special = video(1).copy(episode = "OVA", sourceQualities = listOf(SourceQuality(720)))
        val mirror = special.copy(id = 101, player = "Kodik", playerId = 12L)
        val fraction = video(2).copy(episode = "2,5", sourceQualities = listOf(SourceQuality(720)))
        val unselected = video(3)
        val wrongVoice = special.copy(id = 201, dubbing = "Другая")
        val ambiguous = special.copy(id = 202, player = "Другой")
        val variants = listOf(special, mirror, fraction, unselected, wrongVoice, ambiguous, ambiguous.copy(episode = "4"))
        val source = downloadVoiceChoices(variants, special.groupKey, emptySet()).first()
        val picked = source.selectedVariants(setOf(special.id, fraction.id))
        assertEquals(listOf(special, fraction), picked)
        val result = DownloadPlanBuildRequest(7L, "Title", picked, PreferredQuality.P720, source.key, true).build()
        assertEquals(2, result.totalEpisodes)
        assertEquals(setOf(special.downloadNumber, fraction.downloadNumber), result.plan.items.map { it.episodeKey }.toSet())
        assertTrue(result.plan.items.all { it.preferredQuality == PreferredQuality.P720 })
        assertTrue(result.plan.items.all { it.sourceKeys == setOf(special.downloadSourceKey) })
    }

    @Test
    fun sourceSelectorKeepsNamesakesDistinctAndCannotSubmitStaleEpisodeIds() {
        val first = video(1).copy(player = "Плеер Kodik")
        val second = first.copy(id = 9L, playerId = 12L)
        val more = second.copy(id = 10L, episode = "2")
        val voice = downloadVoiceChoices(listOf(first, second, more), null, emptySet()).single()
        val providers = voice.providers(emptySet(), emptySet(), true, PreferredQuality.P720)
        assertEquals(listOf("Kodik · 11", "Kodik · 12"), providers.map { it.sourceTitle(providers) })
        assertEquals("Kodik", providers.last().sourceTitle(providers.takeLast(1)))
        val state = DownloadPlanDialogMutableState(voice, PreferredQuality.P720, second.downloadProvider)
        state.enterRange("2")
        state.selectProvider(providers.last())
        assertEquals(setOf(more.id), state.grid(providers.last()).checked)
        state.selectProvider(providers.first())
        assertEquals("", state.episodeRange)
        assertEquals(setOf(first.id), state.grid(providers.first()).checked)
        assertEquals(PreferredQuality.P720, state.selectedQuality)
        assertTrue(runCatching {
            DownloadPlanBuildRequest(7, "Title", listOf(first, second), PreferredQuality.P720, voice.key, true)
        }.isFailure)
        assertTrue(runCatching {
            DownloadPlanBuildRequest(7, "Title", listOf(first.copy(url = "https://test.example/master.m3u8")),
                PreferredQuality.Auto, voice.key, true)
        }.isFailure)
    }

    @Test
    fun onlyMissingRespectsLocalQualityAndAlwaysReservesUnfinishedTransfers() {
        val local = video(11).copy(episode = "01", localFiles = listOf(
            OfflineVideoFile("file:///download.mp4", bytes = 100L, qualityTitle = "720p"),
        ))
        val videos = listOf(video(1), local, video(2), video(3), video(4))
        fun choice(quality: PreferredQuality, missing: Boolean = true) =
            downloadVoiceChoices(videos, null, setOf(2L), setOf(3L), missing, quality).single()
        val missing = choice(PreferredQuality.P720)
        assertEquals(setOf(4L), missing.available)
        assertEquals(setOf(local.id, 2L), missing.downloaded)
        assertEquals(listOf(video(4)), missing.selectedVariants(setOf(1L, 2L, 3L, 4L, 11L)))
        assertEquals(setOf(4L), choice(PreferredQuality.Auto).available)
        val otherQuality = choice(PreferredQuality.P1080)
        assertEquals(listOf(local, video(4)), otherQuality.selectedVariants(otherQuality.available))
        val replace = choice(PreferredQuality.P720, missing = false)
        assertEquals(listOf(local, video(2), video(4)), replace.selectedVariants(replace.available))
        val legacy = downloadVoiceChoices(listOf(video(2)), null, setOf(2L)).single()
        assertTrue(legacy.hasLocalFiles)
        assertTrue(legacy.available.isEmpty())
        val all = downloadVoiceChoices(listOf(video(2)), null, setOf(2L), onlyMissing = false).single()
        assertEquals(setOf(2L), all.available)
        assertEquals(setOf(2L), all.downloaded)
    }

    @Test
    fun preferredVoiceAndAnIndividualFilmAreSelectedOnEachOpen() {
        val film = video(1).copy(episode = "", index = 0)
        val alternative = video(2).copy(dubbing = "Вторая")
        val choices = downloadVoiceChoices(listOf(film, alternative), alternative.groupKey, emptySet())
        val state = DownloadPlanDialogMutableState(choices.first(), PreferredQuality.Auto)
        assertEquals(DownloadPlanStep.Episodes, state.step)
        assertEquals(alternative.downloadPlanVoiceKey, state.selectedVoiceKey)
        assertEquals(setOf(2L), state.grid(choices.first()).checked)
        state.selectVoice(choices.last())
        assertEquals(setOf(1L), state.grid(choices.last()).checked)
        state.selectEpisodes(emptySet())
        val reopened = DownloadPlanDialogMutableState(choices.first(), PreferredQuality.Auto)
        assertEquals(setOf(2L), reopened.grid(choices.first()).checked)
    }

    @Test
    fun voiceWithoutCurrentProviderWaitsForExplicitChoiceAndBackPreservesTheGrid() {
        val one = video(1).copy(player = "Alloha", playerId = 11)
        val two = video(2).copy(player = "Kodik", playerId = 12, dubbing = "Вторая")
        val voices = downloadVoiceChoices(listOf(one, two), one.groupKey, emptySet())
        val state = DownloadPlanDialogMutableState(voices.first(), PreferredQuality.P720)
        state.enterRange("1")
        state.selectVoice(voices.last())
        assertEquals(DownloadPlanStep.Source, state.step)
        assertEquals(one.downloadProvider, state.selectedProvider)
        assertEquals(one.downloadPlanVoiceKey, state.selectedVoiceKey)
        assertEquals(two.downloadPlanVoiceKey, state.pendingVoiceKey)
        state.changeStep(DownloadPlanStep.Episodes)
        assertEquals(DownloadPlanStep.Voice, state.step)
        assertNull(state.pendingVoiceKey)
        assertEquals("1", state.episodeRange)
        state.selectVoice(voices.last())
        state.selectProvider(voices.last())
        assertEquals(DownloadPlanStep.Episodes, state.step)
        assertEquals(two.downloadProvider, state.selectedProvider)
        assertEquals(two.downloadPlanVoiceKey, state.selectedVoiceKey)
        assertEquals(PreferredQuality.P720, state.selectedQuality)
        assertEquals("", state.episodeRange)
    }

    @Test
    fun manualQualityNeverFallsBackWhenSourcesChangeOrOnlyAnUnknownMp4IsLeft() {
        val hls = video(2).copy(url = "https://example.test/2.M3U8?x=1")
        val source = downloadVoiceChoices(listOf(video(1), hls), null, emptySet()).single()
        assertTrue(source.hasQualityChoice)
        assertTrue(downloadVoiceChoices(listOf(hls.copy(url = "https://example.test/2.mpd")), null, emptySet()).single().hasQualityChoice)
        val fixed = downloadVoiceChoices(listOf(video(1)), null, emptySet()).single()
        assertFalse(fixed.hasQualityChoice)
        val state = DownloadPlanDialogMutableState(source, PreferredQuality.Auto)
        state.selectQuality(PreferredQuality.P720)
        state.selectEpisodes(setOf(1L))
        val options = downloadPlanQualityOptions(emptyMap(), fixed.key)
        assertTrue(options.isEmpty())
        assertEquals(PreferredQuality.P720, state.selectedQuality)
        assertFalse(state.selectedQuality in options)
        state.selectQuality(PreferredQuality.Auto)
        val selected = fixed.selectedVariants(state.grid(fixed).checked)
        val plan = DownloadPlanBuildRequest(7L, "Title", selected, state.selectedQuality, fixed.key, true).build().plan
        assertEquals(PreferredQuality.Auto, plan.items.single().preferredQuality)
    }
}
