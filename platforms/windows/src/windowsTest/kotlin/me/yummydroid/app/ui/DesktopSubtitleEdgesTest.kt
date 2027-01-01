package me.yummydroid.app.ui

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import com.sun.jna.Memory
import com.sun.jna.Pointer
import java.io.File
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.ui.DesktopSubtitleAvailabilityTest.OpeningControls
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

class DesktopSubtitleEdgesTest {
    private val video = VideoVariant(
        34, 20, "Player", dubbing = "Voice", episode = "3", url = "https://player.test/3",
        index = 3, durationSeconds = 120, views = 0,
    )
    private val track = ResolvedSubtitleTrack(
        "https://cdn.test/signs.vtt", "Signs", "en", headers = mapOf("Referer" to video.url),
    )
    private val session = SubtitleToolsSession<SubtitleDocument>()
    private val offline = mutableStateOf(false)
    private val active = mutableStateOf<Attempt?>(null)
    private lateinit var showMenu: () -> Unit
    private val requests = CopyOnWriteArrayList<Pair<String, String?>>()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests.add(request.url.toString() to request.header("Referer"))
        val text = "WEBVTT\n\n00:00:00.000 --> 00:00:03.000\nOpening credits\n"
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(text.toResponseBody()).build()
    }.build()

    @Test
    fun changingQualityReattachesTheCaptionAndOfflineSelectionOnlyOffersEmbeddedTracks() = withPlayer {
        selectPageCaption()
        val replacement = changeQuality(720)
        waitForTrack(replacement.api.documentId)
        assertEquals(listOf(track.uri to video.url), requests.toList())
        assertTrue(replacement.api.documents.single().contains("Opening credits"))
        openMenu()
        assertTrue(option(track.label).config[SemanticsProperties.Selected])
        assertFalse(shows(replacement.api.documentId.toString()))

        offline.value = true
        settle()
        assertFalse(shows(track.label))
        assertFalse(shows(R.string.open_subtitles_search))
        choose("Dialogue")
        waitForTrack(7)
        assertEquals(SubtitleTrackIdentity("7", null, "Dialogue"), session.choice)
        openMenu()
        assertTrue(option("Dialogue").config[SemanticsProperties.Selected])
        press(Key.Escape)
        assertFalse(session.open)
    }

    @Test
    fun aRejectedCaptionIsReportedOnFirstReopenAndCanBeRetriedWithoutAnotherDownload() = withPlayer {
        selectPageCaption()
        val replacement = changeQuality(1080, reject = true)
        waitForTrack(-1)
        assertEquals(SubtitleChoice.Off, session.choice)
        assertFalse(session.open)
        openMenu()
        assertTrue(shows(R.string.subtitle_track_error))
        assertFalse(shows(R.string.subtitle_file_error))
        assertTrue(option(russianText(R.string.ui_off)).config[SemanticsProperties.Selected])

        replacement.api.reject = false
        choose(track.label)
        waitForTrack(replacement.api.documentId)
        assertNull(session.error)
        assertFalse(session.open)
        assertEquals(listOf(track.uri to video.url), requests.toList())
        openMenu()
        assertTrue(option(track.label).config[SemanticsProperties.Selected])
        assertFalse(shows(R.string.subtitle_track_error))
    }

    @Test
    fun aRejectedLocalDocumentStaysAvailableToRetryOffline() = withPlayer {
        offline.value = true
        val bytes = "1\n00:00:01,000 --> 00:00:02,000\nLocal text\n".encodeToByteArray()
        session.file = SubtitleFile("Saved.srt", decodeSubtitleDocument(bytes, "Saved.srt"))
        openMenu()
        choose("Saved.srt")
        assertTrue(session.fileSelected)
        val replacement = changeQuality(720, reject = true)
        waitForTrack(-1)
        openMenu()
        assertEquals(SubtitleFailure.File, session.error)
        assertFalse(shows(R.string.subtitle_track_error))
        replacement.api.reject = false
        choose("Saved.srt")
        waitForTrack(replacement.api.documentId)
        assertTrue(replacement.api.documents.single().contains("Local text"))
        assertTrue(session.fileSelected)
        assertNull(session.error)
        assertTrue(requests.isEmpty())
    }

    private suspend fun SettingsTestWindow.selectPageCaption() {
        openMenu()
        choose(track.label)
        assertEquals(SubtitleTrackIdentity(track.uri, "en", track.label, external = true), session.choice)
        assertFalse(session.open)
    }

    private fun withPlayer(test: suspend SettingsTestWindow.() -> Unit) {
        try {
            withSettingsWindow({
                active.value?.let { player ->
                    val open = rememberDesktopSubtitleTools(
                        video, "Title", AppSettings(), player.controls, player.input, offline.value,
                        listOf(track), session, null,
                    )
                    SideEffect { showMenu = checkNotNull(open) }
                }
            }) {
                changeQuality(360)
                test()
            }
        } finally {
            active.value?.controls?.engine?.close()
        }
    }

    private class Attempt(val input: VideoInput, val api: CaptionApi, val controls: OpeningControls)

    private suspend fun SettingsTestWindow.changeQuality(height: Int, reject: Boolean = false): Attempt {
        val input = VideoInput("https://media.test/$height.mp4", targetHeight = height)
        val api = CaptionApi(documentId = height + 1, reject = reject)
        val engine = WindowsVlcEngine(input, mediaClient = client) { api }
        val next = Attempt(input, api, OpeningControls(engine))
        active.value?.controls?.engine?.close()
        active.value = next
        engine.pause()
        withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Paused } }
        settle()
        return next
    }

    private suspend fun SettingsTestWindow.waitForTrack(id: Int) {
        val engine = checkNotNull(active.value).controls.engine
        withTimeout(5_000) {
            while (engine.state.value.subtitleId != id) settle()
        }
        settle()
        assertEquals(VideoPhase.Paused, engine.state.value.phase)
    }

    private suspend fun SettingsTestWindow.openMenu() {
        showMenu()
        settle()
    }

    private fun SettingsTestWindow.option(label: String) = nodes().single { node ->
        SemanticsProperties.Selected in node.config && node.testSubtree().any { it.hasTestLabel(label) }
    }

    private suspend fun SettingsTestWindow.choose(label: String) {
        assertTrue(checkNotNull(option(label).config[SemanticsActions.OnClick].action).invoke())
        withTimeout(5_000) {
            do { settle() } while (session.busy)
        }
    }
}

/** Paused input exposing one embedded track and a decoder-specific ID for an added document. */
private class CaptionApi(val documentId: Int, @Volatile var reject: Boolean) : WindowsVlcApi {
    private var selected = 7
    val documents = CopyOnWriteArrayList<String>()

    override fun libvlc_media_player_add_slave(player: Pointer, type: Int, uri: String, select: Byte): Int {
        if (reject) return -1
        documents.add(File(URI(uri)).readText())
        selected = documentId
        return 0
    }

    // Two libvlc_track_description_t records on Windows x64, followed by the UTF-8 track name.
    override fun libvlc_video_get_spu_description(player: Pointer) = Memory(64).apply {
        clear()
        setInt(0, 7)
        setString(48, "Dialogue", "UTF-8")
        setPointer(8, share(48))
        if (documents.isNotEmpty()) {
            setPointer(16, share(24))
            setInt(24, documentId)
        }
    }
    override fun libvlc_track_description_list_release(tracks: Pointer) = (tracks as Memory).close()
    override fun libvlc_video_get_size(player: Pointer, index: Int, width: IntArray, height: IntArray) = -1
    override fun libvlc_video_get_spu(player: Pointer) = selected
    override fun libvlc_video_set_spu(player: Pointer, id: Int): Int {
        selected = id
        return 0
    }

    override fun libvlc_get_version() = "3.0"
    override fun libvlc_new(argc: Int, argv: Array<String>) = Pointer(1)
    override fun libvlc_release(instance: Pointer) = Unit
    override fun libvlc_media_new_location(instance: Pointer, location: String) = instance
    override fun libvlc_media_new_path(instance: Pointer, path: String) = instance
    override fun libvlc_media_add_option(media: Pointer, option: String) = Unit
    override fun libvlc_media_release(media: Pointer) = Unit
    override fun libvlc_media_player_new_from_media(media: Pointer) = media
    override fun libvlc_media_player_play(player: Pointer) = 0
    override fun libvlc_media_player_can_pause(player: Pointer) = 1
    override fun libvlc_media_player_set_pause(player: Pointer, paused: Int) = Unit
    override fun libvlc_media_player_next_frame(player: Pointer) = Unit
    override fun libvlc_media_player_stop(player: Pointer) = Unit
    override fun libvlc_media_player_release(player: Pointer) = Unit
    override fun libvlc_media_player_event_manager(player: Pointer) = player
    override fun libvlc_event_attach(manager: Pointer, type: Int, callback: WindowsVlcApi.Event, data: Pointer?) = 0
    override fun libvlc_event_detach(manager: Pointer, type: Int, callback: WindowsVlcApi.Event, data: Pointer?) = Unit
    override fun libvlc_media_player_get_state(player: Pointer) = 4
    override fun libvlc_media_player_get_time(player: Pointer) = 0L
    override fun libvlc_media_player_get_length(player: Pointer) = 120_000L
    override fun libvlc_media_player_is_seekable(player: Pointer) = 1
    override fun libvlc_media_player_set_time(player: Pointer, time: Long) = Unit
    override fun libvlc_media_player_set_rate(player: Pointer, rate: Float) = 0
    override fun libvlc_audio_get_volume(player: Pointer) = 100
    override fun libvlc_audio_set_volume(player: Pointer, volume: Int) = 0
    override fun libvlc_video_set_spu_delay(player: Pointer, microseconds: Long) = 0
    override fun libvlc_video_set_callbacks(
        player: Pointer, lock: WindowsVlcApi.Lock, unlock: Pointer?, display: WindowsVlcApi.Display, opaque: Pointer?,
    ) = Unit
    override fun libvlc_video_set_format_callbacks(player: Pointer, format: WindowsVlcApi.Format, cleanup: WindowsVlcApi.Cleanup) = Unit
}
