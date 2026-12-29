package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.data.VideoVariant
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
@androidx.annotation.OptIn(UnstableApi::class)
class SubtitlePlaybackContinuityTest {
    @get:Rule val compose = createComposeRule()

    private val players = mutableListOf<ExoPlayer>()
    private var video by mutableStateOf(
        VideoVariant(1, 10, "Local", dubbing = "Voice", episode = "1", url = "file:///720.mp4",
            index = 1, durationSeconds = 120, views = 0),
    )

    private fun newPlayer(): ExoPlayer {
        val context = RuntimeEnvironment.getApplication()
        return ExoPlayer.Builder(context, SubtitleDelayRenderersFactory(context)).build().also { players += it }
    }

    @After
    fun releasePlayers() {
        players.forEach { it.release() }
    }

    @Test
    fun importedFileAndDelayFollowTheVideoAcrossQualityAndPlayerChanges() {
        val first = newPlayer()
        val replacement = newPlayer()
        var player by mutableStateOf(first)
        lateinit var session: SubtitleToolsSession<androidx.media3.extractor.text.Subtitle>
        val file = LocalSubtitleFile(
            "local.srt",
            parseLocalSubtitle("1\n00:00:02,000 --> 00:00:04,000\nHello\n\n".encodeToByteArray(), "local.srt"),
        )
        compose.setContent { session = rememberSubtitleToolsSession(video, player) }
        compose.runOnIdle {
            session.file = file
            session.fileSelected = true
            session.changeDelay(-400)
            video = video.copy(id = 2, url = "file:///1080.mp4")
        }
        compose.runOnIdle {
            assertSame(file, session.file)
            assertEquals(-400, first.subtitleRenderers().single().delayMs)
            player = replacement
        }
        compose.runOnIdle {
            assertSame(file, session.file)
            assertTrue(session.fileSelected)
            assertEquals(0, first.subtitleRenderers().single().delayMs)
            assertEquals(-400, replacement.subtitleRenderers().single().delayMs)
            video = video.copy(id = 2, episode = "2")
        }
        compose.runOnIdle {
            assertNull(session.file)
            assertFalse(session.fileSelected)
            assertEquals(0, session.delayMs)
            assertEquals(0, replacement.subtitleRenderers().single().delayMs)
        }
    }

    @Test
    fun chosenLanguageReturnsAfterMissingTracksAndNewFormatIds() {
        val player = newPlayer()
        val english = track("en", "English", "a")
        val spanish = track("es", "Spanish", "b")
        val replacement = track("es", "Español", "c")
        var options by mutableStateOf(listOf(english, spanish))
        var url by mutableStateOf("file:///720.mp4")
        lateinit var selection: NativePlayerSubtitleSelection
        compose.setContent {
            selection = rememberNativePlayerSubtitleSelection(video, url, player, options)
        }
        compose.runOnIdle { selection.onControllerSelectedKeyChanged(spanish.subtitleOptionIdentity()) }
        compose.runOnIdle {
            assertEquals(spanish.subtitleOptionIdentity(), selection.selectedKey)
            url = "file:///1080.mp4"
            video = video.copy(id = 2)
            options = emptyList()
            selection.onSelectedKeyChanged(SUBTITLE_OFF_KEY)
        }
        compose.runOnIdle {
            assertEquals(SUBTITLE_OFF_KEY, selection.selectedKey)
            options = listOf(english)
            selection.onSelectedKeyChanged(english.key)
        }
        compose.runOnIdle {
            assertTrue(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
            options = listOf(english, replacement)
        }
        compose.runOnIdle {
            assertEquals(replacement.subtitleOptionIdentity(), selection.selectedKey)
            assertEquals(replacement.group.mediaTrackGroup, player.trackSelectionParameters.overrides.keys.single())
        }
    }

    @Test
    fun explicitOffSurvivesAReplacementPlayerAndDefaultTrackEventUntilTheVideoChanges() {
        val english = track("en", "English", "a")
        var player by mutableStateOf(newPlayer())
        lateinit var selection: NativePlayerSubtitleSelection
        compose.setContent {
            selection = rememberNativePlayerSubtitleSelection(video, video.url, player, listOf(english))
        }
        compose.runOnIdle { selection.onControllerSelectedKeyChanged(SUBTITLE_OFF_KEY) }
        compose.runOnIdle {
            assertTrue(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
            player = newPlayer()
            video = video.copy(id = 2, url = "file:///fallback.mp4")
        }
        compose.runOnIdle {
            assertTrue(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
            selection.onSelectedKeyChanged(english.key)
        }
        compose.runOnIdle {
            assertEquals(SUBTITLE_OFF_KEY, selection.selectedKey)
            assertTrue(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
            video = video.copy(animeId = 20)
        }
        compose.runOnIdle {
            assertEquals(english.subtitleOptionIdentity(), selection.selectedKey)
            assertFalse(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
        }
    }

    @Test
    fun lateEventsAndChoicesFromThePreviousStreamCannotOverrideTheCurrentSelection() {
        val english = track("en", "English", "a")
        val spanish = track("es", "Spanish", "b")
        val player = newPlayer()
        lateinit var selection: NativePlayerSubtitleSelection
        lateinit var old: NativePlayerSubtitleSelection
        compose.setContent {
            selection = rememberNativePlayerSubtitleSelection(video, video.url, player, listOf(english, spanish))
        }
        compose.runOnIdle {
            old = selection
            video = video.copy(url = "file:///replacement.mp4")
        }
        compose.runOnIdle {
            old.onSelectedKeyChanged(spanish.key)
            old.onControllerSelectedKeyChanged(SUBTITLE_OFF_KEY)
            selection.onControllerSelectedKeyChanged("missing-key")
        }
        compose.runOnIdle {
            assertEquals(english.subtitleOptionIdentity(), selection.selectedKey)
            selection.onControllerSelectedKeyChanged(spanish.key)
        }
        compose.runOnIdle {
            assertEquals(spanish.subtitleOptionIdentity(), selection.selectedKey)
            old = selection
            video = video.copy(episode = "2")
        }
        compose.runOnIdle {
            old.onSelectedKeyChanged(spanish.key)
            old.onControllerSelectedKeyChanged(SUBTITLE_OFF_KEY)
        }
        compose.runOnIdle {
            assertEquals(english.subtitleOptionIdentity(), selection.selectedKey)
            assertEquals(english.group.mediaTrackGroup, player.trackSelectionParameters.overrides.keys.single())
        }
    }

    @Test
    fun externalSelectionWaitsForItsReplacementInsteadOfSwitchingToMatchingEmbeddedTrack() {
        val embedded = track("en", "English", "a")
        val external = track("en", "English", "external-subtitle:old")
        val replacement = track("en", "English", "external-subtitle:new")
        var options by mutableStateOf(listOf(embedded, external))
        var player by mutableStateOf(newPlayer())
        lateinit var selection: NativePlayerSubtitleSelection
        compose.setContent {
            selection = rememberNativePlayerSubtitleSelection(video, video.url, player, options)
        }
        compose.runOnIdle { selection.onControllerSelectedKeyChanged(external.subtitleOptionIdentity()) }
        compose.runOnIdle {
            assertEquals(external.subtitleOptionIdentity(), selection.selectedKey)
            player = newPlayer()
            options = listOf(embedded)
        }
        compose.runOnIdle {
            assertEquals(SUBTITLE_OFF_KEY, selection.selectedKey)
            assertTrue(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
            options = listOf(embedded, replacement)
        }
        compose.runOnIdle {
            assertEquals(replacement.subtitleOptionIdentity(), selection.selectedKey)
            assertEquals(replacement.group.mediaTrackGroup, player.trackSelectionParameters.overrides.keys.single())
        }
    }

    private fun track(language: String, label: String, id: String): SubtitleOption {
        val format = Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).setId(id).setLanguage(language).build()
        val group = Tracks.Group(TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(false))
        return SubtitleOption(group, 0, label, language, selectionFlags = 0, key = "$id:$language:$label:0")
    }
}
