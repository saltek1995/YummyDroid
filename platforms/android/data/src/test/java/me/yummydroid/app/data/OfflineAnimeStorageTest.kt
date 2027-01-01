package me.yummydroid.app.data

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import java.io.IOException

class OfflineAnimeStorageTest {
    private lateinit var rootDir: File

    @BeforeTest
    fun setUp() {
        rootDir = Files.createTempDirectory("offline-anime-storage").toFile()
    }

    @AfterTest
    fun tearDown() {
        rootDir.deleteRecursively()
    }

    @Test
    fun storageRevisionsReachOtherInstancesAndLateCollectorsAfterRapidChanges() = runBlocking {
        val reader = OfflineAnimeStorage(rootDir)
        val writer = OfflineAnimeStorage(File(rootDir, "."))
        assertEquals(0L, reader.changes.value)
        writer.deleteAnime(10)
        writer.deleteVideo(10, 20)
        writer.clearOfflineCache()
        assertEquals(3L, reader.changes.first())
        assertEquals(reader.changes.value, writer.changes.value)
        val otherRoot = File(rootDir, "other").apply { mkdirs() }
        assertEquals(0L, OfflineAnimeStorage(otherRoot).changes.value)
    }

    @Test
    fun publishingCompletedMediaKeepsThePreviousFileWhenReplacementFails() {
        val target = File(rootDir, "episode.mp4").apply { writeText("previous complete media") }
        val missing = File(rootDir, "missing.part")
        assertFailsWith<IOException> { missing.moveCompleteTo(target) }
        assertEquals("previous complete media", target.readText())
        val replacement = File(rootDir, "episode.part").apply { writeText("replacement complete media") }
        replacement.moveCompleteTo(target)
        assertEquals("replacement complete media", target.readText())
        assertFalse(replacement.exists())
    }

    @Test
    fun completedArtifactSurvivesReadsUntilItsWriterRegistersIt() = runBlocking {
        val video = video()
        val target = video.offlineTargetFile(rootDir, "mp4", "720p")
        OfflineStorageAccess.withDownload(File(rootDir, video.animeId.toString())) {
            RandomAccessFile(target, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES + 1024L) }

            assertTrue(OfflineDownloadRegistry(rootDir).completedFilesBySlot(video.animeId).isEmpty())
            assertTrue(target.exists())
            OfflineDownloadRegistry(rootDir).upsert(
                video,
                OfflineVideoFile(target.toURI().toString(), "video/mp4", target.length(), "720p"),
            )
        }

        assertEquals(1, OfflineDownloadRegistry(rootDir).completedFilesBySlot(video.animeId).size)
        assertTrue(target.exists())
    }

    @Test
    fun independentRegistryInstancesDoNotLoseConcurrentEpisodeRegistrations() {
        val executor = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val work = (1..32).map { episode ->
                executor.submit {
                    val video = video().copy(id = episode.toLong(), episode = episode.toString())
                    val target = video.offlineTargetFile(rootDir, "mp4", "720p")
                    RandomAccessFile(target, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES + 1024L) }
                    start.await()
                    OfflineDownloadRegistry(rootDir).upsert(
                        video,
                        OfflineVideoFile(target.toURI().toString(), "video/mp4", target.length(), "720p"),
                    )
                }
            }
            start.countDown()
            work.forEach { it.get() }

            assertEquals(32, OfflineDownloadRegistry(rootDir).completedFilesBySlot(1L).size)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun readersAlwaysSeeOneCompleteJsonVersionWhileCacheIsReplaced() {
        val file = File(rootDir, "cache.json")
        val first = "a".repeat(64_000)
        val second = "b".repeat(64_000)
        file.writeJson(first)
        val executor = Executors.newSingleThreadExecutor()
        val reading = CountDownLatch(1)
        val done = AtomicBoolean(false)
        val reader = executor.submit {
            reading.countDown()
            do {
                val snapshot = file.readJsonOrNull<String>()
                assertTrue(snapshot == first || snapshot == second)
            } while (!done.get())
        }
        try {
            reading.await()
            repeat(60) { index ->
                val next = if (index % 2 == 0) second else first
                file.writeJson(next)
                assertEquals(next, file.readJsonOrNull<String>())
            }
        } finally {
            done.set(true)
            executor.shutdown()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
        reader.get(5, TimeUnit.SECONDS)
        assertEquals(listOf("cache.json"), rootDir.listFiles().orEmpty().map { it.name })
    }

    @Test
    fun registryRestoresAndRemovesCompletedDownload() {
        val video = video()
        val target = video.offlineTargetFile(rootDir, extension = ".mp4", qualityTitle = "1080p")
        RandomAccessFile(target, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES + 1024L) }
        val offlineFile = OfflineVideoFile(
            playbackUrl = target.toURI().toString(),
            mimeType = "video/mp4",
            bytes = 1L,
            qualityTitle = "1080p",
            voiceTitle = "Main Voice",
            player = video.player,
        )

        OfflineDownloadRegistry(rootDir).upsert(video, offlineFile)
        val restored = OfflineDownloadRegistry(rootDir)
            .completedFilesBySlot(video.animeId)[video.downloadRecordSlotKey()]
            .orEmpty()

        assertEquals(1, restored.size)
        assertEquals(target.length(), restored.single().bytes)
        assertEquals("1080p", target.downloadQualityTitle())

        OfflineDownloadRegistry(rootDir).remove(video.animeId, video.id, playbackUrl = null)

        assertFalse(target.exists())
        assertTrue(OfflineDownloadRegistry(rootDir).completedFilesBySlot(video.animeId).isEmpty())
    }

    @Test
    fun cleanupKeepsFreshPartialFileAndRemovesStaleOne() {
        val partial = video().offlineTargetFile(rootDir, "part", "720p")
        partial.writeText("partial")
        val registry = OfflineDownloadRegistry(rootDir)

        registry.completedFilesBySlot(1L)
        assertTrue(partial.exists())

        partial.setLastModified(System.currentTimeMillis() - 7L * 60L * 60L * 1000L)
        registry.completedFilesBySlot(1L)
        assertFalse(partial.exists())
    }

    @Test
    fun cleanupRetainsAllTracksOfPendingVideosAndReclaimsAbandonedPairs() {
        val video = video()
        val target = video.offlineTargetFile(rootDir, "mp4", "720p")
        val old = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(7)
        fun stale(name: String) = File(target.parentFile, name).apply {
            writeText("checkpoint data")
            assertTrue(setLastModified(old))
        }
        fun track(suffix: String, sidecar: String = "state"): List<File> {
            val part = stale(target.name + suffix)
            return listOf(part, stale("${part.name}.$sidecar"))
        }
        val owned = listOf(".part", ".hls-0.part", ".hls-1.part", ".dash-0.part", ".dash-1.part")
            .flatMap { track(it) } + track(".direct.part", "identity")
        val abandoned = listOf(
            stale("99_720p.ts.hls.part"), stale("99_720p.ts.hls.part.state"),
            stale("99_720p.mp4.direct.part"), stale("99_720p.mp4.direct.part.identity"),
            stale("orphan.part.state"), stale("orphan.part.identity"), stale("${target.name}.mux.part"),
        )
        val newerPart = stale("98_720p.ts.hls.part").apply { appendText("fresh") }
        val olderState = stale("${newerPart.name}.state")
        val olderPart = stale("97_720p.mp4.direct.part")
        val newerIdentity = stale("${olderPart.name}.identity").apply { appendText("fresh") }
        var pending = setOf(video.id)
        var reads = 0
        val registry = OfflineDownloadRegistry(rootDir) { animeId ->
            assertEquals(video.animeId, animeId)
            reads++
            pending
        }
        registry.completedFilesBySlot(video.animeId, cleanup = false)
        assertEquals(0, reads)
        assertTrue(registry.completedFilesBySlot(video.animeId).isEmpty())
        assertEquals(1, reads)
        assertTrue(owned.all(File::isFile))
        assertTrue(abandoned.none(File::exists))
        assertTrue(listOf(newerPart, olderState, olderPart, newerIdentity).all(File::isFile))

        pending = emptySet()
        registry.completedFilesBySlot(video.animeId)
        assertTrue(owned.none(File::exists))
    }

    @Test
    fun unavailableRegistryNeverDeletesCompletedMediaEvenAfterAnotherRegistration() {
        assertMediaSurvivesRegistryLoss { index -> index.writeText("{broken") }
        assertMediaSurvivesRegistryLoss { index -> assertTrue(index.delete()) }
    }

    private fun assertMediaSurvivesRegistryLoss(damage: (File) -> Unit) {
        val video = video()
        val registry = OfflineDownloadRegistry(rootDir)
        val target = registry.registerCompleted(video)
        val index = File(rootDir, "1/downloads_index.json")
        assertTrue(index.exists())
        damage(index)

        registry.completedFilesBySlot(1L)
        assertTrue(target.exists(), "Completed media must survive an unreadable index")

        val nextTarget = registry.registerCompleted(video.copy(id = 43, episode = "4", index = 4))
        registry.completedFilesBySlot(1L)
        assertTrue(target.exists(), "A subsequent registration must not authorize deleting older media")
        assertTrue(nextTarget.exists())
    }

    private fun OfflineDownloadRegistry.registerCompleted(video: VideoVariant): File {
        val target = video.offlineTargetFile(rootDir, "mp4", "720p").createCompletedMedia()
        upsert(video, target.record())
        return target
    }

    private fun File.createCompletedMedia() = apply {
        RandomAccessFile(this, "rw").use { it.setLength(MIN_COMPLETED_VIDEO_BYTES + 1024L) }
    }

    private fun File.record() = OfflineVideoFile(toURI().toString(), "video/mp4", length(), "720p")

    @Test
    fun replacingLegacyFileUriWithAndroidUriKeepsTheSameMedia() {
        val registry = OfflineDownloadRegistry(rootDir)
        val video = video()
        val target = video.offlineTargetFile(rootDir, "mp4", "720p")
        val bytes = MIN_COMPLETED_VIDEO_BYTES + 1024L
        RandomAccessFile(target, "rw").use { it.setLength(bytes) }
        val path = target.toURI().rawPath
        val legacy = OfflineVideoFile("file:$path", "video/mp4", bytes, "720p")
        val replacement = legacy.copy(playbackUrl = "file://$path")
        assertEquals(target, legacy.playbackUrl.toOfflineLocalFile())
        assertEquals(target, replacement.playbackUrl.toOfflineLocalFile())

        registry.upsert(video, legacy)
        registry.upsert(video, replacement)

        assertTrue(target.isFile)
        assertEquals(bytes, target.length())
        val restored = OfflineDownloadRegistry(rootDir).completedFilesBySlot(video.animeId).values.single().single()
        assertEquals(replacement.playbackUrl, restored.playbackUrl)
        assertEquals(bytes, restored.bytes)
    }

    @Test
    fun replacementDeletesOnlyTheKnownSupersededArtifact() {
        val registry = OfflineDownloadRegistry(rootDir)
        val video = video()
        val target = registry.registerCompleted(video)
        val replacement = File(target.parentFile, "replacement.mp4").createCompletedMedia()
        val orphan = File(target.parentFile, "unregistered.mp4").createCompletedMedia()
        registry.upsert(video, replacement.record())
        assertFalse(target.exists())
        assertTrue(replacement.exists())
        val registered = registry.completedFilesBySlot(1L)
        assertTrue(orphan.exists())
        assertEquals(replacement.toURI().toString(), registered.values.single().single().playbackUrl)
    }

    private fun video(): VideoVariant {
        return VideoVariant(
            id = 42L,
            animeId = 1L,
            player = "Kodik",
            dubbing = "Main Voice",
            episode = "3",
            url = "https://example.test/video",
            index = 3,
            durationSeconds = null,
            views = 0,
        )
    }
}
