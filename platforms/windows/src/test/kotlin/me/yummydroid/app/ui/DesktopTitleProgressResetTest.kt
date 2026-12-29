package me.yummydroid.app.ui

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.writeJson
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopTitleProgressResetTest {
    @get:Rule val temporary = TemporaryFolder()
    private val shelf by lazy { DesktopShelf(temporary.newFolder("shelf")) }
    private val downloads by lazy { temporary.newFolder("downloads") }
    private val alice = UserProfile(71, "Alice", "")
    private val bob = UserProfile(72, "Bob", "")

    @Test
    fun guestResetClearsOnlyThisTitlesHistoryAndVerifiedDownloadPositions() = runBlocking {
        val video = VideoVariant(11, 1, "Player", 2, "Voice", "1", "", 0, 100, 0)
        val file = downloads.resolve(desktopMp4FileName(video)).apply { writeText("test recording") }
        DesktopDownloadTickets.save(downloads, DesktopDownloadTicket(video, "Title", 1, complete = true))
        val key = desktopLocalKey(file, file.length(), file.lastModified())
        val unrelated = desktopLocalKey(downloads.resolve("another.mp4"), 1, 1)
        val position = DesktopLocalPosition(50, 100)
        shelf.saveLocal(0, key, position, row(1).copy(startedThrough = 8))
        shelf.localResume.save(0, unrelated, position)
        shelf.save(0, row(2))
        shelf.saveLocal(alice.id, key, position, row(1))

        val state = state()
        state.start()
        state.select(BrowseSection.History)
        await { state.downloads.recordings?.size == 1 }
        state.chooseRecording(state.downloads.recordings!!.single())
        assertTrue(state.localChoice != null)
        state.resetTitleProgress(1)
        await { state.history.size == 1 }

        assertEquals(listOf(2L), state.items.map { it.id })
        assertEquals(listOf(row(2)), shelf.history(0))
        assertEquals(mapOf(unrelated to position), state.positions)
        assertEquals(state.positions, shelf.localResume.positions(0))
        assertNull(state.localChoice)
        assertTrue(file.exists())
        assertEquals(listOf(row(1)), shelf.history(alice.id))
        assertEquals(mapOf(key to position), shelf.localResume.positions(alice.id))
        shelf.save(0, row(1))
        assertNull(shelf.history(0).single { it.anime.id == 1L }.startedThrough)
    }

    @Test
    fun manualEpisodeChangesPreserveOtherEpisodesAndDoNotEnableAutomaticUploads() = runBlocking {
        val writes = CopyOnWriteArrayList<Request>()
        val state = state { request ->
            when (request.url.encodedPath) {
                "/video/watch-history" -> historyPage(request)
                "/anime/1" -> """{"anime_id":1,"title":"Title 1","videos":[
                    {"video_id":11,"number":"1","iframe_url":"https://media.invalid/11.mp4","data":{"player":"Player","dubbing":"Voice"}},
                    {"video_id":12,"number":"2","iframe_url":"https://media.invalid/12.mp4","data":{"player":"Player","dubbing":"Voice"}}]}"""
                "/video/12", "/video" -> { writes += request; "true" }
                else -> throw AssertionError(request.url)
            }
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        await { !state.historyLoading }
        state.open(1)
        await { !state.loading }
        assertFalse(state.sync)
        val second = checkNotNull(state.details).videos.single { it.id == 12L }
        state.setEpisodesWatched(listOf(second), true)
        await { writes.isNotEmpty() && !state.historyLoading }
        assertEquals("PUT", writes.single().method)
        assertEquals(setOf(11L, 12L), state.episodeHistory(1).map { it.videoId }.toSet())
        assertEquals(1, state.history.count { it.anime.id == 1L })
        assertEquals(setOf(11L, 12L, 22L), shelf.episodeRows(alice.id).map { it.videoId }.toSet())
        state.setEpisodesWatched(listOf(second), false)
        await { writes.size > 1 && !state.historyLoading }
        assertEquals("DELETE", writes.last().method)
        assertEquals(listOf(12L), writes.last().deletedIds())
        assertEquals(11L, state.episodeHistory(1).single().videoId)
        assertEquals(22L, state.episodeHistory(2).single().videoId)
        assertEquals(setOf(11L, 22L), shelf.episodeRows(alice.id).map { it.videoId }.toSet())
        assertFalse(state.sync)
        state.changeSiteHistory(false)
        state.setEpisodesWatched(listOf(second), true)
        assertEquals(listOf(11L), state.episodeHistory(1).map { it.videoId })
        assertEquals(2, writes.size)
    }

    @Test
    fun confirmedSiteResetIncludesOnlyThisTitlesKnownVideosAndIgnoresStaleSnapshots() = runBlocking {
        val deletes = CopyOnWriteArrayList<Request>()
        var date = 400L
        shelf.save(alice.id, row(1))
        val state = state { request ->
            when (request.url.encodedPath) {
                "/video/watch-history" -> when (request.url.queryParameter("offset")) {
                    "0" -> """[{"anime_id":1,"ep_title":"3","date":$date},
                        {"anime_id":2,"video_id":22,"ep_title":"3","date":250}]"""
                    "100" -> """[{"anime_id":1,"video_id":13,"ep_title":"4","date":200},
                        {"anime_id":1,"video_id":14,"ep_title":"5","date":100}]"""
                    else -> "[]"
                }
                "/anime/1" -> """{"anime_id":1,"title":"Title","videos":[
                    {"video_id":12,"number":"2","iframe_url":"https://media.invalid/12.mp4","data":{"player":"Player","dubbing":"Voice"}},
                    {"video_id":13,"number":"4","iframe_url":"https://media.invalid/13.mp4","data":{"player":"Player","dubbing":"Voice"}}]}"""
                "/video" -> { deletes += request; "true" }
                else -> throw AssertionError(request.url)
            }
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        state.select(BrowseSection.History)
        await { !state.historyLoading }
        assertFalse(state.sync)
        assertTrue(state.siteHistory)
        assertEquals(5, state.history.first().startedThrough)
        state.open(1)
        await { !state.loading }
        assertTrue(deletes.isEmpty())
        val favorite = UserAnimeMark(isFavorite = true)
        state.markChanged(state.sessionRevision, 1, favorite)
        state.resetTitleProgress(1)
        await { deletes.isNotEmpty() }
        state.back()
        assertEquals(favorite, state.viewerMarks[1L])
        assertEquals(listOf(2L), state.items.map { it.id })
        assertEquals(listOf(2L), shelf.history(alice.id).map { it.anime.id })
        val request = deletes.single()
        assertEquals("DELETE", request.method)
        assertEquals("Bearer alice-token", request.header("Authorization"))
        assertEquals(listOf(11L, 12L, 13L, 14L), request.deletedIds().sorted())

        state.refreshHistoryNow()
        await { !state.historyLoading }
        assertEquals(listOf(2L), state.history.map { it.anime.id })
        date = System.currentTimeMillis() / 1000 + 60
        state.refreshHistoryNow()
        await { !state.historyLoading }
        assertEquals(listOf(1L, 2L), state.history.map { it.anime.id })
        assertNull(state.history.first().startedThrough)
        assertEquals(1, deletes.size)
    }

    @Test
    fun failedResetStaysHiddenAfterRestartAndRetriesOnlyForItsOwnerAfterACompleteRefresh() = runBlocking {
        failAliceReset()
        val deletes = CopyOnWriteArrayList<Request>()
        var offline = true
        val state = state(DesktopShelf(temporary.root.resolve("shelf"))) { request ->
            when (request.url.encodedPath) {
                "/video/watch-history" -> {
                    if (offline && request.header("Authorization") == "Bearer alice-new" &&
                        request.url.queryParameter("offset") == "100"
                    ) throw IOException("offline after first page")
                    historyPage(request)
                }
                "/video" -> { deletes += request; "true" }
                else -> throw AssertionError(request.url)
            }
        }
        state.start()
        state.login(bob, "bob-token", remember = false)
        await { !state.historyLoading }
        assertEquals(listOf(1L, 2L), state.history.map { it.anime.id })
        assertTrue(deletes.isEmpty())

        state.login(alice, "alice-new", remember = false)
        await { !state.historyLoading }
        assertTrue(state.historyError != null)
        assertTrue(state.history.none { it.anime.id == 1L })
        assertTrue(deletes.isEmpty())

        offline = false
        state.refreshHistoryNow()
        await { !state.historyLoading }
        assertNull(state.historyError)
        assertFalse(state.sync)
        assertEquals(listOf(2L), state.history.map { it.anime.id })
        val retry = deletes.single()
        assertEquals("DELETE", retry.method)
        assertEquals("Bearer alice-new", retry.header("Authorization"))
        assertEquals(listOf(11L), retry.deletedIds())

        state.refreshHistoryNow()
        await { !state.historyLoading }
        assertEquals(listOf(2L), state.history.map { it.anime.id })
        assertEquals(1, deletes.size)
    }

    @Test
    fun failedResetNeverDeletesANewerRewatchOfTheSameVideoAfterRestart() = runBlocking {
        failAliceReset()
        val rewatch = System.currentTimeMillis() / 1000 + 60
        val state = state(DesktopShelf(temporary.root.resolve("shelf"))) { request ->
            assertEquals("/video/watch-history", request.url.encodedPath)
            historyPage(request, rewatch)
        }
        state.start()
        state.login(alice, "alice-new", remember = false)
        await { !state.historyLoading }
        assertNull(state.historyError)
        assertEquals(listOf(11L, 22L), state.history.map { it.videoId })
        assertEquals(rewatch * 1000, state.history.first().updatedAt)
    }

    @Test
    fun resetFindsAStoredTitleMissingFromTheDisplayedHistory() = runBlocking {
        shelf.save(0, row(2))
        shelf.save(alice.id, row(1))
        val state = state()
        state.start()
        await { !state.historyLoading && state.history == listOf(row(2)) }
        // A second window saved this title after the active window loaded its snapshot.
        DesktopShelf(temporary.root.resolve("shelf")).save(0, row(1))
        assertTrue(state.episodeHistory(1).isEmpty())
        state.resetTitleProgress(1)
        await { shelf.history(0) == listOf(row(2)) }
        assertEquals(listOf(row(2)), state.history)
        assertEquals(listOf(row(1)), shelf.history(alice.id))
        assertTrue(shelf.pending(0).isEmpty())
    }

    @Test
    fun accountResetUsesAPendingOnlyPositionWithoutUploadingIt() = runBlocking {
        val deletes = CopyOnWriteArrayList<Request>()
        val state = state { request ->
            when (request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/video" -> { deletes += request; "true" }
                else -> throw AssertionError(request.url)
            }
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        await { !state.historyLoading }
        val pending = SiteHistoryMode.Receive.position(alice.id, row(1).asProgress(), listOf(12))
        assertTrue(pending.videoIds.isEmpty())
        temporary.root.resolve("shelf/history-${alice.id}.json").writeJson(ShelfHistory(emptyList(), listOf(pending)))
        assertTrue(state.history.isEmpty())
        state.resetTitleProgress(1)
        await { deletes.isNotEmpty() && shelf.pending(alice.id).singleOrNull()?.sent == true }
        assertEquals("DELETE", deletes.single().method)
        assertEquals(listOf(11L), deletes.single().deletedIds())
        assertTrue(shelf.history(alice.id).isEmpty())
    }

    @Test
    fun disabledSiteHistoryAndInvalidTargetsNeverChangeTheAccount() = runBlocking {
        shelf.setSyncEnabled(alice.id, false)
        shelf.save(alice.id, row(1))
        shelf.save(alice.id, row(2))
        val state = state()
        state.start()
        state.login(alice, "alice-token", remember = false)
        state.resetTitleProgress(-1)
        state.resetTitleProgress(42)
        state.resetTitleProgress(1)
        await { state.history.size == 1 }
        assertEquals(listOf(row(2)), shelf.history(alice.id))
        assertFalse(state.siteHistory)
    }

    @Test
    fun damagedLocalHistoryPreventsBothAnOverwriteAndASiteDelete() = runBlocking {
        shelf.save(alice.id, row(1))
        val state = state { request ->
            assertEquals("/video/watch-history", request.url.encodedPath)
            "[]"
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        await { !state.historyLoading }
        val file = temporary.root.resolve("shelf/history-${alice.id}.json")
        file.writeText("[{")
        state.resetTitleProgress(1)
        await { state.message?.contains("Не удалось сбросить") == true }
        assertEquals("[{", file.readText())
        assertEquals(listOf(row(1)), state.history)
    }

    @Test
    fun missingVideoIdsNeverUseAnotherTitlesIdOrAnUnscopedDelete() = runBlocking {
        val state = state { request ->
            assertEquals("/video/watch-history", request.url.encodedPath)
            if (request.url.queryParameter("offset") == "0") {
                """[{"anime_id":1,"ep_title":"2","date":110},{"anime_id":2,"video_id":22,"ep_title":"2","date":120}]"""
            } else "[]"
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        await { !state.historyLoading }
        state.resetTitleProgress(1)
        await { state.message?.contains("не подтвердил") == true }
        assertEquals(listOf(2L), state.history.map { it.anime.id })
    }

    @Test
    fun lateDeleteFailureCannotChangeTheNextViewer() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        shelf.save(alice.id, row(1))
        shelf.save(bob.id, row(1))
        val state = state { request ->
            when (request.url.encodedPath) {
                "/video/watch-history" -> "[]"
                "/video" -> {
                    assertEquals("Bearer alice-token", request.header("Authorization"))
                    arrived.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    throw IOException("offline")
                }
                else -> throw AssertionError(request.url)
            }
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        await { !state.historyLoading }
        state.resetTitleProgress(1)
        try {
            await { arrived.count == 0L }
            state.login(bob, "bob-token", remember = false)
        } finally {
            release.countDown()
        }
        coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() }
        assertEquals(bob, state.profile)
        assertEquals(listOf(row(1)), state.history)
        assertEquals(listOf(row(1)), shelf.history(bob.id))
        assertTrue(shelf.history(alice.id).isEmpty())
        assertNull(state.message)
    }

    private suspend fun failAliceReset() = coroutineScope {
        val deletes = CopyOnWriteArrayList<Request>()
        val state = state { request ->
            when (request.url.encodedPath) {
                "/video/watch-history" -> historyPage(request)
                "/video" -> { deletes += request; throw IOException("offline") }
                else -> throw AssertionError(request.url)
            }
        }
        state.start()
        state.login(alice, "alice-token", remember = false)
        await { !state.historyLoading }
        state.resetTitleProgress(1)
        await { deletes.isNotEmpty() }
        assertEquals(listOf(11L), deletes.single().deletedIds())
        assertEquals(listOf(2L), state.history.map { it.anime.id })
    }

    private fun historyPage(request: Request, date: Long = 400) =
        if (request.url.queryParameter("offset") == "0") {
            """[{"anime_id":1,"video_id":11,"ep_title":"1","date":$date},
                {"anime_id":2,"video_id":22,"ep_title":"1","date":200}]"""
        } else "[]"

    private fun Request.deletedIds(): List<Long> {
        val payload = Buffer().also { checkNotNull(body).writeTo(it) }.readUtf8()
        return Json.parseToJsonElement(payload).jsonObject.getValue("video_ids").jsonArray.map { it.jsonPrimitive.long }
    }

    private fun CoroutineScope.state(
        storage: DesktopShelf = shelf, reply: (Request) -> String = { throw AssertionError(it.url) },
    ): DesktopState {
        val api = offlineCommunityApi { if (it.url.encodedPath == "/anime") "[]" else reply(it) }
        return DesktopState(this, DesktopCatalog(api), storage, DesktopPlayback(),
            DesktopDownloads(this, downloads))
    }

    private fun row(id: Long) = DesktopProgress(
        Anime(id, "Title $id", "", "", "", null, null, views = 0, status = "", type = "",
            genres = emptyList(), blockedIn = emptyList()),
        id * 11, "1", "Voice", 50, 100, id,
    )

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5_000) {
        while (!predicate()) delay(1)
    }
}
