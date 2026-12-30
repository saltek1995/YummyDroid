package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.downloadSourceKey

class DownloadSelectionPlanTest {
    private val first = VideoVariant(
        id = 1, animeId = 42, player = "CVH", playerId = 11, dubbing = "Studio", episode = "1",
        url = "", index = 1, durationSeconds = null, views = 0,
    )

    @Test
    fun legacyBatchStaysWithTheExactGroupAndUsesNumericEpisodeOrder() {
        val preferred = first.copy(id = 2, player = "Kodik", episode = "01.0")
        val tenth = first.copy(id = 10, episode = "10")
        val second = first.copy(id = 3, episode = "2")
        val other = first.copy(id = 4, episode = "3", dubbing = "Other")
        val videos = listOf(tenth, other, first, second, preferred)
        assertEquals(listOf(preferred), videos.selectDownloadAllTargets(preferred.groupKey))
        assertEquals(listOf(first, second, tenth), videos.selectDownloadAllTargets(first.groupKey))
        assertEquals(emptyList(), videos.selectDownloadAllTargets("missing"))
    }

    @Test
    fun ticketsRespectSavedAlternativesAcrossPlayersAndRejectConflictingIds() {
        val alternate = first.copy(id = 2, episode = "")
        val other = first.copy(id = 3, playerId = 12)
        val conflict = first.copy(id = 4, episode = "2")
        val groups = listOf(first, alternate, other, conflict, conflict.copy(episode = "3"))
            .downloadTicketGroups(setOf(alternate.id), compareBy { it.id })
        assertEquals(listOf(alternate), groups.first().episodes)
        assertEquals(emptyList(), groups.first().available)
        assertEquals(1, groups.size)
        assertEquals(listOf(alternate), groups.single().episodes)
    }

    @Test
    fun restoredIndexIsScopedToTheTitleAndVoiceAndSkipsOccupiedAlternatives() {
        val requested = first.copy(episode = "", url = "https://example.test/1.mp4")
        val alternative = first.copy(id = 2L, player = "Kodik", url = "https://example.test/2.mp4")
        val wrongTitle = requested.copy(animeId = 99L)
        val wrongVoice = alternative.copy(id = 3L, dubbing = "Another")
        val legacy = DownloadPlanItem("index:1", "1", 1L, requested.downloadPlanVoiceKey, "Studio", requested.groupKey)
        val plan = DownloadPlan("plan", 42L, "Title", onlyMissing = true, items = listOf(legacy, legacy.copy(episodeKey = "1")))
        val unrelated = listOf(wrongTitle, wrongVoice, requested.copy(id = 4L, index = 2))
        assertEquals(listOf(legacy), plan.resolveExecution(unrelated).unavailable)
        val catalog = unrelated + alternative
        assertEquals(listOf(legacy), plan.resolveExecution(catalog, setOf(3L)).unavailable)
        assertEquals(requested, plan.resolveExecution(catalog + requested, setOf(2L)).targets.single().video)
        assertEquals(requested, plan.resolveExecution(catalog + requested).targets.single().video)
    }

    @Test
    fun downloadCoverageKeepsDistinctNumbersForAvailableSavedAndScheduledEpisodes() {
        val saved = first.copy(
            id = 4, episode = "4",
            localFiles = listOf(OfflineVideoFile("file:///4.mp4", bytes = 1, qualityTitle = "720p")),
        )
        val videos = listOf(
            saved, first.copy(id = 3, episode = "3"), first.copy(id = 6, episode = "6"),
            saved.copy(id = 40, player = "Kodik", episode = "04.0"), first.copy(id = 2, episode = "2"),
        )
        val qualities = listOf(PreferredQuality.P720)
        val voice = buildDownloadVoiceCoverages(videos, qualities).single()
        assertEquals(4, voice.episodeCount)
        assertEquals("2-4, 6", voice.episodeCoverage.ranges)
        assertEquals(1, voice.downloadedCount)
        assertEquals("4", voice.downloadedCoverage.ranges)
        assertEquals(listOf(2..4, 6..6), voice.availableEpisodeRanges)

        val result = buildDownloadPlan(
            42, "Title", videos, qualities, setOf(voice.voiceKey), listOf(voice.voiceKey), onlyMissing = true,
        ) { _, _ -> true }
        assertEquals("2-4, 6", result.totalCoverage.ranges)
        assertEquals("2-3, 6", result.scheduledCoverage.ranges)
        assertEquals("4", result.downloadedCoverage.ranges)
        assertEquals(result.scheduledCount, result.scheduledCoverage.count)
        assertEquals(listOf(2L, 3L, 6L), result.plan.items.map { it.videoId })
    }

    @Test
    fun yummyDoesNotAppearInTicketsOrReplaceAnExplicitSourceWhenBuildingAPlan() {
        val yummy = first.copy(id = 3, player = "Yummy", playerId = 44, url = "https://cdn.test/film.mp4")
        val videos = listOf(yummy, first)
        val voice = yummy.downloadPlanVoiceKey
        val group = videos.downloadTicketGroups(emptySet(), compareBy { it.id }, yummy.groupKey).single()
        assertEquals(listOf(first), group.variants)
        assertEquals(emptyList(), videos.selectDownloadAllTargets(yummy.groupKey))
        fun plan(source: VideoVariant) = buildDownloadPlan(
            42, "Title", videos, listOf(PreferredQuality.P720), setOf(voice), listOf(voice), onlyMissing = true,
            selectedSourcesByVoice = mapOf(voice to setOf(source.downloadSourceKey)),
        ) { _, _ -> true }
        assertEquals(0, plan(yummy).scheduledCount)
        val item = plan(first).plan.items.single()
        assertEquals(first.id, item.videoId)
        val restored = item.copy(videoId = yummy.id, playerId = yummy.playerId, groupKey = yummy.groupKey,
            sourceKeys = setOf(yummy.downloadSourceKey))
        assertEquals(emptyList(), restored.sourceCandidates(videos))
    }

    @Test
    fun planNeverChangesTheSelectedProviderWhenCapabilitiesChange() {
        val alternate = first.copy(id = 2, player = "Kodik")
        val voice = first.downloadPlanVoiceKey
        val videos = listOf(first, alternate)
        fun plan(source: VideoVariant) = buildDownloadPlan(
            42, "Title", videos, listOf(PreferredQuality.P720), setOf(voice), listOf(voice), onlyMissing = true,
            selectedSourcesByVoice = mapOf(voice to setOf(source.downloadSourceKey)),
        ) { video, quality -> video.id == alternate.id && quality == PreferredQuality.P720 }
        assertEquals(0, plan(first).scheduledCount)
        val result = plan(alternate)
        assertEquals(alternate.id, result.plan.items.single().videoId)
        val resumed = result.plan.resolveExecution(videos) { video, _ -> video.id == first.id }
        assertEquals(result.plan.items, resumed.unavailable)
        val item = result.plan.items.single()
        for (invalid in listOf(
            alternate.copy(id = 3), alternate.copy(playerId = 12), alternate.copy(player = "Other"),
            alternate.copy(episode = "2"), alternate.copy(dubbing = "Other"), alternate.copy(animeId = 77),
        )) {
            assertEquals(emptyList(), item.sourceCandidates(listOf(invalid)))
        }
        assertEquals(null, item.copy(qualityName = "Bad").resolveVideo(videos) { _, _ -> true })
        assertEquals(null, item.copy(qualityName = "Auto").resolveVideo(videos) { _, _ -> true })
        assertEquals(result.plan.items, result.plan.resolveExecution(videos) { _, _ -> false }.unavailable)
    }
}
