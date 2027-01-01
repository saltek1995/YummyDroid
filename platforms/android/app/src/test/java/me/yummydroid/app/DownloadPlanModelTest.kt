package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import java.io.IOException
import java.nio.file.Files
import me.yummydroid.app.data.PreferredQuality
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.OfflineTitleUnavailableException
import me.yummydroid.app.data.matchingEpisodeKey

class DownloadPlanModelTest {
    @Test
    fun episodeDeletionReadsOnlyTheRequestedTitleAndIncludesItsOtherVoices() = runBlocking {
        val selected = planEpisode(10)
        val reads = mutableListOf<Long>()
        val removal = downloadRemovalTarget(selected.animeId, selected.id) { id ->
            reads += id
            listOf(selected, planEpisode(11, dubbing = "Voice B"), planEpisode(12, episode = "2"))
        }
        assertEquals(listOf(selected.animeId), reads)
        assertEquals(DownloadRemoval(selected.animeId, setOf(10L, 11L), setOf(selected.matchingEpisodeKey)), removal)
    }

    @Test
    fun missingOfflineTitleStillAllowsCancellingAQueuedEpisode() = runBlocking {
        val queued = downloadRemovalTarget(1, 10) { throw OfflineTitleUnavailableException() }
        assertEquals(DownloadRemoval(1, setOf(10L)), queued)
        assertEquals(DownloadRemoval(1), downloadRemovalTarget(1, null) { error("Unexpected title lookup") })
    }

    @Test
    fun cancellingAPausedChildBeforeTheQueueWriteCannotResurrectItOnImmediateRetry() {
        val directory = Files.createTempDirectory("download-plan-cancel").toFile()
        try {
            val storage = DownloadPlanStorage(directory)
            val first = DownloadPlanItem("1", "1", 10L, "a", "A", "A")
            val second = first.copy(videoId = 20, voiceKey = "b", voiceTitle = "B")
            val selected = plan(PreferredQuality.Auto.name).copy(items = listOf(first, second))
            storage.save(selected)
            val writes = mutableListOf<() -> Unit>()
            val persistence = DownloadQueuePersistence(schedule = { _, write -> writes += write }, write = {})
            val queue = DownloadCenterController(
                onPlanCancellation = { persistence.persistCancellation(storage, it) },
            )
            val request = DownloadTaskRequest(
                1L, first.videoId, "Anime", "1", planId = selected.id, batchKey = selected.id, episodeKey = "1", voiceKey = "a",
            )
            val child = queue.addTask(request)
            queue.requestPause(child)
            queue.requestCancel(child)
            val immediate = storage.reconcile(selected.id, queue.state.value.tasks)!!
            assertEquals(listOf(second), immediate.items)
            assertEquals(setOf(first.slot), immediate.results.cancelled)
            writes.single()()
            assertEquals(immediate, storage.read(selected.id))

            val summary = queue.addTask(request.copy(videoId = null, isBatchSummary = true, episodeKey = "", voiceKey = ""))
            queue.requestPause(summary)
            queue.requestCancel(summary)
            writes.last()()
            assertNull(storage.read(selected.id))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun checkpointReportsAMissingVideoWithoutReplacingItOrLosingTheOriginalTotal() {
        val directory = Files.createTempDirectory("download-plan-retry").toFile()
        try {
            val storage = DownloadPlanStorage(directory)
            val first = DownloadPlanItem("index:1", "1", 10L, "a", "A", "A")
            val second = DownloadPlanItem("1", "1", 20L, "anilibria", "AniLibria", "CVH|AniLibria", "P720")
            val selected = plan(PreferredQuality.P720.name).copy(items = listOf(first, second))
            storage.save(selected)
            storage.record(selected.id, first.slot, DownloadTaskState.Completed)
            storage.record(selected.id, first.slot, DownloadTaskState.Cancelled)
            storage.record(selected.id, second.slot, DownloadTaskState.Paused)
            val restored = DownloadPlanStorage(directory).read(selected.id)!!
            assertEquals(listOf(second), restored.items)
            val video = downloadPlanTestVideo(20, "CVH", "AniLibria", "1", 720).copy(animeId = selected.animeId)
            val missing = restored.resolveExecution(listOf(video.copy(id = 30)))
            assertEquals(emptyList(), missing.targets)
            assertEquals(listOf(second), missing.unavailable)
            assertEquals(1, missing.start().status.value.failed)
            val resolved = restored.resolveExecution(listOf(video))
            assertEquals(20L, resolved.targets.single().video.id)
            val progress = resolved.start()
            assertEquals(2, progress.total)
            assertEquals(1, progress.status.value.completed)
            assertEquals(0, progress.status.value.cancelled)
            assertEquals(2, progress.entry(0).record(DownloadTaskState.Completed).completed)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun summarySubtitleIncludesVoiceSourceAndQualityWithoutRepeatingEveryEpisode() {
        val item = DownloadPlanItem("1", "Episode 1", 10L, "voice", "AnimeVost", "Player Kodik|AnimeVost")
        val selected = plan(PreferredQuality.P720.name).copy(items = listOf(item, item.copy(videoId = 20, episodeKey = "2")))
        assertEquals("AnimeVost \u2022 Kodik \u2022 720p", selected.downloadTaskSubtitle())
        assertEquals("720p", selected.copy(items = emptyList()).downloadTaskSubtitle())
    }

    @Test
    fun unavailablePlanEpisodesRemainFailuresInsteadOfDisappearingAsAlreadyDownloaded() {
        val first = DownloadPlanItem("1", "Episode 1", 10L, "anilibria", "AniLibria", "CVH|AniLibria", "P720")
        val second = first.copy(episodeKey = "2", videoId = 20L)
        val selected = plan(PreferredQuality.P720.name).copy(items = listOf(first, second))
        val video = downloadPlanTestVideo(10L, "CVH", "AniLibria", "1", 720).copy(animeId = selected.animeId)

        val partial = selected.resolveExecution(listOf(video))
        assertEquals(2, partial.total)
        assertEquals(listOf(10L), partial.targets.map { it.video.id })
        assertEquals(listOf(second), partial.unavailable)
        assertEquals(2, selected.resolveExecution(emptyList()).unavailable.size)
    }

    @Test
    fun missingPlanDirectoryIsEmptyButAnUnreadableDirectoryCannotReportSuccess() {
        val root = Files.createTempDirectory("download-plan-maintenance").toFile()
        try {
            val directory = root.resolve("plans")
            val storage = DownloadPlanStorage(directory)
            val target = DownloadRemoval(1L)
            assertEquals(emptySet(), storage.removeTargets(target))
            storage.clear()

            directory.writeText("unexpected content")
            assertFailsWith<IOException> { storage.removeTargets(target) }
            assertFailsWith<IOException> { storage.clear() }
            assertEquals("unexpected content", directory.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun removingSeveralEpisodesPreservesCompletedResultsUntilTheSummaryCommits() {
        val directory = Files.createTempDirectory("download-checkpoints").toFile()
        try {
            val storage = DownloadPlanStorage(directory)
            val items = (1L..500L).map { DownloadPlanItem(it.toString(), "Episode $it", it, "voice", "Voice", "group") }
            val batch = plan(PreferredQuality.P720.name).copy(items = items)
            storage.save(batch)
            storage.record(batch.id, items.first().slot, DownloadTaskState.Completed)
            val removal = DownloadRemoval(batch.animeId, (2L..498L).toSet(), setOf("499"))
            assertEquals(emptySet(), storage.removeTargets(removal))
            val saved = checkNotNull(storage.read(batch.id))
            assertEquals(listOf(items.last()), saved.items)
            assertEquals(setOf(items.first().slot), saved.results.completed)
            assertEquals(items.subList(1, 499).map { it.slot }.toSet(), saved.results.cancelled)
            val completed = storage.record(batch.id, items.last().slot, DownloadTaskState.Completed)
            assertEquals(emptySet(), storage.removeTargets(removal))
            assertEquals(completed, storage.read(batch.id))
            assertEquals(setOf(batch.id), storage.removeTargets(DownloadRemoval(batch.animeId)))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun removingAnEpisodeUpdatesPersistedPlansAndLeavesOtherAnimeIntact() {
        val directory = Files.createTempDirectory("download-plans").toFile()
        try {
            val storage = DownloadPlanStorage(directory)
            val first = DownloadPlanItem("1", "Episode 1", 10L, "voice", "Voice", "group")
            val second = first.copy(episodeKey = "2", episodeTitle = "Episode 2", videoId = 20L)
            val selected = plan(PreferredQuality.P720.name).copy(items = listOf(first, second))
            val other = selected.copy(id = "other", animeId = 2L)
            storage.save(selected)
            storage.save(other)

            assertEquals(emptySet(), storage.removeTargets(DownloadRemoval(1L, setOf(10L))))
            assertEquals(listOf(second), DownloadPlanStorage(directory).read(selected.id)?.items)
            assertEquals(other, storage.read(other.id))

            storage.record(other.id, first.slot, DownloadTaskState.Completed)
            assertEquals(listOf(second), DownloadPlanStorage(directory).read(other.id)?.items)

            assertEquals(setOf(selected.id), storage.removeTargets(DownloadRemoval(1L)))
            assertNull(storage.read(selected.id))
            assertEquals(listOf(second), storage.read(other.id)?.items)
            storage.record(other.id, second.slot, DownloadTaskState.Cancelled)
            assertEquals(emptyList(), DownloadPlanStorage(directory).read(other.id)?.items)
            val status = DownloadPlanStorage(directory).read(other.id)!!.pendingProgress().status.value
            assertEquals(2, status.total)
            assertEquals(1, status.completed)
            assertEquals(1, status.cancelled)
            assertEquals(DownloadTaskState.Completed, status.state)
            storage.clear()
            assertNull(storage.read(other.id))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun explicitQualitiesAreValidatedDeduplicatedAndSorted() {
        val plan = plan(
            preferredQualityName = PreferredQuality.P480.name,
            qualityNames = listOf("invalid", PreferredQuality.P720.name, PreferredQuality.P1080.name, PreferredQuality.P720.name),
        )

        assertEquals(listOf(PreferredQuality.P1080, PreferredQuality.P720), plan.acceptableQualities)
        assertEquals(PreferredQuality.P1080, plan.preferredQuality)
        assertEquals("1080p, 720p", plan.qualityTitle)
    }

    @Test
    fun legacyPreferredQualityIsUsedWhenExplicitListIsEmpty() {
        val plan = plan(preferredQualityName = PreferredQuality.P480.name)

        assertEquals(listOf(PreferredQuality.P480), plan.acceptableQualities)
        assertEquals(PreferredQuality.P480, plan.preferredQuality)
        assertEquals("480p", plan.qualityTitle)
    }

    @Test
    fun invalidLegacySummaryQualityStillHasADisplayLabel() {
        val plan = plan(preferredQualityName = "invalid")

        assertEquals(listOf(PreferredQuality.Auto), plan.acceptableQualities)
        assertEquals(PreferredQuality.Auto, plan.preferredQuality)
        assertEquals("Auto", plan.qualityTitle)
    }

    private fun plan(
        preferredQualityName: String,
        qualityNames: List<String> = emptyList(),
    ) = DownloadPlan(
        id = "plan",
        animeId = 1,
        animeTitle = "Anime",
        preferredQualityName = preferredQualityName,
        qualityNames = qualityNames,
        onlyMissing = false,
        items = emptyList(),
        createdAtMs = 1,
    )
}
