package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.key.Key
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.ContentContext
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.ui.DesktopPlayerHostTest.HostEngine
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopEpisodePlaybackTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun onlyANaturalFinalEpisodeOffersTheSuccessorAndConfirmationIsSingleUse() = runBlocking {
        val plays = mutableListOf<Long>()
        var lookups = 0
        val player = ScriptedPlayer { _, _, _ -> }
        val api = offlineCommunityApi { request ->
            when (request.url.encodedPath) {
                "/anime" -> "[]"
                "/anime/1" -> detailsJson().dropLast(1) + ""","viewing_order":[
                    {"anime_id":1,"title":"Title"},{"anime_id":2,"title":"Sequel"}]}"""
                "/anime/2" -> {
                    lookups++
                    """{"anime_id":2,"title":"Sequel","videos":[
                        {"video_id":201,"number":"1","duration":100,"iframe_url":"https://media.invalid/201.mp4",
                         "data":{"player":"Player","dubbing":"Voice"}}]}"""
                }
                else -> throw AssertionError(request.url)
            }
        }
        val state = DesktopState(
            this, DesktopCatalog(api), DesktopShelf(temporary.newFolder()), player,
            DesktopDownloads(this, temporary.newFolder()),
        )
        player.onStart = { plays += it }
        state.start()
        state.open(1)
        await { !state.loading && state.details != null }
        val videos = state.details!!.videos
        val parent = coroutineContext[kotlinx.coroutines.Job]!!
        suspend fun settle() {
            do {
                val jobs = parent.children.toList()
                withTimeout(5_000) { jobs.forEach { it.join() } }
            } while (jobs.isNotEmpty())
        }
        // Closing the window and finishing a non-final episode are both ordinary returns.
        state.play(videos.last(), 0)
        settle()
        player.completedVideoId = videos.first().id
        state.play(videos.first(), 0)
        settle()
        assertNull(state.nextTitleSuggestion)
        assertEquals(0, lookups)
        player.completedVideoId = videos.last().id
        state.play(videos.last(), 0)
        settle()
        val offer = checkNotNull(state.nextTitleSuggestion)
        assertEquals(2L, offer.nextAnimeId)
        assertEquals(listOf(102L, 101L, 102L), plays)
        player.completedVideoId = null
        state.confirmNextTitle(offer.requestId)
        state.confirmNextTitle(offer.requestId)
        settle()
        assertEquals(listOf(102L, 101L, 102L, 201L), plays)
        assertEquals(1, lookups)
        assertEquals(2L, state.visibleTitle)
        assertNull(state.nextTitleSuggestion)
        state.back()
        assertEquals(1L, state.visibleTitle)
    }

    @Test
    fun queuePlaybackKeepsOrderResumesSelectionAndSyncsLatestProgressPerEpisode() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<ProgressRequest>()
        val player = ScriptedPlayer { first, second, progress ->
            progress(first, 10_000, 100_000)
            progress(first, 24_999, 100_000)
            progress(second, 30_000, 100_000)
            progress(second, 100_000, 100_000)
        }
        val shelf = DesktopShelf(temporary.newFolder())
        runState(player, shelf, requests) {
            login(viewer, "member-token", remember = false)
            changeSync(true)
            open(1)
            await { !loading && details != null }

            val selected = checkNotNull(details).videos[1]
            play(selected, 77)
            await { shelf.history(viewer.id).singleOrNull()?.videoId == 102L && requests.size == 2 }

            assertEquals(listOf(101L, 102L), player.episodes.map(VideoVariant::id))
            assertEquals(1, player.startIndex)
            assertEquals(77L, player.resumeMs)
            assertEquals(102L, history.single().videoId)
            assertEquals("2", history.single().episode)
            assertEquals(listOf(101L to 24_000L, 102L to 100_000L), requests.map { it.videoId to it.positionMs })
            assertTrue(requests.all { it.authorization == "Bearer member-token" })
        }
    }

    @Test
    fun failedFinalPositionRetriesOnceWithTheNewSessionAfterRestart() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<ProgressRequest>()
        val player = ScriptedPlayer { first, _, progress ->
            progress(first, 10_000, 100_000)
            progress(first, 37_000, 100_000)
        }
        val directory = temporary.newFolder()
        runState(player, DesktopShelf(directory), requests, failUploads = true) {
            login(viewer, "original-token", remember = false)
            changeSync(true)
            open(1)
            await { !historyLoading && !loading && details != null }
            play(checkNotNull(details).videos.first(), 0)
        }
        assertEquals(listOf(ProgressRequest(101, 37_000, "Bearer original-token")), requests)

        runState(player, DesktopShelf(directory), requests) {
            login(viewer, "new-token", remember = false)
            await { !historyLoading }
            assertTrue(sync)
            assertNull(historyError)
            assertEquals(37_000L, history.single().positionMs)
            assertEquals(ProgressRequest(101, 37_000, "Bearer new-token"), requests.last())

            refreshHistoryNow()
            await { !historyLoading }
            assertNull(historyError)
            assertEquals(37_000L, history.single().positionMs)
        }
        assertEquals(2, requests.size)
    }

    @Test
    fun seekToStartReplacesEarlierProgressWithoutStartingUntouchedEpisodes() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<ProgressRequest>()
        val player = ScriptedPlayer { first, second, progress ->
            progress(first, 30_000, 100_000)
            progress(first, 0, 100_000)
            progress(second, 0, 100_000)
        }
        val shelf = DesktopShelf(temporary.newFolder())
        runState(player, shelf, requests) {
            login(viewer, "member-token", remember = false)
            changeSync(true)
            open(1)
            await { !loading && details != null }
            play(checkNotNull(details).videos.first(), 0)
        }

        assertEquals(listOf(101L to 0L), requests.map { it.videoId to it.positionMs })
        val saved = shelf.history(viewer.id).single()
        assertEquals(101L, saved.videoId)
        assertEquals(0L, saved.positionMs)
    }

    @Test
    fun pauseAndExitSyncThePlayingVideoEvenBeforeTheEngineReportsDuration() {
        val shelf = DesktopShelf(temporary.newFolder())
        shelf.setSyncEnabled(viewer.id, true)
        val requests = java.util.concurrent.CopyOnWriteArrayList<ProgressRequest>()
        val site = """[{"anime_id":1,"ep_title":"1","title":"Title","end_time":3,"duration":100,"date":1700000000}]"""
        val player = DesktopPlayback(resolve = { item, _ ->
            ResolvedVideoStream(item.url, "video/mp4", emptyMap(), runtimeMetadataResolved = true)
        })
        val frame = DesktopFrame()
        val preferences = DesktopPreferences()
        val engines = mutableListOf<HostEngine>()
        withSettingsWindow({
            player.session?.let { session ->
                DesktopPlayerLayer(session, frame, { emptyList() }, preferences, ContentContext(),
                    create = { HostEngine(it).also(engines::add) },
                    surface = { _, modifier -> Box(modifier) })
            }
        }) {
            runState(player, shelf, requests, siteHistory = site) {
                login(viewer, "member-token", remember = false)
                await { !historyLoading && history.isNotEmpty() }
                assertEquals(0L, history.single().videoId)
                open(1)
                await { !loading && details != null }
                play(checkNotNull(details).videos.first(), 0)
                await { player.session != null }
                try {
                    withTimeout(5_000) {
                        while (engines.firstOrNull()?.phase != VideoPhase.Playing) settle()
                    }
                    val engine = engines.single()
                    engine.state.value = engine.state.value.copy(positionMs = 17_000L, durationMs = 0L)
                    settle()
                    press(Key.Spacebar)
                    assertEquals(VideoPhase.Paused, engine.phase)
                    await { requests.any { it.videoId == 101L && it.positionMs == 17_000L } }
                    assertEquals(100_000L, shelf.history(viewer.id).single().durationMs)
                    press(Key.Spacebar)
                    engine.seekTo(26_000L)
                    settle()
                    assertEquals(VideoPhase.Playing, engine.phase)
                    val current = checkNotNull(player.session)
                    press(Key.Escape) // Hide the controls first.
                    assertTrue(current.finished.isActive)
                    press(Key.Escape)
                    assertTrue(current.finished.isCompleted)
                    assertEquals(26_000L, current.resume(current.initial))
                    await { player.session == null }
                    await { requests.last().positionMs == 26_000L }
                    assertEquals(101L, requests.last().videoId)
                } finally {
                    player.session?.finished?.cancel()
                }
            }
        }
    }

    @Test
    fun unknownDurationLastEpisodeStillFlushesThePreviousValidEpisode() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<ProgressRequest>()
        val player = ScriptedPlayer { first, second, progress ->
            progress(first, 40_001, 100_000)
            progress(second, 25, 0)
        }
        val shelf = DesktopShelf(temporary.newFolder())
        runState(player, shelf, requests) {
            login(viewer, "member-token", remember = false)
            changeSync(true)
            open(1)
            await { !loading && details != null }

            play(checkNotNull(details).videos.first(), 0)
            await { shelf.history(viewer.id).singleOrNull()?.videoId == 102L && requests.size == 1 }

            assertEquals(listOf(101L to 40_000L), requests.map { it.videoId to it.positionMs })
            assertEquals(102L, history.single().videoId)
            assertEquals(0L, history.single().durationMs)
        }
    }

    @Test
    fun enablingUploadsDoesNotSendThePositionLastRecordedWhilePaused() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<ProgressRequest>()
        val player = BlockingPlayer()
        val shelf = DesktopShelf(temporary.newFolder())
        runState(player, shelf, requests) {
            login(viewer, "member-token", remember = false)
            assertFalse(sync)
            open(1)
            await { !loading && details != null }
            play(checkNotNull(details).videos.first(), 0)
            withTimeout(5_000) { player.started.await() }
            player.emit(101, 12_000, 100_000)
            await { shelf.history(viewer.id).singleOrNull()?.positionMs == 12_000L }
            changeSync(true)
            player.emit(102, 31_000, 100_000)
            player.emit(101, 41_000, 100_000)
            await { requests.any { it.videoId == 102L } }
            assertEquals(listOf(102L to 31_000L), requests.map { it.videoId to it.positionMs })
            logout()
            player.firstCancelled.await()
        }
    }

    @Test
    fun passwordRotationKeepsPlaybackSyncingUntilTheSameViewerLogsInAgain() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<ProgressRequest>()
        val player = BlockingPlayer()
        val shelf = DesktopShelf(temporary.newFolder())
        runState(player, shelf, requests) {
            login(viewer, "original-token", remember = false)
            changeSync(true)
            open(1)
            await { !loading && details != null }
            play(checkNotNull(details).videos.first(), 0)
            withTimeout(5_000) { player.started.await() }
            player.emit(101, 12_000, 100_000)

            passwordChanged(sessionRevision, "rotated-token")
            assertFalse(player.firstCancelled.isCompleted)
            player.emit(101, 23_000, 100_000)
            player.emit(102, 31_000, 100_000)
            await { shelf.pending(viewer.id).count { it.sent } == 2 }
            assertFalse(player.firstCancelled.isCompleted)

            login(viewer, "new-login", remember = false)
            withTimeout(5_000) { player.firstCancelled.await() }
            assertTrue(sync)
            player.emit(101, 45_000, 100_000)
            player.emit(102, 56_000, 100_000)
        }

        assertEquals(listOf(
            ProgressRequest(101, 23_000, "Bearer rotated-token"),
            ProgressRequest(102, 31_000, "Bearer rotated-token"),
        ), requests)
        assertEquals(31_000L, shelf.history(viewer.id).single().positionMs)
    }

    @Test
    fun disabledOrCancelledPlaybackCannotSyncOrWriteForAGuest() = runBlocking {
        val requests = java.util.concurrent.CopyOnWriteArrayList<ProgressRequest>()
        val player = BlockingPlayer()
        val shelf = DesktopShelf(temporary.newFolder())
        runState(player, shelf, requests) {
            open(1)
            await { !loading && details != null }

            play(checkNotNull(details).videos.first(), 0)
            player.started.await()
            player.emit(101, 200, 1_000)
            await { shelf.history(0).singleOrNull()?.videoId == 101L }
            assertTrue(requests.isEmpty())

            login(viewer, "member-token", remember = false)
            player.firstCancelled.await()
            changeSync(true)
            open(1)
            await { !loading && details != null }
            play(checkNotNull(details).videos.first(), 0)
            player.startedAgain.await()
            logout()
            player.secondCancelled.await()
            player.emit(101, 700, 1_000)

            assertNull(profile)
            assertTrue(requests.isEmpty())
            assertTrue(shelf.history(viewer.id).isEmpty())
            assertEquals(listOf(101L), shelf.history(0).map(DesktopProgress::videoId))
            assertEquals(listOf(101L), history.map(DesktopProgress::videoId))
            assertFalse(sync)
        }
    }

    private suspend fun runState(
        player: DesktopVideoPlayer,
        shelf: DesktopShelf,
        requests: MutableList<ProgressRequest>,
        failUploads: Boolean = false,
        siteHistory: String = "[]",
        actions: suspend DesktopState.() -> Unit,
    ) = coroutineScope {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = when (request.url.encodedPath) {
                "/anime" -> "[]"
                "/anime/1" -> detailsJson()
                "/video/watch-history" -> if (request.url.queryParameter("offset") == "0") siteHistory else "[]"
                "/video/101", "/video/102" -> {
                    assertEquals("PUT", request.method)
                    requests += ProgressRequest(
                        request.url.pathSegments.last().toLong(),
                        request.bodyText().substringAfter("\"time\":").substringBefore(',').toLong() * 1_000,
                        request.header("Authorization"),
                    )
                    if (failUploads) throw IOException("offline")
                    "true"
                }
                else -> throw AssertionError("Unexpected request ${request.method} ${request.url.encodedPath}")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{\"response\":$response}".toResponseBody()).build()
        }.build()
        DesktopState(this, DesktopCatalog(YummyAnimeApi(client)), shelf, player, DesktopDownloads(this, temporary.newFolder())).run {
            start()
            actions()
        }
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(5_000) {
        while (!predicate()) delay(1)
    }

    private fun detailsJson() = """{"anime_id":1,"title":"Title","videos":[
        {"video_id":101,"number":"1","duration":100,"iframe_url":"https://media.invalid/101.mp4","data":{"player":"Player","dubbing":"Voice"}},
        {"video_id":102,"number":"2","duration":100,"iframe_url":"https://media.invalid/102.mp4","data":{"player":"Player","dubbing":"Voice"}}
    ]}"""

    private fun okhttp3.Request.bodyText(): String {
        val buffer = okio.Buffer()
        checkNotNull(body).writeTo(buffer)
        return buffer.readUtf8()
    }

    private data class ProgressRequest(val videoId: Long, val positionMs: Long, val authorization: String?)

    private class ScriptedPlayer(
        private val script: (VideoVariant, VideoVariant, (VideoVariant, Long, Long) -> Unit) -> Unit,
    ) : DesktopVideoPlayer {
        override var completedVideoId: Long? = null
        var onStart: (Long) -> Unit = {}
        lateinit var episodes: List<VideoVariant>
        var startIndex = -1
        var resumeMs = -1L

        override suspend fun playEpisodes(title: String, playback: DesktopEpisodePlayback, resumeMs: Long, onProgress: (VideoVariant, Long, Long) -> Unit) {
            episodes = playback.queue.episodes
            startIndex = playback.queue.startIndex
            onStart(episodes[startIndex].id)
            this.resumeMs = resumeMs
            script(episodes.first(), episodes.last(), onProgress)
        }

        override suspend fun playRecordings(
            queue: DesktopRecordingQueue, resumeMs: Long, onProgress: (DesktopDownloads.Recording, Long, Long) -> Unit,
        ) = error("Unexpected local queue")
    }

    private class BlockingPlayer : DesktopVideoPlayer {
        val started = CompletableDeferred<Unit>()
        val startedAgain = CompletableDeferred<Unit>()
        val firstCancelled = CompletableDeferred<Unit>()
        val secondCancelled = CompletableDeferred<Unit>()
        private var calls = 0
        private var callback: ((VideoVariant, Long, Long) -> Unit)? = null
        private var episodes: List<VideoVariant> = emptyList()

        override suspend fun playEpisodes(title: String, playback: DesktopEpisodePlayback, resumeMs: Long, onProgress: (VideoVariant, Long, Long) -> Unit) {
            episodes = playback.queue.episodes
            callback = onProgress
            val call = ++calls
            if (call == 1) started.complete(Unit) else startedAgain.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                if (call == 1) firstCancelled.complete(Unit)
                else secondCancelled.complete(Unit)
            }
        }

        fun emit(videoId: Long, positionMs: Long, durationMs: Long) {
            callback?.invoke(episodes.first { it.id == videoId }, positionMs, durationMs)
        }

        override suspend fun playRecordings(
            queue: DesktopRecordingQueue, resumeMs: Long, onProgress: (DesktopDownloads.Recording, Long, Long) -> Unit,
        ) = error("Unexpected local queue")
    }

    private companion object {
        val viewer = UserProfile(42, "Viewer", "")
    }
}
