package me.yummydroid.app.data

import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class AndroidMediaStorageEdgesTest {
    @get:Rule val folder = TemporaryFolder()

    private val stream = ResolvedVideoStream(
        "https://cdn.test/vod/playlist.m3u8", "application/x-mpegURL", emptyMap(), selectedVideoHeight = 720,
    )
    private val video = testVideo(11, player = "Source", dubbing = "Studio").copy(url = stream.url)
    private val requests = mutableListOf<String>()
    private val playlist = """
        #EXTM3U
        #EXTINF:2,
        a.ts
        #EXTINF:2,
        b.ts
        #EXT-X-ENDLIST
    """.trimIndent()
    private val client = interceptedTestClient { request ->
        val path = request.url.encodedPath
        requests += path
        when (path) {
            "/vod/playlist.m3u8" -> request.fixtureResponse(playlist, "application/x-mpegURL")
            "/vod/a.ts" -> request.fixtureResponse("first", "video/mp2t")
            "/vod/b.ts" -> request.fixtureResponse("second", "video/mp2t")
            else -> error("Unexpected HLS request")
        }
    }

    private fun transfer(
        storage: OfflineAnimeStorage,
        client: OkHttpClient = this.client,
        cancelled: () -> Boolean = { false },
        discard: Boolean = false,
        progress: (DownloadProgressInfo) -> Unit = {},
    ) = OfflineVideoTransfer(
        client, storage, video, stream, PreferredQuality.P720, progress, cancelled, { discard },
        NoOpDownloadBandwidthLimiter,
    )

    private suspend fun interruptAfterFirstPart(storage: OfflineAnimeStorage, discard: Boolean): File {
        var cancelled = false
        val attempt = transfer(storage, cancelled = { cancelled }, discard = discard) { cancelled = true }
        val error = assertFailsWith<IllegalStateException> { attempt.download() }
        assertEquals("Download cancelled", error.message)
        assertEquals(listOf("/vod/playlist.m3u8", "/vod/a.ts"), requests)
        requests.clear()
        val target = storage.targetFile(video, "ts", "720p")
        assertFalse(target.exists())
        return target.singleTrackPart(hls = true)
    }

    @Test
    fun pausedHlsResumesAtTheCommittedSegmentWithoutRepeatingIt() = runBlocking {
        val storage = OfflineAnimeStorage(folder.root)
        val part = interruptAfterFirstPart(storage, discard = false)
        assertEquals("first", part.readText())
        assertTrue(part.hlsStateFile().isFile)

        val target = transfer(OfflineAnimeStorage(folder.root)).download()
        assertEquals("firstsecond", target.readText())
        assertEquals(listOf("/vod/playlist.m3u8", "/vod/b.ts"), requests)
        assertFalse(part.exists())
        assertFalse(part.hlsStateFile().exists())
    }

    @Test
    fun explicitCancellationDiscardsBothThePartialFileAndItsCheckpoint() = runBlocking {
        val storage = OfflineAnimeStorage(folder.root)
        val part = interruptAfterFirstPart(storage, discard = true)
        assertFalse(part.exists())
        assertFalse(part.hlsStateFile().exists())

        assertEquals("firstsecond", transfer(storage).download().readText())
        assertEquals(listOf("/vod/playlist.m3u8", "/vod/a.ts", "/vod/b.ts"), requests)
    }

    @Test
    fun corruptJsonCheckpointRestartsWithoutAppendingToUnverifiedBytes() = runBlocking {
        val storage = OfflineAnimeStorage(folder.root)
        val part = interruptAfterFirstPart(storage, discard = false)
        part.hlsStateFile().writeText("""{"version":1,"completed":""")
        part.appendText("uncommitted")

        assertEquals("firstsecond", transfer(storage).download().readText())
        assertEquals(listOf("/vod/playlist.m3u8", "/vod/a.ts", "/vod/b.ts"), requests)
        assertFalse(part.hlsStateFile().exists())
    }

    @Test
    fun completeHlsTargetWinsOverStalePartialAndReportsItsOwnSize() = runBlocking {
        val storage = OfflineAnimeStorage(folder.root)
        val target = storage.targetFile(video, "ts", "720p").apply { writeText("already complete") }
        val part = target.singleTrackPart(hls = true).apply { writeText("stale") }
        part.hlsStateFile().writeText("old state")
        val reports = mutableListOf<DownloadProgressInfo>()

        assertEquals(target, transfer(storage) { reports += it }.download())
        assertEquals(listOf("/vod/playlist.m3u8"), requests)
        assertEquals("already complete", target.readText())
        assertEquals(target.length(), reports.single().downloadedBytes)
        assertEquals(target.length(), reports.single().totalBytes)
        assertEquals("720p", reports.single().qualityTitle)
        assertFalse(part.exists())
        assertFalse(part.hlsStateFile().exists())
    }

    @Test
    fun emptyCompletedPlaylistCannotCreateAnEpisodeTarget() = runBlocking {
        val storage = OfflineAnimeStorage(folder.root)
        val empty = interceptedTestClient { request ->
            request.fixtureResponse("#EXTM3U\n#EXT-X-ENDLIST", "application/x-mpegURL")
        }
        val failure = assertFailsWith<IOException> { transfer(storage, empty).download() }
        assertEquals("HLS playlist does not contain segments to download", failure.message)
        assertTrue(folder.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun onlyResolvedSubtitleTracksAddTheirSourceToExistingAttribution() {
        val previous = stream.copy(sourceSubtitleSourceKeys = setOf("earlier"), hasEmbeddedSubtitles = true)
        assertSame(previous, previous.withSourceSubtitleVideo(video))
        val resolved = previous.copy(subtitles = listOf(ResolvedSubtitleTrack("https://cdn.test/subs.vtt")))
        val attributed = resolved.withSourceSubtitleVideo(video)

        assertEquals(setOf("earlier", video.matchingSourceKey), attributed.sourceSubtitleSourceKeys)
        assertEquals(resolved.subtitles, attributed.subtitles)
        assertEquals(attributed, attributed.withSourceSubtitleVideo(video))
    }

    @Test
    fun contentRangeTotalAcceptsLargeFilesAndKeepsUnknownOrInvalidSizesUnset() {
        assertEquals(5_000_000_000L, "bytes 0-1023/5000000000".parseContentRangeTotal())
        for (header in listOf("bytes 0-1023/*", "bytes 0-1023", "bytes 0-1023/", "bytes 0-1023/bad")) {
            assertNull(header.parseContentRangeTotal(), header)
        }
    }

    @Test
    fun deletingOneQualityReopensTheOtherWithItsOriginalBytesAndTitle() {
        val storage = OfflineAnimeStorage(folder.root)
        val registry = OfflineDownloadRegistry(folder.root)
        fun record(quality: String, payload: String): File {
            val file = storage.targetFile(video, "mp4", quality).apply { writeText(payload) }
            registry.upsert(video, OfflineVideoFile(file.toURI().toString(), "video/mp4", file.length(), quality))
            return file
        }
        val low = record("480p", "lower")
        val high = record("720p", "higher quality")
        storage.saveAnime(cacheAnimeDetails(video.animeId, 1), listOf(video))
        val selected = assertNotNull(storage.read(video.animeId)).videos.single()
        assertEquals(high.toURI().toString(), selected.localPlaybackUrl)
        storage.deleteVideo(video.animeId, video.id, selected.localPlaybackUrl)

        val reopened = OfflineAnimeStorage(folder.root)
        assertFalse(high.exists())
        assertEquals("lower", low.readText())
        assertEquals(setOf(video.animeId), reopened.readAnimeIds())
        val remaining = assertNotNull(reopened.read(video.animeId)).videos.single()
        assertEquals(low.toURI().toString(), remaining.localPlaybackUrl)
        assertEquals(low.length(), remaining.localBytes)
        assertEquals("480p", remaining.offlineFiles.single().qualityTitle)

        reopened.deleteVideo(video.animeId, video.id, remaining.localPlaybackUrl)
        assertTrue(storage.readAnimeIds().isEmpty())
        assertFalse(low.exists())
    }

    @Test
    fun incompleteEpisodesAndNonlocalRecordsCannotAdvertiseOfflinePlayback() {
        val storage = OfflineAnimeStorage(folder.root)
        val details = cacheAnimeDetails(video.animeId, 1)
        val empty = storage.targetFile(video, "mp4", "720p").apply { writeBytes(byteArrayOf()) }
        assertFailsWith<IOException> {
            storage.markVideoDownloaded(details, listOf(video), video, empty, "video/mp4")
        }
        assertEquals(0L, storage.changes.value)
        val stale = OfflineVideoFile("https://cdn.test/other.mp4", "video/mp4", 256L, "720p")
        OfflineDownloadRegistry(folder.root).upsert(video, stale)
        storage.saveAnime(details, listOf(video))
        assertTrue(storage.readAnimeIds().isEmpty())
        assertNull(storage.read(video.animeId))

        val staleVideo = video.copy(localPlaybackUrl = stale.playbackUrl, localBytes = stale.bytes)
        val refreshed = staleVideo.withMergedOfflineFiles(listOf(stale), "preview")
        assertFalse(refreshed.isOfflineAvailable)
        assertEquals(0L, refreshed.localBytes)
        assertEquals(video.url, refreshed.url)
    }

    @Test
    fun unlabelledEpisodesUseTheirIndexThenTheirIdWithoutCollidingWithLegacyQualityNames() {
        val storage = OfflineAnimeStorage(folder.root)
        val indexed = video.copy(episode = " ", index = 3)
        val unnumbered = indexed.copy(index = 0)
        assertEquals("3", storage.targetFile(indexed).parentFile?.name)
        assertEquals("video_11", storage.targetFile(unnumbered).parentFile?.name)
        assertEquals("Auto", folder.newFile("legacy.mp4").downloadQualityTitle())
    }

    @Test
    fun expiredScheduleIsRemovedFromDiskAndCanBeRefilled() {
        val language = ContentLanguage.Russian
        val name = animeContentCacheName("schedule", language.apiCode)
        val disk = folder.newFile("$name.json")
        disk.writeText("""{"savedAtMs":1,"value":[]}""")
        val cache = AnimeContentCacheStorage(folder.root, CacheDiskWriter { write -> write() })

        assertNull(cache.readSchedule(language))
        assertFalse(disk.exists())
        cache.saveSchedule(language, emptyList())
        assertEquals(emptyList(), cache.readSchedule(language))
        assertTrue(disk.isFile)
    }

    @Test
    fun invalidHistoryPreferenceDisablesSyncUntilTheViewerChoosesAgain() {
        val prefs = InMemoryPlaybackPreferences()
        prefs.edit().putString("viewer_7_site_history", "unknown").apply()
        val strict = object : SharedPreferences by prefs {
            override fun getBoolean(key: String, defValue: Boolean): Boolean {
                if (prefs.getAll()[key] is String) throw ClassCastException("Expected boolean")
                return prefs.getBoolean(key, defValue)
            }
        }
        val storage = PlaybackProgressStorage(strict)
        storage.switchProfile(7)
        assertEquals(SiteHistoryMode.Disabled, storage.historyMode(7))
        assertEquals(SiteHistoryMode.Receive, storage.historyMode(8))
        assertTrue(storage.setHistoryMode(storage.viewer, SiteHistoryMode.Synchronize))
        assertEquals(SiteHistoryMode.Synchronize, storage.historyMode(7))
    }

    @Test
    fun acknowledgingTheLatestPositionClearsOnlyItsPendingChange() {
        val prefs = InMemoryPlaybackPreferences()
        val storage = PlaybackProgressStorage(prefs).apply { switchProfile(7) }
        val progress = PlaybackProgress(
            animeId = video.animeId, videoId = video.id, animeTitle = "Saved", posterUrl = "",
            groupKey = video.groupKey, episode = video.episode, positionMs = 100L, durationMs = 2_000L,
            updatedAtMs = 1_000L,
        )
        storage.save(progress)
        val older = storage.pendingChanges(7).single()
        val newer = progress.copy(positionMs = 1_500L, updatedAtMs = 2_000L)
        storage.save(newer)
        assertFalse(storage.updatePending(older))
        val latest = storage.pendingChanges(7).single()
        assertEquals(newer, latest.progress)
        assertTrue(storage.updatePending(latest))

        val reopened = PlaybackProgressStorage(prefs).apply { switchProfile(7) }
        assertTrue(reopened.pendingChanges(7).isEmpty())
        assertEquals(newer, reopened.read(video.animeId))
    }
}
