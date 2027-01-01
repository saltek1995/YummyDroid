package me.yummydroid.app.data

import com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardOpenOption.READ
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class AndroidDeletionRecoveryTest {
    @get:Rule val folder = TemporaryFolder()

    private val first = testVideo(11, episode = "1")
    private val second = testVideo(12, episode = "2")

    @Test
    fun lockedQualityRemainsPlayableAfterReopenAndCanBeDeletedOnRetry() {
        assumeTrue(File.separatorChar == '\\')
        val storage = openStorage()
        val low = storage.record(first, "480p", "lower")
        val high = storage.record(first, "720p", "higher quality")
        storage.saveAnime(cacheAnimeDetails(first.animeId, 1), listOf(first))
        val selected = storage.saved(first).downloadedVideos.single()
        assertEquals(high.toURI().toString(), selected.localPlaybackUrl)
        assertEquals(2, selected.offlineFiles.size)

        Files.newByteChannel(high.toPath(), READ, NOSHARE_DELETE).use {
            assertFailsWith<IOException> {
                storage.deleteVideo(first.animeId, first.id, selected.localPlaybackUrl)
            }
            assertEquals("higher quality", high.readText())
            assertEquals("lower", low.readText())
        }

        val reopened = openStorage()
        val retry = reopened.saved(first).downloadedVideos.single()
        assertEquals(selected, retry)
        reopened.deleteVideo(first.animeId, first.id, retry.localPlaybackUrl)
        assertFalse(high.exists())
        val remaining = openStorage().saved(first).downloadedVideos.single()
        assertEquals(low.toURI().toString(), remaining.localPlaybackUrl)
        assertEquals("480p", remaining.offlineFiles.single().qualityTitle)
        assertEquals("lower", low.readText())
    }

    @Test
    fun lockedTitleKeepsItsIndexForRetryWithoutDisturbingAnotherTitle() {
        assumeTrue(File.separatorChar == '\\')
        val storage = openStorage()
        val other = second.copy(animeId = first.animeId + 1)
        val locked = storage.record(first, "720p", "locked")
        val sibling = storage.record(other, "480p", "other title")
        storage.saveAnime(cacheAnimeDetails(first.animeId, 1), listOf(first))
        storage.saveAnime(cacheAnimeDetails(other.animeId, 2), listOf(other))
        val selected = storage.saved(first)
        val unrelated = storage.saved(other)

        Files.newByteChannel(locked.toPath(), READ, NOSHARE_DELETE).use {
            assertFailsWith<IOException> { storage.deleteAnime(first.animeId) }
            assertEquals("locked", locked.readText())
        }

        val reopened = openStorage()
        assertEquals(selected.downloadedVideos, reopened.saved(first).downloadedVideos)
        assertEquals(unrelated, reopened.saved(other))
        reopened.deleteAnime(first.animeId)
        assertFalse(locked.exists())
        assertEquals(listOf(unrelated), openStorage().readAll())
        assertEquals("other title", sibling.readText())
    }

    @Test
    fun deletingAnAlreadyMissingEpisodeLeavesItsSiblingPlayable() {
        val storage = openStorage()
        val missing = storage.record(first, "720p", "first")
        val sibling = storage.record(second, "720p", "second")
        storage.saveAnime(cacheAnimeDetails(first.animeId, 2), listOf(first, second))
        val selected = storage.saved(first).downloadedVideos.single { it.id == first.id }
        Files.delete(missing.toPath())

        storage.deleteVideo(first.animeId, selected.id, selected.localPlaybackUrl)

        val remaining = openStorage().saved(second).downloadedVideos.single()
        assertEquals(second.id, remaining.id)
        assertEquals(sibling.toURI().toString(), remaining.localPlaybackUrl)
        assertEquals("second", sibling.readText())
    }

    @Test
    fun staleSelectionCannotDeleteAFileNowRegisteredToAnotherEpisode() {
        val storage = openStorage()
        val details = cacheAnimeDetails(first.animeId, 2)
        val original = storage.record(first, "720p", "second episode")
        storage.saveAnime(details, listOf(first))
        val stale = storage.saved(first).downloadedVideos.single()

        // The episode mapping was corrected while the old confirmation was open.
        OfflineDownloadRegistry(folder.root).upsert(second, stale.offlineFiles.single())
        val replacement = storage.record(first, "480p", "first episode")
        storage.saveAnime(details, listOf(first, second))
        val current = storage.saved(first).downloadedVideos
        assertEquals(stale.localPlaybackUrl, current.single { it.id == second.id }.localPlaybackUrl)
        assertEquals(replacement.toURI().toString(), current.single { it.id == first.id }.localPlaybackUrl)

        storage.deleteVideo(stale.animeId, stale.id, stale.localPlaybackUrl)

        assertEquals(current, openStorage().saved(first).downloadedVideos)
        assertEquals("second episode", original.readText())
        assertEquals("first episode", replacement.readText())
    }

    @Test
    fun replacementIsCommittedEvenIfTheOlderFileIsStillInUse() {
        assumeTrue(File.separatorChar == '\\')
        val storage = openStorage()
        val old = storage.record(first, "720p", "playing")
        val replacement = old.resolveSibling("replacement.mp4").apply { writeText("new version") }
        val newer = OfflineVideoFile(replacement.toURI().toString(), "video/mp4", replacement.length(), "720p")
        Files.newByteChannel(old.toPath(), READ, NOSHARE_DELETE).use {
            OfflineDownloadRegistry(folder.root).upsert(first, newer)
            assertEquals("playing", old.readText())
        }
        storage.saveAnime(cacheAnimeDetails(first.animeId, 1), listOf(first))
        val selected = openStorage().saved(first).downloadedVideos.single()
        assertEquals(newer.playbackUrl, selected.localPlaybackUrl)
        assertEquals("new version", replacement.readText())
        storage.deleteAnime(first.animeId)
        assertFalse(old.exists())
        assertFalse(replacement.exists())
    }

    @Test
    fun removingALegacyPlaylistCleansOnlyItsOwnSegmentsAndIgnoresUnrecordedUris() {
        val storage = openStorage()
        val manifest = storage.targetFile(first, "m3u8", "480p").apply { writeText("#EXTM3U") }
        val segments = manifest.resolveSibling(manifest.nameWithoutExtension + "_segments").apply { mkdirs() }
        segments.resolve("0.ts").writeText("segment")
        val unrelated = manifest.resolveSibling("other.m3u8").apply { writeText("untouched") }
        val legacy = OfflineVideoFile(manifest.toURI().toString(), "application/x-mpegURL", manifest.length(), "480p")
        val registry = OfflineDownloadRegistry(folder.root)
        registry.upsert(first, legacy)
        registry.remove(first.animeId, first.id, "https://fixture.invalid/unrecorded")
        registry.remove(first.animeId, first.id, unrelated.toURI().toString())
        assertEquals("#EXTM3U", manifest.readText())
        registry.remove(first.animeId, first.id, legacy.playbackUrl)
        assertFalse(segments.exists())
        assertFalse(manifest.exists())
        assertEquals("untouched", unrelated.readText())
    }

    private fun openStorage() = OfflineAnimeStorage(folder.root)

    private fun OfflineAnimeStorage.saved(video: VideoVariant) = assertNotNull(read(video.animeId))

    private fun OfflineAnimeStorage.record(video: VideoVariant, quality: String, payload: String): File {
        val file = targetFile(video, "mp4", quality).apply { writeText(payload) }
        val recording = OfflineVideoFile(file.toURI().toString(), "video/mp4", file.length(), quality)
        OfflineDownloadRegistry(folder.root).upsert(video, recording)
        return file
    }
}
