package me.yummydroid.app.ui

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.test.utils.FakeClock
import androidx.media3.test.utils.FakeRenderer
import androidx.media3.test.utils.TestExoPlayerBuilder
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.data.ResolvedVideoStream
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
@androidx.annotation.OptIn(UnstableApi::class)
class SubtitleToolsTest {
    @Test
    fun trackSearchSupportsLabelsLanguageCodesAndTranslatedNames() {
        assertTrue(matchesSubtitleQuery("Main commentary", null, " COMMEN ", Locale.ENGLISH))
        assertTrue(matchesSubtitleQuery("Track 2", "es-MX", "es-mx", Locale.ENGLISH))
        assertTrue(matchesSubtitleQuery("Track 2", "es-MX", "Español", Locale.ENGLISH))
        assertTrue(matchesSubtitleQuery("Track 2", "es-MX", "Spanish", Locale.ENGLISH))
        assertFalse(matchesSubtitleQuery("Main commentary", null, "English", Locale.ENGLISH))
    }

    @Test
    fun pickerIsLocalAndInvalidOrOversizedDocumentsAreRejected() {
        val intent = OpenSubtitleDocument().createIntent(RuntimeEnvironment.getApplication(), arrayOf("*/*"))
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertTrue(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
        assertFailsWith<IllegalArgumentException> { byteArrayOf().inputStream().readSubtitleBytes() }
        assertFailsWith<IllegalArgumentException> {
            ByteArray(MAX_LOCAL_SUBTITLE_BYTES + 1).inputStream().readSubtitleBytes()
        }
        assertFailsWith<IllegalArgumentException> { parseLocalSubtitle("empty".encodeToByteArray(), "empty.srt") }
    }

    @Test
    fun localFileCuesRespectBothDelayDirectionsAndSeeks() {
        val formats = mapOf(
            "local.srt" to "1\n00:00:02,000 --> 00:00:04,000\nHello\n\n",
            "local.vtt" to "WEBVTT\n\n00:00:02.000 --> 00:00:04.000\nHello\n\n",
            "local.ass" to "[Script Info]\nScriptType: v4.00+\n[Events]\n" +
                "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
                "Dialogue: 0,0:00:02.00,0:00:04.00,Default,,0,0,0,,Hello\n",
        )
        for ((name, body) in formats) {
            val subtitle = parseLocalSubtitle(body.encodeToByteArray(), name)
            fun at(ms: Long, delayMs: Int) = subtitle.getCues(subtitlePositionUs(ms * 1_000L, delayMs))
            assertTrue(at(2_500, 1_000).isEmpty(), name)
            assertEquals("Hello", at(3_100, 1_000).single().text.toString(), name)
            assertTrue(at(3_100, -1_000).isEmpty(), name)
            assertEquals("Hello", at(1_100, -1_000).single().text.toString(), name)
        }
    }

    @Test
    fun nativeRendererMovesCuesBothWaysWithoutSeekingAudioOrExtendingTheEpisode() {
        val context = RuntimeEnvironment.getApplication()
        val audioFile = File.createTempFile("subtitle-track", ".m4a")
        val captionFile = File.createTempFile("subtitle-track", ".vtt")
        val clock = FakeClock(false)
        val audio = FakeRenderer(C.TRACK_TYPE_AUDIO)
        val cues = mutableListOf<String>()
        val text = DelayedTextRenderer(TextRenderer(object : TextOutput {
            override fun onCues(cueGroup: CueGroup) {
                cues += cueGroup.cues.mapNotNull { it.text?.toString() }
            }
        }, Looper.getMainLooper()))
        val player = TestExoPlayerBuilder(context).setClock(clock).setRenderers(audio, text)
            .setMediaSourceFactory(SubtitleMediaSourceFactory(DefaultDataSource.Factory(context))).build()
        fun await(condition: () -> Boolean) = advancePlaybackTestClockUntil(clock, 10L) {
            assertNull(player.playerError)
            condition()
        }
        try {
            javaClass.getResourceAsStream("/media/cvh-20s-aac.m4a")!!.use { audioFile.writeBytes(it.readBytes()) }
            captionFile.writeText(
                "WEBVTT\n\n00:00:02.000 --> 00:00:04.000\nFirst\n\n" +
                    "00:00:08.000 --> 00:00:09.000\nSecond\n\n" +
                    "00:00:18.000 --> 00:00:25.000\nLast\n\n",
            )
            val stream = ResolvedVideoStream(audioFile.toURI().toString(), "audio/mp4", emptyMap(),
                subtitles = listOf(ResolvedSubtitleTrack(captionFile.toURI().toString(), "English", "en", "text/vtt")))
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setPreferredTextLanguage("en").build()
            player.subtitleRenderers().single().delayMs = 1_000
            player.setMediaItem(stream.toMediaItem())
            player.prepare()
            await { player.playbackState == Player.STATE_READY }
            val initialResets = audio.positionResetCount
            player.play()
            await { player.currentPosition >= 2_500L }
            assertTrue(cues.isEmpty())
            await { "First" in cues }
            assertTrue(player.currentPosition in 2_950L..3_700L)
            text.delayMs = -1_000
            await { "Second" in cues }
            assertTrue(player.currentPosition in 6_950L..7_700L)
            text.delayMs = 1_000
            await { player.playbackState == Player.STATE_ENDED }
            assertTrue("Last" in cues)
            assertEquals(initialResets, audio.positionResetCount)
        } finally {
            player.release()
            audioFile.delete()
            captionFile.delete()
        }
    }
}
