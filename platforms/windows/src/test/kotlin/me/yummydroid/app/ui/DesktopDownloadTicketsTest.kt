package me.yummydroid.app.ui

import java.io.File
import java.io.IOException
import java.nio.file.Files
import me.yummydroid.app.DownloadPlanMember
import me.yummydroid.app.DownloadPlanSlot
import me.yummydroid.app.DownloadTaskState
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopDownloadTicketsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun ticket(id: Long, createdAt: Long = id) = DesktopDownloadTicket(
        video = VideoVariant(
            id = id, animeId = 42, player = "Player", playerId = 17, dubbing = "Озвучка",
            episode = "2.5", index = 3, url = "", durationSeconds = null, views = 0,
        ),
        title = "Сериал / OVA", createdAt = createdAt,
    )

    private fun File.sidecar(ticket: DesktopDownloadTicket) = resolve(desktopMp4FileName(ticket.video) + ".info")

    @Test
    fun unnamedPlayerRetainsOnlyItsSourceHostAndFixedFileStatus() {
        val original = ticket(7).video.copy(url = "https://media.example.test/private/7.mp4?token=secret")
        val pending = DesktopDownloadTicket(original, "Title", 1, pendingState = DownloadTaskState.Paused)
        DesktopDownloadTickets.save(folder.root, pending)
        val restored = DesktopDownloadTickets.read(folder.root).single()
        assertEquals("", restored.video.url)
        assertEquals("media.example.test", restored.sourceKey)
        assertTrue(restored.fixedFile)
        assertTrue(restored.canResume)
        assertFalse(ticket(7).canResume)
        val metadata = folder.root.sidecar(pending).readText()
        assertFalse(metadata.contains("private"))
        assertFalse(metadata.contains("secret"))
        assertThrows(IllegalArgumentException::class.java) {
            DesktopDownloadTickets.save(folder.root, pending.copy(sourceKey = original.url))
        }
        assertEquals(metadata, folder.root.sidecar(pending).readText())
    }

    @Test
    fun legacyCheckpointCannotBeUsedForAnotherPlayerVoiceEpisodeOrHeight() {
        val video = ticket(7).video.copy(player = "Provider", url = "https://media.example.test/7.mp4")
        val pending = DesktopDownloadTicket(
            video, "Title", 1, quality = PreferredQuality.P720, legacyName = true, pendingState = DownloadTaskState.Paused,
        )
        DesktopDownloadTickets.save(folder.root, pending)
        val original = folder.root.sidecar(pending).readText()
        fun storageQuality(item: VideoVariant) =
            DesktopDownloadTickets.transferQuality(folder.root, item, PreferredQuality.P720)
        assertEquals(PreferredQuality.Auto, storageQuality(video.copy(url = video.url + "?renewed")))
        for (different in listOf(
            video.copy(playerId = 99), video.copy(player = "Another provider"),
            video.copy(episode = "4"), video.copy(dubbing = "Another voice"),
        )) {
            assertEquals(PreferredQuality.P720, storageQuality(different))
        }
        assertEquals(
            PreferredQuality.P480,
            DesktopDownloadTickets.transferQuality(folder.root, video, PreferredQuality.P480),
        )
        assertEquals(original, folder.root.sidecar(pending).readText())
    }

    @Test
    fun legacyAndPlanTicketsCoexistAndRejectUnsafePlanMetadata() {
        val first = ticket(1)
        val second = ticket(2).copy(pendingState = DownloadTaskState.Paused)
        val member = DownloadPlanMember("batch", DownloadPlanSlot("2.5", "voice"), total = 3, unavailable = 1)
        val third = ticket(3).copy(member = member, pendingState = DownloadTaskState.Failed)
        DesktopDownloadTickets.save(folder.root, first)
        val old = folder.root.sidecar(first)
        old.writeText(old.readText().replace("\"version\":2", "\"version\":1"))
        DesktopDownloadTickets.save(folder.root, second)
        DesktopDownloadTickets.save(folder.root, third)
        assertEquals(listOf(first, second, third), DesktopDownloadTickets.read(folder.root))
        for (invalid in listOf(
            member.copy(planId = "../other"),
            member.copy(slot = member.slot.copy(episodeKey = "https://example.test?token=secret")),
            member.copy(slot = member.slot.copy(voiceKey = "Bearer secret")),
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                DesktopDownloadTickets.save(folder.root, third.copy(member = invalid))
            }
        }
        assertEquals(third, DesktopDownloadTickets.read(folder.root).last())
    }

    @Test
    fun resultsSurviveMediaRemovalAndAreScopedToPlanTitleAndViewer() {
        val other = folder.newFolder("viewer-101")
        val member = DownloadPlanMember("batch", DownloadPlanSlot("1", "voice"), total = 3, unavailable = 0)
        val first = ticket(1).copy(member = member)
        DesktopDownloadTickets.save(folder.root, first)
        DesktopDownloadTickets.record(folder.root, first, DownloadTaskState.Completed)
        DesktopDownloadTickets.remove(folder.root, first.video)
        DesktopDownloadTickets.record(folder.root, first, DownloadTaskState.Cancelled)
        assertEquals(setOf(member.slot), DesktopDownloadTickets.results(folder.root, 42, member).completed)
        assertEquals(0, DesktopDownloadTickets.results(other, 42, member).size)
        assertEquals(0, DesktopDownloadTickets.results(folder.root, 43, member).size)
        assertEquals(0, DesktopDownloadTickets.results(folder.root, 42, member.copy(planId = "other")).size)
    }


    @Test
    fun restoresOnlyDisplayFieldsAndIdsInCreationOrder() {
        val first = ticket(7, 100)
        val second = ticket(1, 200).copy(title = "")
        val source = first.video.copy(
            url = "https://example.test/7.mp4?token=private",
            previewUrl = "https://example.test/preview?signature=secret",
            localPlaybackUrl = "file:///C:/Users/viewer/video.mp4", localBytes = 512,
            durationSeconds = 1200, views = 127, subscribed = true,
        )
        DesktopDownloadTickets.save(folder.root, second)
        DesktopDownloadTickets.save(folder.root, first.copy(video = source))
        assertEquals(listOf(first, second), DesktopDownloadTickets.read(folder.root))
        val metadata = folder.root.sidecar(first).readText()
        for (excluded in listOf("url", "example.test", "token", "private", "secret", "file:", "Users")) {
            assertFalse(metadata.contains(excluded, ignoreCase = true))
        }
    }

    @Test
    fun ignoresLinksAndCredentialsInDisplayFields() {
        val clean = ticket(2)
        val video = clean.video.copy(player = "https://example.test/watch?token=secret", dubbing = "C:\\private\\source")
        DesktopDownloadTickets.save(folder.root, clean.copy(video = video, title = "Bearer secret"))
        val restored = DesktopDownloadTickets.read(folder.root).single()
        assertEquals(clean.copy(video = clean.video.copy(player = "", dubbing = ""), title = ""), restored)
        val metadata = folder.root.sidecar(clean).readText()
        assertFalse(metadata.contains("secret"))
        assertFalse(metadata.contains("private"))
    }

    @Test
    fun completionAndRemovalAreScopedToOneViewerAndNeverChangeMediaOrPartialData() {
        val viewer = folder.newFolder("viewer-101")
        val guest = ticket(7)
        val completed = guest.copy(title = "Другая запись", complete = true)
        val name = desktopMp4FileName(guest.video)
        val media = viewer.resolve(name).apply { writeText("complete") }
        val partial = viewer.resolve("$name.part").apply { writeText("partial") }
        val resume = viewer.resolve("$name.part.info").apply { writeText("resume") }
        DesktopDownloadTickets.save(folder.root, guest)
        DesktopDownloadTickets.save(viewer, guest)
        DesktopDownloadTickets.save(viewer, completed)
        assertEquals(listOf(guest), DesktopDownloadTickets.read(folder.root))
        assertEquals(listOf(completed), DesktopDownloadTickets.read(viewer))
        DesktopDownloadTickets.remove(viewer, guest.video)
        DesktopDownloadTickets.remove(viewer, guest.video)
        assertTrue(DesktopDownloadTickets.read(viewer).isEmpty())
        assertEquals(listOf(guest), DesktopDownloadTickets.read(folder.root))
        assertEquals("complete", media.readText())
        assertEquals("partial", partial.readText())
        assertEquals("resume", resume.readText())
        assertEquals(setOf(media, partial, resume), viewer.listFiles()!!.toSet())
    }

    @Test
    fun damagedOversizedRenamedAndUnknownVersionEntriesCannotHideValidTickets() {
        val valid = ticket(1)
        DesktopDownloadTickets.save(folder.root, valid)
        val contents = folder.root.sidecar(valid).readText()
        folder.root.sidecar(ticket(2)).writeText(contents)
        folder.root.sidecar(ticket(3)).writeText("{")
        val oversized = ticket(4)
        DesktopDownloadTickets.save(folder.root, oversized)
        folder.root.sidecar(oversized).appendText(" ".repeat(32 * 1024))
        val future = ticket(5)
        DesktopDownloadTickets.save(folder.root, future)
        val file = folder.root.sidecar(future)
        file.writeText(file.readText().replace("\"version\":2", "\"version\":3"))
        folder.root.sidecar(ticket(6)).mkdir()
        assertEquals(listOf(valid), DesktopDownloadTickets.read(folder.root))
        assertTrue(DesktopDownloadTickets.read(folder.root.resolve("missing")).isEmpty())
    }

    @Test
    fun checkpointAdmissionDistinguishesAbsenceFromAnUnusableOrDifferentTicket() {
        val item = ticket(7)
        val target = folder.root.sidecar(item)
        assertTrue(DesktopDownloadTickets.canUseCheckpoint(folder.root, item))
        assertTrue(target.mkdir())
        assertFalse(DesktopDownloadTickets.canUseCheckpoint(folder.root, item))
        assertTrue(target.delete())
        target.writeText("interrupted write")
        assertFalse(DesktopDownloadTickets.canUseCheckpoint(folder.root, item))
        DesktopDownloadTickets.save(folder.root, item)
        assertTrue(DesktopDownloadTickets.canUseCheckpoint(folder.root, item))
        val other = item.copy(video = item.video.copy(playerId = 32))
        assertEquals(item.mediaName, other.mediaName)
        assertFalse(DesktopDownloadTickets.canUseCheckpoint(folder.root, other))
    }

    @Test
    fun symbolicLinksCannotExposeOrModifyAnotherViewersMetadata() {
        val viewer = folder.newFolder("viewer-101")
        val guest = ticket(7)
        DesktopDownloadTickets.save(folder.root, guest)
        val link = viewer.sidecar(guest).toPath()
        try {
            Files.createSymbolicLink(link, folder.root.sidecar(guest).toPath())
        } catch (failure: IOException) {
            assumeNoException(failure) // Windows may require developer mode to create a symlink.
        } catch (failure: UnsupportedOperationException) {
            assumeNoException(failure)
        }
        assertTrue(DesktopDownloadTickets.read(viewer).isEmpty())
        assertFalse(DesktopDownloadTickets.canUseCheckpoint(viewer, guest))
        assertThrows(IllegalStateException::class.java) {
            DesktopDownloadTickets.save(viewer, guest.copy(complete = true))
        }
        DesktopDownloadTickets.remove(viewer, guest.video)
        assertTrue(Files.isSymbolicLink(link))
        assertEquals(listOf(guest), DesktopDownloadTickets.read(folder.root))
    }
}
