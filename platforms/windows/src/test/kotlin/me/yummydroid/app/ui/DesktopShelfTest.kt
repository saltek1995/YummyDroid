package me.yummydroid.app.ui

import java.io.IOException
import java.util.concurrent.Executors
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.ReconciledHistory
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.historyReset
import me.yummydroid.app.data.historyWrite
import me.yummydroid.app.data.writeJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopShelfTest {
    @get:Rule val folder = TemporaryFolder()
    private val shelf get() = DesktopShelf(folder.root)

    @Test
    fun lastLibrarySectionBelongsToTheSignedInViewerAndSurvivesHistoryCleanup() {
        val selection = LibrarySelection(LibraryPreferences(reopenLastSection = true), LibrarySection.Favorites)
        shelf.saveLibrarySelection(91, selection)
        shelf.clearHistory(91)
        assertEquals(selection, shelf.librarySelection(91))
        assertEquals(LibrarySelection(), shelf.librarySelection(42))
        assertTrue(runCatching { shelf.saveLibrarySelection(0, selection) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(LibrarySelection(), shelf.librarySelection(0))
    }

    @Test
    fun latestEpisodeWinsEvenWhenOlderProgressArrivesLate() {
        val first = progress(10, updatedAt = 10)
        val second = progress(11, updatedAt = 20).copy(positionMs = 501, durationMs = 500)
        val newest = first.copy(videoId = 24, episode = "2", voice = "Студия", updatedAt = 30)
        shelf.save(0, first)
        shelf.save(91, newest)
        shelf.save(91, second)
        shelf.save(91, first)
        assertEquals(listOf(newest, second.copy(positionMs = 500)), shelf.history(91))

        shelf.save(91, newest.copy(positionMs = -1, durationMs = -1))
        assertEquals(newest.copy(positionMs = 0, durationMs = 0), shelf.history(91).first())
        shelf.clearHistory(91)
        assertTrue(shelf.history(91).isEmpty())
        assertEquals(listOf(first), shelf.history(0))
    }

    @Test
    fun rewatchKeepsTheFurthestStartedNumberForTheWeekButResumesTheLatestVideo() {
        val fifth = progress(10, updatedAt = 10).copy(episode = "5.0", videoId = 15)
        val first = fifth.copy(episode = "1", videoId = 11, updatedAt = 20)
        shelf.save(91, fifth)
        shelf.save(91, first)
        shelf.save(91, first.copy(positionMs = 100, updatedAt = 21))
        assertEquals(5, shelf.history(91).single().startedThrough)
        assertEquals(11L, shelf.history(91).single().videoId)
        val merged = mergedDesktopHistory(listOf(first), listOf(fifth.asProgress())).single()
        assertEquals(first.copy(startedThrough = 5), merged)
        shelf.clearHistory(91)
        shelf.save(91, first)
        assertNull(shelf.history(91).single().startedThrough)
    }

    @Test
    fun separateEpisodesSurviveRestartButAppearOnlyOnceInHistory() {
        val first = progress(10, updatedAt = 10).copy(videoId = 11)
        val second = first.copy(videoId = 12, episode = "2", updatedAt = 20)
        shelf.save(0, first)
        shelf.save(0, second)
        shelf.save(0, second.copy(positionMs = 321, updatedAt = 30))
        assertEquals(2, shelf.episodeRows(0).size)
        assertEquals(321L, shelf.history(0).single().positionMs)
        assertEquals(first, shelf.episodeRows(0).single { it.videoId == 11L })
        assertTrue(shelf.episodeRows(91).isEmpty())
    }

    @Test
    fun reopeningAppliesPendingPositionsAndResetsWithoutRewritingTheJournal() {
        val deleted = progress(10, 10).copy(videoId = 11)
        val otherVoice = deleted.copy(videoId = 12, voice = "Other", reflectedOnSite = true)
        val second = deleted.copy(videoId = 13, episode = "2", updatedAt = 30)
        val third = progress(20, 40).copy(episode = "3")
        val reset = historyReset(91, 10, listOf(11), emptyList(), nowMs = 15).copy(targetedVideoIds = listOf(11))
        val pending = listOf(
            reset,
            historyWrite(91, second.asProgress(), listOf(14)),
            historyWrite(91, third.asProgress(), emptyList()).copy(sent = true),
        )
        val file = folder.root.resolve("history-91.json")
        file.writeJson(ShelfHistory(listOf(deleted, otherVoice), pending))
        val original = file.readText()
        val reopened = DesktopShelf(folder.root)
        val visible = reopened.episodeRows(91)
        assertEquals(listOf(otherVoice, second), visible.filter { it.anime.id == 10L })
        assertEquals(third.asProgress(), visible.single { it.anime.id == 20L }.asProgress())
        assertEquals(pending, reopened.readHistory(91).changes(91, visible))
        assertEquals(listOf(20L, 10L), reopened.history(91).map { it.anime.id })
        assertTrue(reopened.episodeRows(42).isEmpty())
        assertTrue(reopened.episodeRows(0).isEmpty())
        assertEquals(original, file.readText())
    }

    @Test
    fun commitKeepsAnUnconfirmedJournalPositionLocalAndRejectsForeignAcknowledgements() {
        val local = progress(10).asProgress()
        val change = historyWrite(91, local, listOf(21))
        val base = ShelfHistory(emptyList(), listOf(change))
        folder.root.resolve("history-91.json").writeJson(base)
        val foreign = ReconciledHistory(listOf(local), mapOf(change to change.copy(profileId = 42)))
        assertNull(shelf.commitAccountHistory(91, base, foreign) { true })
        assertEquals(base, shelf.readHistory(91))
        val restored = shelf.commitAccountHistory(91, base, ReconciledHistory(listOf(local))) { true }
        assertFalse(checkNotNull(restored).single().reflectedOnSite)
        assertEquals(listOf(change), shelf.pending(91))
        val confirmed = ReconciledHistory(listOf(local), mapOf(change to null))
        val committed = shelf.commitAccountHistory(91, shelf.readHistory(91), confirmed) { true }
        assertTrue(checkNotNull(committed).single().reflectedOnSite)
        assertTrue(shelf.pending(91).isEmpty())
    }

    @Test
    fun legacyRowsNormalizeWithoutLosingShelfMetadata() {
        val first = progress(10, 10).copy(durationMs = 80, startedThrough = 5, reflectedOnSite = true)
        val old = first.copy(videoId = 1, updatedAt = 5)
        val file = folder.root.resolve("history-0.json")
        file.writeJson(listOf(old, first, first, progress(-10)))
        val original = file.readText()
        assertEquals(listOf(first.copy(positionMs = 80)), shelf.episodeRows(0))
        assertEquals(first.copy(positionMs = 80), shelf.history(0).single())
        assertEquals(original, file.readText())
    }

    @Test
    fun manualEditDoesNotReviveAnEpisodeRemovedOnTheSite() {
        val deleted = progress(10).copy(videoId = 11, reflectedOnSite = true)
        val second = deleted.copy(episode = "2", videoId = 12).asProgress()
        shelf.save(91, deleted)
        val result = shelf.setEpisodesWatched(91, deleted.anime, emptyList(), mapOf(second to listOf(12L)), true)
        assertEquals(listOf(second), result?.history)
        assertEquals(12L, shelf.episodeRows(91).single().videoId)
    }

    @Test
    fun siteRewatchRetainsLocalArtworkAndOnlyBorrowsTheVoiceOfTheSameSource() {
        val saved = progress(10, updatedAt = 10).copy(startedThrough = 7)
        val site = saved.asProgress().copy(animeTitle = "", groupKey = "", videoId = 0, episode = "1.0", updatedAtMs = 20)
        val merged = mergedDesktopHistory(listOf(saved), listOf(site)).single()
        assertEquals(saved.anime, merged.anime)
        assertEquals(saved.voice, merged.voice)
        assertEquals(7, merged.startedThrough)
        assertEquals(0L, merged.videoId)
        assertEquals("", mergedDesktopHistory(listOf(saved), listOf(site.copy(episode = "2"))).single().voice)
        assertEquals("", mergedDesktopHistory(listOf(saved), listOf(site.copy(videoId = 99))).single().voice)
    }

    @Test
    fun newerLocalWatchKeepsItsOwnMetadataWhenAnOlderSaveArrives() {
        val first = progress(10, updatedAt = 10)
        val newer = first.copy(anime = first.anime.copy(title = "New"), updatedAt = 20)
        shelf.save(0, first)
        shelf.save(0, newer)
        assertEquals(listOf(newer), shelf.history(0))
        shelf.save(0, first)
        assertEquals(listOf(newer), shelf.history(0))
    }

    @Test
    fun historySyncRequiresSeparateConsentForEachAccount() {
        assertFalse(shelf.syncEnabled(91))
        shelf.setSyncEnabled(0, true)
        shelf.setSyncEnabled(91, true)
        assertFalse(shelf.syncEnabled(0))
        assertTrue(shelf.syncEnabled(91))
        assertFalse(shelf.syncEnabled(42))
        shelf.setSyncEnabled(91, false)
        assertFalse(shelf.syncEnabled(91))
    }

    @Test
    fun jsonKeepsOnlyPublicPosterPathsAndNoStreamUrls() {
        val stream = "https://stream.test/episode.m3u8?token=stream-secret"
        val card = anime(10).copy(
            description = "Видео $stream",
            animeUrl = stream,
            posterUrl = "https://images.test/cover.jpg?key=poster-secret#fragment",
        )
        shelf.save(0, progress(10).copy(anime = card, voice = stream))
        shelf.save(0, progress(11).copy(anime = anime(11).copy(posterUrl = stream)))
        val privatePoster = "https://user:password@images.test/private.jpg"
        shelf.save(0, progress(12).copy(anime = anime(12).copy(posterUrl = privatePoster)))
        val posters = shelf.history(0).associate { it.anime.id to it.anime.posterUrl }
        assertEquals("https://images.test/cover.jpg", posters[10L])
        assertEquals("", posters[11L])
        assertEquals("", posters[12L])
        val json = folder.root.listFiles()!!.filter { it.extension == "json" }.joinToString { it.readText() }
        for (secret in listOf("poster-secret", "fragment", "password", "stream.test", "stream-secret")) {
            assertFalse(json.contains(secret))
        }
        assertNull(shelf.token())
    }

    @Test
    fun unreadableDataDoesNotBreakStartupOrEraseOtherFiles() {
        shelf.save(0, progress(10))
        val file = folder.root.listFiles()!!.single { it.extension == "json" }
        file.writeText("[{")
        assertTrue(shelf.history(0).isEmpty())
        assertTrue(runCatching { shelf.save(0, progress(11)) }.exceptionOrNull() is IOException)
        assertEquals("[{", file.readText())
        shelf.clearHistory(0)
        shelf.save(0, progress(11))
        assertEquals(listOf(progress(11)), shelf.history(0))

        val unavailable = DesktopShelf(file)
        assertTrue(unavailable.history(0).isEmpty())
        assertNull(unavailable.token())
        assertTrue(runCatching { unavailable.save(0, progress(10)) }.exceptionOrNull() is IOException)
        assertEquals(listOf(progress(11)), shelf.history(0))
    }

    @Test
    fun parallelUpdatesFromSeparateWindowsPreserveEveryWatchedTitle() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val ids = (1L..8L).toList()
            val writes = ids.map { id -> pool.submit { shelf.save(91, progress(id)) } }
            writes.forEach { it.get() }
            assertEquals(ids, shelf.history(91).map { it.anime.id }.sorted())
            assertFalse(folder.root.listFiles()!!.any { it.extension == "tmp" })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun largeHistoryCheckpointsCommitPositionAndExactJournalSlotTogether() {
        val file = folder.root.resolve("history-91.json")
        file.writeJson((1L..300L).map { progress(it, 1) })
        fun save(time: Long, mirror: Long) = shelf.saveOnline(
            91, progress(10, time).copy(positionMs = time, durationMs = 900),
            SiteHistoryMode.Synchronize, listOf(mirror),
        )?.change
        save(2, 11)
        val base = file.readText()
        val first = checkNotNull(save(3, 12))
        val next = checkNotNull(save(3, 13))
        assertNull(save(2, 11))
        assertFalse(shelf.markSent(first))
        assertTrue(shelf.markSent(next))
        assertEquals(base, file.readText())
        val latest = shelf.readHistory(91)
        assertEquals(300, latest.rows.size)
        assertEquals(3L, latest.rows.first().positionMs)
        assertEquals(listOf(next.copy(sent = true)), latest.pending)
        assertTrue(shelf.readHistory(92).rows.isEmpty())
        val oldFile = folder.root.listFiles()!!.single { it.extension == "position" }
        val oldBytes = oldFile.readBytes()
        shelf.save(91, progress(11, 4))
        assertFalse(oldFile.exists())
        oldFile.writeBytes(oldBytes)
        assertEquals(3L, shelf.readHistory(91).rows.single { it.anime.id == 10L }.positionMs)
        shelf.resetTitleProgress(91, DesktopTitleReset(10, emptySet(), emptyList()), send = false)
        assertFalse(shelf.readHistory(91).rows.any { it.anime.id == 10L })
        assertTrue(shelf.pending(91).none { it.animeId == 10L })
    }

    @Test
    fun damagedSnapshotOfTheSameLengthCannotAcceptANewPositionOrAcknowledgement() {
        val file = folder.root.resolve("history-91.json")
        file.writeJson((1L..300L).map { progress(it, 1) })
        fun save(time: Long) = shelf.saveOnline(91, progress(10, time), SiteHistoryMode.Synchronize, listOf(11))
        save(2)
        val change = checkNotNull(save(3)?.change)
        val checkpoint = folder.root.listFiles()!!.single { it.extension == "position" }
        val saved = checkpoint.readText()
        val original = file.readText()
        val changedAt = file.lastModified() + 5_000
        file.writeText(original.dropLast(1) + "?")
        assertTrue(file.setLastModified(changedAt))
        assertTrue(runCatching { save(4) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { shelf.markSent(change) }.exceptionOrNull() is IOException)
        assertEquals(saved, checkpoint.readText())
        file.writeText(original)
        assertTrue(shelf.markSent(change))
        assertEquals(300, shelf.readHistory(91).rows.size)
    }

    @Test
    fun invalidGuestCheckpointCannotBeOverwrittenOrResurrectedByClear() {
        val file = folder.root.resolve("history-0.json")
        file.writeJson((1L..300L).map { progress(it, 1) })
        shelf.save(0, progress(10, 2))
        shelf.save(0, progress(10, 3))
        val checkpoint = folder.root.listFiles()!!.single { it.extension == "position" }
        val saved = checkpoint.readBytes()
        checkpoint.writeText("{")
        assertTrue(runCatching { shelf.readHistory(0) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { shelf.save(0, progress(10, 4)) }.exceptionOrNull() is IOException)
        assertEquals("{", checkpoint.readText())
        shelf.clearHistory(0)
        assertFalse(checkpoint.exists())
        checkpoint.writeBytes(saved)
        assertTrue(shelf.readHistory(0).rows.isEmpty())
        shelf.save(0, progress(12, 4))
        assertEquals(listOf(12L), shelf.history(0).map { it.anime.id })
    }

    private fun progress(id: Long, updatedAt: Long = 1_750_000_000_000) =
        DesktopProgress(anime(id), 20, "1", "Дубляж", 100, 0, updatedAt)

    private fun anime(id: Long) = Anime(
        id = id,
        title = "Тайтл $id",
        description = "",
        posterUrl = "",
        animeUrl = "",
        year = 2025,
        rating = 8.5,
        views = 300,
        status = "Онгоинг",
        type = "ТВ",
        genres = listOf("Комедия"),
        blockedIn = emptyList(),
    )
}
