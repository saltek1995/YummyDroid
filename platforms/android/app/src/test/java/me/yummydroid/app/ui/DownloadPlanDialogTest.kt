package me.yummydroid.app.ui

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.downloadPlanTestVideo
import me.yummydroid.app.preferredQuality
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.PreferredQuality

class DownloadPlanDialogTest {
    @Test
    fun planActionsFitThePanelAndWrapBeforeLabelsAreClipped() {
        assertEquals(3, downloadPlanActionColumns(300.dp, 1f))
        assertEquals(2, downloadPlanActionColumns(268.dp, 1f))
        assertEquals(2, downloadPlanActionColumns(300.dp, 1.5f))
        assertEquals(1, downloadPlanActionColumns(240.dp, 1.5f))
        assertEquals(3, downloadPlanActionColumns(640.dp, 2f))
    }

    @Test
    fun voiceMenuKeepsRangesAndEpisodePicksUntilADifferentVoiceIsChosen() {
        val first = downloadPlanTestVideo(1, "CVH", "Voice A", "0", 720)
        val second = first.copy(id = 2L, episode = "2")
        val film = first.copy(id = 3L, player = "Kodik", dubbing = "Voice B")
        val choices = downloadVoiceChoices(listOf(first, second, film), first.groupKey, emptySet())
        val state = DownloadPlanDialogMutableState(choices.first(), PreferredQuality.Auto)
        assertEquals(DownloadPlanStep.Episodes, state.step)
        assertTrue(state.grid(choices.first()).checked.isEmpty())
        state.enterRange("0, 2")
        state.step = DownloadPlanStep.Voice
        state.selectVoice(choices.first())
        assertEquals(DownloadPlanStep.Episodes, state.step)
        assertEquals("0, 2", state.episodeRange)
        assertEquals(setOf(1L, 2L), state.grid(choices.first()).checked)
        state.step = DownloadPlanStep.Quality
        state.selectQuality(PreferredQuality.P720)
        assertEquals(DownloadPlanStep.Episodes, state.step)
        assertEquals("0, 2", state.episodeRange)
        state.selectEpisodes(setOf(2L))
        assertEquals("", state.episodeRange)
        state.selectVoice(choices.first())
        assertEquals(setOf(2L), state.grid(choices.first()).checked)
        state.selectVoice(choices.last())
        assertEquals(DownloadPlanStep.Source, state.step)
        assertEquals(setOf(2L), state.grid(choices.first()).checked)
        state.selectProvider(choices.last())
        assertEquals(film.downloadPlanVoiceKey, state.selectedVoiceKey)
        assertEquals(setOf(3L), state.grid(choices.last()).checked)
    }

    @Test
    fun invalidRangeAndQueueChangesCannotSubmitAPreviousSelection() {
        val first = downloadPlanTestVideo(1, "CVH", "Voice A", "0", 720)
        val videos = listOf(first, first.copy(id = 2, episode = "1"))
        val source = downloadVoiceChoices(videos, first.groupKey, emptySet()).single()
        val state = DownloadPlanDialogMutableState(source, PreferredQuality.P720)
        state.selectEpisodes(source.available)
        state.enterRange("0-")
        assertTrue(state.grid(source).invalidRange)
        assertTrue(state.grid(source).checked.isEmpty())
        state.enterRange("0-1")
        val updated = downloadVoiceChoices(videos, first.groupKey, emptySet(), setOf(first.id)).single()
        assertFalse(state.grid(updated).invalidRange)
        val variants = updated.selectedVariants(state.grid(updated).checked)
        val result = DownloadPlanBuildRequest(
            first.animeId, "Anime", variants, state.selectedQuality, updated.key, state.onlyMissing,
        ).build()
        assertEquals(2L, result.plan.items.single().videoId)
        assertEquals(PreferredQuality.P720, result.plan.items.single().preferredQuality)
        assertTrue(result.plan.onlyMissing)
    }

    @Test
    fun qualityOptionsOnlyOfferConcreteHeightsFromOneVoice() {
        val options = downloadPlanQualityOptions(
            resolvedQualitiesByVoice = mapOf(
                "first" to listOf(PreferredQuality.P720, PreferredQuality.Auto, PreferredQuality.P1080, PreferredQuality.P720),
                "ignored" to listOf(PreferredQuality.P480),
            ),
            selectedVoice = "first",
        )
        assertEquals(listOf(PreferredQuality.P1080, PreferredQuality.P720), options)
        assertEquals(emptyList(), downloadPlanQualityOptions(emptyMap(), "first"))
    }
}
