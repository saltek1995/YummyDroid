package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.decodeAppJsonOrNull
import me.yummydroid.app.data.encodeAppJson

class ClientDownloadQueueTest {
    private val row = DownloadTaskUi(id = 1, animeId = 42, videoId = 7, title = "Title", episodeTitle = "1")

    @Test
    fun newAndResumedTasksShareRequestMetadataWithoutReplacingTransferState() {
        val request = DownloadTaskRequest(
            42, 7, "Title", "1", qualityTitle = "720p", preferredQualityName = PreferredQuality.P720.name,
            groupKey = "group", planId = "plan", batchKey = "batch", batchTotal = 6, batchCompleted = 2,
            isBatchSummary = true, episodeKey = "episode", voiceKey = "voice", playerId = 11, sourceKey = "source",
        )
        val created = request.createTask(1)
        assertEquals(request.identity, created.identity)
        assertEquals("720p", created.qualityTitle)
        assertEquals("batch", created.batchKey)
        assertEquals(6, created.batchTotal)
        assertEquals(2, created.batchCompleted)
        assertTrue(created.isBatchSummary)
        val partial = row.copy(progress = 0.5f, downloadedBytes = 17, state = DownloadTaskState.Paused)
        val resumed = partial.applyUpdate(request.metadataUpdate(), updatedAtMs = 99L)
        assertEquals(
            created.copy(
                progress = 0.5f, downloadedBytes = 17, state = DownloadTaskState.Paused,
                createdAtMs = partial.createdAtMs, updatedAtMs = 99L,
            ),
            resumed,
        )
        val legacy = request.copy(episodeKey = "", voiceKey = " ", playerId = null, sourceKey = "")
        assertEquals(created.identity, resumed.applyUpdate(legacy.metadataUpdate()).identity)
        assertEquals(legacy.identity, legacy.createTask(2).identity)
    }

    @Test
    fun retriesRequireTheOriginalVideoAndQualityEvenWithinOnePlanPosition() {
        val old = row.copy(planId = "plan", episodeKey = "index:1", voiceKey = "a", state = DownloadTaskState.Paused)
        val other = old.copy(id = 2, voiceKey = "b", state = DownloadTaskState.Running)
        val video = VideoVariant(
            id = 100, animeId = 42, player = "Mirror", dubbing = "A", episode = "1",
            url = "", index = 1, durationSeconds = null, views = 0,
        )
        val replacement = DownloadPlanMember("plan", DownloadPlanSlot("1", "a"), 2, 0)
            .request(video, PreferredQuality.P720, "Title", completed = 1)
        assertEquals(PreferredQuality.P720.name, replacement.identity.preferredQualityName)
        assertEquals(1, replacement.batchCompleted)
        val paused = replacement.createTask(5).copy(state = DownloadTaskState.Paused, episodeKey = "index:1")
        assertEquals(DownloadAdmission.Resume(paused, emptyList()), listOf(paused).admitDownload(replacement.identity, true))
        assertEquals(DownloadAdmission.New, listOf(paused).admitDownload(replacement.identity.copy(sourceKey = "other"), true))
        assertEquals(DownloadAdmission.New, listOf(paused).admitDownload(replacement.identity.copy(preferredQualityName = "P480"), true))
        assertEquals(paused.identity, paused.encodeAppJson().decodeAppJsonOrNull<DownloadTaskUi>()?.identity)
        assertEquals(
            DownloadAdmission.New,
            listOf(other, old).admitDownload(replacement.identity, resumeStopped = true),
        )
        assertEquals(
            DownloadAdmission.New,
            listOf(other, old).admitDownload(replacement.identity.copy(animeId = 43), resumeStopped = true),
        )
    }

    @Test
    fun pickerReservesOnlyUnfinishedEpisodesOfThisViewerAndDoesNotBlockTheSamePlanOnResume() {
        val entries = listOf(
            row.copy(planId = "resuming", state = DownloadTaskState.Paused),
            row.copy(videoId = 8, planId = "other", state = DownloadTaskState.Failed),
            row.copy(videoId = 9, state = DownloadTaskState.Running),
            row.copy(videoId = 10, state = DownloadTaskState.Cancelled),
            row.copy(videoId = 11, state = DownloadTaskState.Completed),
            row.copy(videoId = null, isBatchSummary = true),
            row.copy(animeId = 43, videoId = 12),
        )
        val snapshot = DownloadQueueSnapshot(entries, profileId = 5)
        assertEquals(setOf(7L, 8L, 9L), entries.queuedVideoIds(42))
        assertEquals(setOf(7L, 8L, 9L), snapshot.queuedVideoIds(42, 5))
        assertEquals(emptySet(), snapshot.queuedVideoIds(42, null))
        assertEquals(emptySet(), snapshot.queuedVideoIds(42, 6))
        assertEquals(setOf(12L), snapshot.copy(profileId = null).queuedVideoIds(43, null))
        assertEquals(setOf(8L, 9L), entries.queuedVideoIds(42, resumingPlanId = "resuming"))
    }

    @Test
    fun finishedRowsReleaseTheirSlotAndRetriesRespectActiveWriters() {
        for (state in DownloadTaskState.entries) {
            val entry = row.copy(state = state)
            val queued = listOf(entry)
            val decision = queued.admitDownload(row.identity, resumeStopped = true)
            when (state) {
                DownloadTaskState.Queued, DownloadTaskState.Running ->
                    assertEquals(DownloadAdmission.Keep(entry), decision)
                DownloadTaskState.Paused, DownloadTaskState.Interrupted, DownloadTaskState.Failed -> {
                    assertEquals(DownloadAdmission.Resume(entry, emptyList()), decision)
                    assertEquals(DownloadAdmission.Keep(entry), queued.admitDownload(row.identity, resumeStopped = false))
                }
                else -> assertEquals(DownloadAdmission.New, decision)
            }
        }
    }

    @Test
    fun standaloneRequestsKeepDifferentTitlesGroupsAndQualitiesIndependent() {
        val existing = listOf(row)
        for (request in listOf(
            row.identity.copy(animeId = 1),
            row.identity.copy(videoId = null),
            row.identity.copy(groupKey = "another"),
            row.identity.copy(preferredQualityName = PreferredQuality.P720.name),
            row.identity.copy(planId = "plan"),
        )) {
            assertEquals(DownloadAdmission.New, existing.admitDownload(request, resumeStopped = true))
        }
    }

    @Test
    fun aPlanNeverReclaimsAnotherVideoAndCannotStartASecondWriter() {
        val legacy = row.copy(planId = "p", state = DownloadTaskState.Interrupted)
        val same = legacy.copy(id = 2, episodeKey = "1", videoId = 8, groupKey = "new source")
        val unrelated = legacy.copy(id = 3, episodeKey = "2")
        val request = same.identity.copy(playerId = 12)
        val queue = listOf(legacy, unrelated, same)
        assertEquals(DownloadAdmission.Resume(same, emptyList()), queue.admitDownload(request, resumeStopped = true))
        assertEquals(DownloadAdmission.New, listOf(same.copy(playerId = 11)).admitDownload(request, true))
        assertEquals(DownloadAdmission.New, listOf(same.copy(videoId = 9)).admitDownload(request, true))
        val running = same.copy(state = DownloadTaskState.Running)
        assertEquals(
            DownloadAdmission.Keep(running),
            listOf(legacy, running).admitDownload(request, resumeStopped = true),
        )
    }

    @Test
    fun persistedRowsWithoutEpisodeKeysRemainResumableAndOnlyStoreTheirOriginalFields() {
        val saved = """[{"id":1,"animeId":42,"videoId":7,"title":"Title","episodeTitle":"1","state":"Interrupted"}]"""
        val entry = assertNotNull(saved.decodeAppJsonOrNull<List<DownloadTaskUi>>()).single()
        assertTrue(entry.canResume)
        assertEquals("", entry.episodeKey)
        val written = listOf(entry).encodeAppJson()
        assertTrue("\"state\":\"Interrupted\"" in written)
        assertFalse("\"identity\"" in written)
        assertFalse("\"queueState\"" in written)
        assertEquals(listOf(entry), written.decodeAppJsonOrNull<List<DownloadTaskUi>>())
    }
}
