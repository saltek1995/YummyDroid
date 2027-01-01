package me.yummydroid.app.ui

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.VideoVariant
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopAutomaticMarksTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun positiveProgressMarksWatchingOnceAndKeepsAnExistingWatchedStatus() = runBlocking {
        val settings = AppSettings(autoMarkWatchingOnPlayback = true)
        assertTrue(play(settings, position = 0).isEmpty())
        assertEquals(listOf(UserAnimeListMark.Watching), play(settings))
        assertTrue(play(settings, initial = UserAnimeListMark.Watched).isEmpty())
    }

    @Test
    fun onlyANaturalEndOfTheReleasedFinalEpisodeMarksWatched() = runBlocking {
        val settings = AppSettings(autoMarkWatchedOnCompletedFinalEpisode = true)
        assertTrue(play(settings, episode = 1, ended = true).isEmpty())
        assertTrue(play(settings, position = 100_000).isEmpty())
        assertEquals(listOf(UserAnimeListMark.Watched), play(settings, ended = true))
        assertEquals(
            listOf(UserAnimeListMark.Watching, UserAnimeListMark.Watched),
            play(settings.copy(autoMarkWatchingOnPlayback = true), ended = true),
        )
    }

    @Test
    fun defaultsAndGuestPlaybackLeaveListsAlone() = runBlocking {
        assertTrue(play(AppSettings(), ended = true).isEmpty())
        val enabled = AppSettings(autoMarkWatchingOnPlayback = true, autoMarkWatchedOnCompletedFinalEpisode = true)
        assertTrue(play(enabled, member = false, ended = true).isEmpty())
    }

    private fun markResponse(
        request: Request,
        member: Boolean,
        initial: UserAnimeListMark,
        writes: MutableList<UserAnimeListMark>,
    ): String {
        assertTrue(member)
        assertEquals("Bearer member-token", request.header("Authorization"))
        return when (request.method) {
            "GET" -> """{"list":${(writes.lastOrNull() ?: initial).id}}"""
            "PUT" -> {
                val buffer = Buffer().also { checkNotNull(request.body).writeTo(it) }
                val id = Json.parseToJsonElement(buffer.readUtf8()).jsonObject.getValue("list").jsonPrimitive.int
                writes += checkNotNull(UserAnimeListMark.fromId(id))
                "{}"
            }
            else -> throw AssertionError(request.method)
        }
    }

    private suspend fun play(
        settings: AppSettings,
        member: Boolean = true,
        initial: UserAnimeListMark = UserAnimeListMark.Planned,
        episode: Int = 2,
        ended: Boolean = false,
        position: Long = if (ended) 100_000 else 5_000,
    ): List<UserAnimeListMark> = withTimeout(5_000) {
        val writes = CopyOnWriteArrayList<UserAnimeListMark>()
        val api = offlineCommunityApi { request ->
            when (request.url.encodedPath) {
                "/anime", "/video/watch-history" -> "[]"
                "/anime/1" -> """{"anime_id":1,"title":"Title","anime_status":{"title":"released"},"videos":[
                    {"video_id":101,"number":"1","duration":100,"iframe_url":"https://media.invalid/101.mp4","data":{"player":"Player","dubbing":"Voice"}},
                    {"video_id":102,"number":"2","duration":100,"iframe_url":"https://media.invalid/102.mp4","data":{"player":"Player","dubbing":"Voice"}}
                ]}"""
                "/anime/1/list" -> markResponse(request, member, initial, writes)
                else -> throw AssertionError(request.url)
            }
        }
        val player = object : DesktopVideoPlayer {
            override var completedVideoId: Long? = null
            var played = false

            override suspend fun playEpisodes(
                title: String, playback: DesktopEpisodePlayback, resumeMs: Long,
                onProgress: (VideoVariant, Long, Long) -> Unit,
            ) {
                val current = playback.queue.episodes[playback.queue.startIndex]
                assertEquals(episode.toString(), current.episode)
                played = true
                onProgress(current, position / 2, 100_000)
                onProgress(current, position, 100_000)
                if (ended) completedVideoId = current.id
            }

            override suspend fun playRecordings(
                queue: DesktopRecordingQueue, resumeMs: Long, onProgress: (DesktopDownloads.Recording, Long, Long) -> Unit,
            ) = error("Unexpected recording")
        }
        // Keep the observer alive until playback and all writes in the state scope have settled.
        val owner = this
        var observer: Job? = null
        try {
            coroutineScope {
                val state = DesktopState(
                    this, DesktopCatalog(api), DesktopShelf(temporary.newFolder()), player,
                    DesktopDownloads(this, temporary.newFolder()),
                )
                state.start()
                if (member) {
                    state.login(UserProfile(42, "Viewer", ""), "member-token", remember = false)
                    val edits = checkNotNull(state.accountEdits)
                    observer = owner.launch { edits.observe() }
                    while (edits.state.loading) delay(1)
                }
                state.saveSettings(settings)
                state.open(1)
                while (state.loading || state.details == null) delay(1)
                state.play(checkNotNull(state.details).videos[episode - 1], 0)
            }
        } finally {
            observer?.cancelAndJoin()
        }
        assertTrue(player.played)
        writes.toList()
    }
}
