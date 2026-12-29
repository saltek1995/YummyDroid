package me.yummydroid.app

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import me.yummydroid.app.data.OfflineVideoFile

class AutoExportTest {
    private val file = OfflineVideoFile(
        playbackUrl = "file:///offline/100/1_720p.mp4",
        qualityTitle = "720p",
        voiceTitle = "Voice",
        bytes = 400_000,
    )
    private val name = autoExportName(100L, "Title", "Episode 1", file)

    @Test
    fun documentNamesAreSafeAndKeepTheEpisodeAndQuality() {
        assertEquals("Title - 3 • Voice • 720p.mp4", exportDocumentName("../Title:*", "3 • Voice • 720p"))
        assertEquals("YummyDroid.mp4", exportDocumentName(" ..", " / "))
        val name = exportDocumentName("長".repeat(75), "Ё".repeat(100))
        assertTrue(name.toByteArray().size <= 236)
        assertTrue(name.endsWith(".mp4"))
    }

    @Test
    fun filenameSurvivesRelabelingAndKeepsDifferentRenditionsSeparate() {
        assertTrue(name.name.startsWith("Title - Episode 1 • Voice • 720p"))
        assertTrue(name.name.endsWith(".mp4"))
        val localized = autoExportName(100L, "長".repeat(90), "Серия 1", file.copy(createdAtMs = 42))
        assertEquals(name.suffix, localized.suffix)
        assertTrue(localized.name.toByteArray().size <= 255)
        val other = file.copy(playbackUrl = "file:///offline/100/1_1080p.mp4")
        assertNotEquals(name.suffix, autoExportName(100L, "Title", "Episode 1", other).suffix)
    }

    @Test
    fun simultaneousCompletionsAndLaterReplaysOnlyPublishOnce() = runBlocking {
        val folder = FakeDocuments()
        coroutineScope {
            repeat(3) { launch { folder.exportOnce(name, { true }) { yield() } } }
        }
        val renamed = autoExportName(100L, "Other title", "Серия 1", file)
        folder.exportOnce(renamed, { true }) { error("Repeated export") }
        assertEquals(listOf(name.name), folder.published)
        assertEquals(1, folder.created)
        assertTrue(folder.pending.isEmpty())
    }

    @Test
    fun accountOrFolderChangePreventsPublicationAndCleansUp() = runBlocking {
        val folder = FakeDocuments()
        folder.exportOnce(name, { false }) { error("Retired account") }
        assertEquals(0, folder.created)
        var active = true
        folder.exportOnce(name, { active }) { active = false }
        assertTrue(folder.pending.isEmpty())
        assertTrue(folder.published.isEmpty())
    }

    @Test
    fun interruptionAndWriteFailureNeverPublishAnIncompleteMp4() = runBlocking {
        val folder = FakeDocuments()
        val writing = CompletableDeferred<Unit>()
        val job = launch {
            folder.exportOnce(name, { true }) {
                writing.complete(Unit)
                awaitCancellation()
            }
        }
        writing.await()
        job.cancelAndJoin()
        assertTrue(folder.pending.isEmpty())
        assertFailsWith<IOException> {
            folder.exportOnce(name, { true }) { throw IOException("Full disk") }
        }
        folder.allowRename = false
        assertFailsWith<IOException> { folder.exportOnce(name, { true }) {} }
        assertTrue(folder.pending.isEmpty())
        assertTrue(folder.published.isEmpty())
        folder.allowRename = true
        folder.exportOnce(name, { true }) {}
        assertEquals(listOf(name.name), folder.published)
    }

    @Test
    fun doesNotOverwriteAnExportCreatedDuringTheCopy() = runBlocking {
        val folder = FakeDocuments()
        folder.exportOnce(name, { true }) { folder.published += name.name }
        assertTrue(folder.pending.isEmpty())
        assertEquals(listOf(name.name), folder.published)
    }

    private class FakeDocuments : AutoExportDocuments<Int> {
        val pending = mutableSetOf<Int>()
        val published = mutableListOf<String>()
        var created = 0
        var allowRename = true

        override fun contains(suffix: String) = published.any { it.endsWith(suffix) }
        override fun createTemporary(): Int = (++created).also { pending.add(it) }
        override fun publish(temporary: Int, name: String) {
            if (!allowRename) throw IOException("No rename support")
            check(pending.remove(temporary))
            published += name
        }
        override fun delete(temporary: Int) = pending.remove(temporary)
    }
}
