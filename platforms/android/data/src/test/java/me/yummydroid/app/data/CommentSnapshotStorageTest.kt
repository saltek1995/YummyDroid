package me.yummydroid.app.data

import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class CommentSnapshotStorageTest {
    private val directory = Files.createTempDirectory("comment-snapshot-test").toFile()
    private val cache = directory.resolve("cache")
    private var now = 1_800_000_000_000L
    private fun storage(profileId: Long?) = CommentSnapshotStorage(cache, directory.resolve("preferences"), profileId) { now }
    private val root = AnimeComment(
        id = 4, userId = 87, userName = "Author", avatarUrl = "https://example.test/secret-url",
        text = "Ending", createdAtSeconds = 123, likes = 7, dislikes = 1, childrenCount = 1,
        vote = 1, spoiler = true, rawText = "[spoiler]raw markup[/spoiler]",
    )

    @AfterTest
    fun cleanup() {
        directory.deleteRecursively()
    }

    @Test
    fun optInSurvivesReopeningAndTheStoredFieldsCannotExposeDeletedTextOrMarkup() = runBlocking {
        val store = storage(null)
        assertNull(store.recordingGeneration())
        val snapshot = CommentThreadSnapshot(23, "Title", root, emptyList())
        assertFalse(store.save(1, snapshot))
        assertFalse(cache.exists())
        val enabled = requireNotNull(store.setEnabled(true))
        val removed = root.copy(id = 5, text = "removed content", deleted = true)
        assertTrue(store.save(enabled, snapshot.copy(replies = listOf(removed))))
        val reopened = storage(null)
        assertEquals(enabled, reopened.recordingGeneration())
        val saved = reopened.list(23).single()
        assertEquals("Title", saved.animeTitle)
        assertEquals(SavedComment("Author", "Ending", 123, spoiler = true, deleted = false), saved.comments.first())
        assertTrue(saved.comments.last().deleted)
        assertEquals("", saved.comments.last().text)
        val json = cache.listFiles()!!.single().readText()
        listOf("removed content", "raw markup", "secret-url", "rawText", "userId", "avatarUrl", "vote", "token")
            .forEach { assertFalse(json.contains(it), it) }
    }

    @Test
    fun guestAndProfilesStaySeparateAndClearInvalidatesPendingSaves() = runBlocking {
        val guest = storage(null)
        val profile = storage(12)
        val other = storage(123)
        val guestKey = requireNotNull(guest.setEnabled(true))
        val profileKey = requireNotNull(profile.setEnabled(true))
        val otherKey = requireNotNull(other.setEnabled(true))
        val snapshot = CommentThreadSnapshot(23, "Guest", root, emptyList())
        guest.save(guestKey, snapshot)
        profile.save(profileKey, snapshot.copy(animeTitle = "First profile"))
        other.save(otherKey, snapshot.copy(animeTitle = "Second profile"))
        assertEquals("Guest", guest.list().single().animeTitle)
        assertEquals("First profile", profile.list().single().animeTitle)
        assertTrue(profile.list(99).isEmpty())
        profile.clear()
        assertFalse(profile.save(profileKey, snapshot.copy(animeTitle = "Late")))
        assertTrue(storage(12).list().isEmpty())
        assertEquals("Second profile", other.list().single().animeTitle)
        guest.setEnabled(false)
        assertNull(guest.recordingGeneration())
        assertTrue(guest.list().isEmpty())
        assertFalse(guest.save(guestKey, snapshot.copy(animeTitle = "Late")))
        assertEquals(1, cache.listFiles()!!.size)
    }

    @Test
    fun failedCleanupCannotSilentlyEnableRecordingAndAnotherProfileIsLeftAlone() = runBlocking {
        val store = storage(null)
        val blocked = cache.resolve("guest-old").apply { check(mkdirs()) }
        val payload = blocked.resolve("cannot-delete").apply { writeText("fixture") }
        val other = cache.resolve("profile_1-old.json").apply { writeText("other") }

        assertFailsWith<IOException> { store.setEnabled(true) }
        assertNull(storage(null).recordingGeneration())
        assertTrue(payload.delete())
        val key = checkNotNull(store.setEnabled(true))
        assertEquals(key, storage(null).recordingGeneration())
        assertFalse(blocked.exists())
        assertEquals("other", other.readText())
    }

    @Test
    fun unreadableCacheDoesNotReportSuccessfulErasureOrAcceptOldSaves() = runBlocking {
        val store = storage(3)
        val key = checkNotNull(store.setEnabled(true))
        cache.writeText("a file replaced the directory")
        assertFailsWith<IOException> { store.setEnabled(false) }
        assertNull(store.recordingGeneration())
        assertFalse(store.save(key, CommentThreadSnapshot(23, "Title", root, emptyList())))
        assertEquals("a file replaced the directory", cache.readText())
    }

    @Test
    fun updatesReplaceSnapshotsAndExpiredOrCorruptCopiesAreNotShown() = runBlocking {
        val store = storage(12)
        val generation = requireNotNull(store.setEnabled(true))
        val snapshot = CommentThreadSnapshot(1, "First", root, emptyList())
        store.save(generation, snapshot)
        store.save(generation, snapshot.copy(root = root.copy(text = "Edited")))
        assertEquals("Edited", store.list().single().comments.single().text)
        cache.listFiles()!!.single().writeText("broken")
        assertTrue(store.list().isEmpty())
        store.save(generation, snapshot)
        now += 8L * 24 * 60 * 60 * 1000
        assertTrue(store.list().isEmpty())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test
    fun storageBoundsIncludeRowsBytesAndTheMostRecentTwentyThreads() = runBlocking {
        val store = storage(12)
        val generation = requireNotNull(store.setEnabled(true))
        for (index in 1L..21L) {
            now += 2000L
            store.save(generation, CommentThreadSnapshot(index, "Title", root, emptyList()))
        }
        assertEquals((21L downTo 2L).toList(), store.list().map { it.animeId })
        val replies = (10L..125L).map { root.copy(id = it) }
        val snapshot = CommentThreadSnapshot(21, "Title", root, replies)
        store.save(generation, snapshot)
        assertEquals(101, store.list(21).single().comments.size)
        assertTrue(store.list(21).single().truncated)
        val long = "界".repeat(9000)
        val oversized = snapshot.copy(root = root.copy(text = long), replies = replies.map { it.copy(text = long) })
        store.save(generation, oversized)
        val saved = store.list(21).single()
        assertTrue(saved.truncated)
        assertTrue(saved.comments.size < 101)
        assertTrue(cache.listFiles()!!.all { it.length() <= 96L * 1024 })
    }
}
