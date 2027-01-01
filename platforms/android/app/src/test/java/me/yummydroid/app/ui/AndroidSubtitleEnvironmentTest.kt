package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.app.Activity
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.SubtitleView
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@androidx.annotation.OptIn(UnstableApi::class)
class AndroidSubtitleEnvironmentTest : RobolectricComposeFixture() {
    private val video = VideoVariant(
        1L, 1, "Local", dubbing = "Studio", episode = "1", url = "file:///episode.mp4",
        index = 1, durationSeconds = 120, views = 0,
    )
    private val picker = DocumentPicker()
    private val format = Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).setLanguage("en").build()
    private val track = SubtitleOption(
        Tracks.Group(TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(false)),
        0, "English commentary", "en", selectionFlags = 0, key = "commentary:0",
    )
    private lateinit var player: ExoPlayer
    private lateinit var host: SubtitleView
    private var originalLayers = 0
    private var selected by mutableStateOf(SUBTITLE_OFF_KEY)
    private var resumes = 0

    @Test
    fun offlineImportReplacesTheEmbeddedTrackAndCanBeReselectedWithoutReopeningThePicker() {
        val uri = Uri.parse("content://subtitles.test/document/7")
        Robolectric.buildContentProvider(LocalSubtitleSelectionTest.SubtitleDocuments::class.java)
            .create(requireNotNull(uri.authority)).get().displayName = " Episode.vtt "
        shadowOf(RuntimeEnvironment.getApplication().contentResolver).registerInputStreamSupplier(uri) {
            "WEBVTT\n\n00:00:00.000 --> 00:00:05.000\nOpening\n\n".byteInputStream()
        }
        showPlayer(playing = true)
        openTracks()
        compose.onNodeWithText("Search OpenSubtitles").assertDoesNotExist()
        choose(track.label)
        assertEmbeddedTrack()
        openTracks()
        compose.onNodeWithText(track.label).assertIsSelected()
        choose("Open subtitle file")
        compose.runOnIdle {
            assertFalse(player.playWhenReady)
            picker.finish(uri)
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Open subtitle file").fetchSemanticsNodes().isEmpty()
        }
        compose.runOnIdle {
            assertEquals(1, resumes)
            assertTrue(player.playWhenReady)
            assertEquals(SUBTITLE_OFF_KEY, selected)
            assertTrue(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
            assertTrue(player.trackSelectionParameters.overrides.isEmpty())
            assertEquals(originalLayers + 1, host.childCount)
            assertIs<SubtitleView>(host.getChildAt(originalLayers))
        }
        openTracks()
        compose.onNodeWithText("Episode.vtt").assertIsSelected()
        choose(track.label)
        assertEmbeddedTrack()
        openTracks()
        choose("Episode.vtt")
        compose.runOnIdle {
            assertEquals(1, picker.launches)
            assertEquals(originalLayers + 1, host.childCount)
        }
        openTracks()
        choose("Off")
        compose.runOnIdle {
            assertEquals(originalLayers, host.childCount)
            assertEquals(SUBTITLE_OFF_KEY, selected)
        }
        openTracks()
        compose.onNodeWithText("Off").assertIsSelected()
    }

    @Test
    fun cancelledAndRejectedSelectionsKeepThePausedTrackAndAllowAnotherAttempt() {
        showPlayer(playing = false)
        openTracks()
        choose(track.label)
        openTracks()
        choose("Open subtitle file")
        compose.runOnIdle { picker.finish(null) }
        compose.onNodeWithText(track.label).assertIsSelected()
        compose.onNodeWithText("Could not open subtitles.", substring = true).assertDoesNotExist()
        choose("Open subtitle file")
        compose.runOnIdle { picker.finish(Uri.parse("file:///outside-the-picker.srt")) }
        awaitText("Could not open subtitles. Choose an SRT, VTT, ASS or SSA file up to 2 MB.")
        compose.onNodeWithText(track.label).assertIsSelected()
        choose("Open subtitle file")
        compose.runOnIdle { picker.finish(null) }
        compose.onNodeWithText("Could not open subtitles.", substring = true).assertDoesNotExist()
        assertEmbeddedTrack()
        compose.runOnIdle {
            assertEquals(3, picker.launches)
            assertEquals(0, resumes)
            assertFalse(player.playWhenReady)
        }
    }

    @Test
    fun siteAndExternalVideoActionsSendOnlyMeaningfulLinksToTheBrowser() {
        val launches = mutableListOf<Intent>()
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        context.openUrl("   ")
        context.openExternalVideo(video)
        assertTrue(launches.isEmpty())
        context.openUrl("  https://accounts.example.test/recover  ")
        context.openExternalVideo(video.copy(player = "YouTube", url = "https://youtu.be/m5CO8P0E-RM"))
        assertEquals(listOf(Intent.ACTION_VIEW, Intent.ACTION_VIEW), launches.map { it.action })
        assertEquals(
            listOf("https://accounts.example.test/recover", "https://www.youtube.com/watch?v=m5CO8P0E-RM"),
            launches.map { it.dataString },
        )
    }

    private fun openTracks() {
        compose.onNodeWithText("Tracks").performClick()
        compose.onNodeWithText("Subtitles").assertExists()
    }

    private fun choose(text: String) {
        compose.onNodeWithText(text).performScrollTo().performClick()
    }

    private fun assertEmbeddedTrack() {
        compose.runOnIdle {
            assertEquals(track.subtitleOptionIdentity(), selected)
            assertFalse(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
            assertEquals(track.group.mediaTrackGroup, player.trackSelectionParameters.overrides.keys.single())
            assertEquals(originalLayers, host.childCount)
        }
    }

    private fun showPlayer(playing: Boolean) {
        setEnglishContent(LocalActivityResultRegistryOwner provides picker) {
            val context = LocalContext.current
            player = remember { ExoPlayer.Builder(context).build().apply { playWhenReady = playing } }
            val cast = remember { PlayerCastSession.localOnly(player) }
            val view = remember {
                inflateYummyPlayerView(context).also {
                    host = requireNotNull(it.subtitleView)
                    originalLayers = host.childCount
                }
            }
            DisposableEffect(player) {
                onDispose {
                    cast.release()
                    player.release()
                }
            }
            val state = PlayerControllerState(
                player = player, playbackPlayer = player, castSession = cast, isRemotePlayback = false,
                stream = ResolvedVideoStream(video.url, null, emptyMap()), animeTitle = "Night Train",
                currentVideo = video, isLocalPlayback = true, groups = emptyMap(),
                voiceOptions = emptyList(), selectedKey = null, sourceOptions = emptyList(), selectedSourceKey = null,
                previousVideo = null, nextVideo = null, allowSubscription = false, subscriptionActive = false,
                qualityOptions = emptyList(), selectedQualityKey = null, subtitleOptions = listOf(track),
                subtitlesLoading = false, selectedSubtitleKey = selected, canUsePictureInPicture = false,
                settings = AppSettings(), texts = defaultPlayerControlTexts,
            )
            val binding = PlayerControllerBinding(
                state = state, onToggleSubscription = {}, onSelectedQualityKeyChange = {},
                onSelectedSubtitleKeyChange = { selected = it }, onCastSelection = { _, _ -> },
                onEnterPictureInPicture = {}, onSettingsChange = {}, onBack = {},
                onRequestPlay = { resumes++; player.play() }, onPausePlayback = player::pause,
            )
            val menu = checkNotNull(rememberSubtitleTools(binding, view, offline = true))
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                Button(onClick = menu.open, modifier = Modifier.popupAnchor(menu.anchor)) { Text("Tracks") }
            }
        }
    }

    private class DocumentPicker : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry get() = this
        private var pending: Int? = null
        var launches = 0
            private set

        override fun <I, O> onLaunch(
            requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
        ) {
            assertIs<OpenSubtitleDocument>(contract)
            assertEquals(listOf("*/*"), assertIs<Array<*>>(input).toList())
            assertNull(pending)
            pending = requestCode
            launches++
        }

        fun finish(uri: Uri?) {
            val code = checkNotNull(pending)
            pending = null
            val result = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            assertTrue(dispatchResult(code, result, Intent().setData(uri)))
        }
    }
}
