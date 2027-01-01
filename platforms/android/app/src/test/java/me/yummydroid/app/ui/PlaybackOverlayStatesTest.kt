package me.yummydroid.app.ui

import android.os.Looper
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import java.time.Duration
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.DeferredPlaybackSubtitle
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedEmbeddedSubtitleTrack
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.ui.theme.YummyColors
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackOverlayStatesTest : RobolectricComposeFixture() {
    @Test
    fun overlayRefreshesWhileVisibleAndStopsAfterTheSecondGesture() {
        val player = TestTransportPlayer()
        withOverlay(player) { view, binding, overlay ->
            repeat(4) { view.recordPlayerDebugOverlayPlayPauseHit(binding) }
            assertEquals(View.GONE, overlay.visibility)
            view.recordPlayerDebugOverlayPlayPauseHit(binding)
            assertTrue(overlay.isShown)
            assertFalse(overlay.isFocusable || overlay.isClickable)
            assertContains(overlay.text, "state: ready playing=true")
            assertContains(overlay.text, "video: unknown")
            assertContains(overlay.text, "quality=auto")
            assertContains(overlay.text, "stream: mime=unknown selected=unknown max=unknown")

            player.transition(Player.STATE_BUFFERING)
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(Duration.ofSeconds(1))
            assertContains(overlay.text, "state: buffering playing=false")
            player.transition(Player.STATE_ENDED)
            view.bindPlayerDebugOverlay(binding)
            assertSame(overlay, view.findViewById<TextView>(R.id.yummy_player_debug_overlay))
            assertContains(overlay.text, "state: ended")

            repeat(5) { view.recordPlayerDebugOverlayPlayPauseHit(binding) }
            val lastFrame = overlay.text.toString()
            player.transition(Player.STATE_READY)
            main.idleFor(Duration.ofSeconds(2))
            assertEquals(View.GONE, overlay.visibility)
            assertEquals(lastFrame, overlay.text.toString())
            assertNull(view.getTag(R.id.yummy_player_debug_overlay_update_runnable))
        }
    }

    @Test
    fun nativeDiagnosticsShowSelectedFormatsAndOmitHeaderValuesAndTheMiddleOfLongUrls() {
        val url = "https://example.invalid/" + "a".repeat(150) + "/episode.mp4"
        val player = object : ForwardingPlayer(TestTransportPlayer()) {
            private val formats = playbackTracks()
            override fun getCurrentTracks() = formats
            override fun getCurrentMediaItem(): MediaItem = MediaItem.fromUri(url)
            override fun getDuration() = C.TIME_UNSET
        }
        val stream = ResolvedVideoStream(
            url = "https://example.invalid/original", mimeType = "video/mp4",
            headers = mapOf("Referer" to "private-origin", "Authorization" to "private-token"),
            selectedVideoHeight = 720, maxVideoHeight = 1080,
            availableQualities = listOf(
                SourceQuality(1080, 2_500_000), SourceQuality(720, 850_000), SourceQuality(360),
            ),
        )
        withOverlay(player, stream) { view, binding, overlay ->
            repeat(5) { view.recordPlayerDebugOverlayPlayPauseHit(binding) }
            val text = overlay.text.toString()
            assertContains(text, "dur=unknown")
            assertContains(text, "video: 1280x720 2.50Mbps 23.98fps video/avc")
            assertContains(text, "audio: ja 2ch 48000Hz 128kbps audio/mp4a-latm")
            assertContains(text, "stream: mime=video/mp4 selected=720p max=1080p")
            assertContains(text, "source: main Main source")
            assertContains(text, "qualities: 1080p/2.50Mbps, 720p/850kbps, 360p")
            assertContains(text, "url: ${url.take(64)}... ${url.takeLast(64)} len=${url.length}")
            assertContains(text, "headers: Authorization, Referer")
            assertFalse("private-" in text)
            assertContains(text, "media3=2 options=2")
            val selected = text.lineSequence().single { it.startsWith("selected text tracks:") }
            assertEquals("selected text tracks: sub-en:English:en:text/vtt", selected)
        }
    }

    @Test
    fun embeddedPlayerReportsTheCurrentVoiceAndSubtitleOriginsWithoutLoadingThem() {
        val stream = ResolvedVideoStream(
            "https://example.invalid/player", null, emptyMap(),
            subtitles = listOf(
                ResolvedSubtitleTrack("file:///local.vtt", "Local", "en", "text/vtt"),
                ResolvedSubtitleTrack("https://example.invalid/captions", "Online"),
                ResolvedSubtitleTrack("pending", "Pending", deferredLoad = DeferredPlaybackSubtitle {
                    error("Diagnostics must not fetch subtitles")
                }),
            ),
            embeddedSubtitles = listOf(ResolvedEmbeddedSubtitleTrack("cc", "Signs", "ja")),
            hasEmbeddedSubtitles = true,
        )
        val player = YummyPlayer(stream.url, 1, 0, 60, true, PreferredQuality.Auto, 1f)
        player.selectQuality(PreferredQuality.P720)
        player.receive("""{"type":"state","ready":true,"audio":"Studio","height":720}""")
        assertEquals(PreferredQuality.P720, player.preferredQuality)
        player.selectQuality(PreferredQuality.Auto)
        assertEquals(PreferredQuality.Auto, player.preferredQuality)
        assertEquals(720, player.currentHeight)
        withOverlay(player, stream) { view, binding, overlay ->
            repeat(5) { view.recordPlayerDebugOverlayPlayPauseHit(binding) }
            assertContains(overlay.text, "YummyPlayer: 720p Studio")
            assertContains(overlay.text, "subtitles: stream=3 embedded=1 hasEmbedded=true")
            assertContains(overlay.text, "Local:en:text/vtt:file:file:///local.vtt")
            assertContains(overlay.text, "Online:-:-:remote:https://example.invalid/captions")
            assertContains(overlay.text, "Pending:-:-:lazy:pending")
            assertContains(overlay.text, "embedded subtitles: cc:Signs:ja")
            assertNull(player.videoView)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun castSearchSpinnerUsesThePhoneDiameterAndHonorsBothParentConstraints() {
        val spinner = LoadingIndicatorView(RuntimeEnvironment.getApplication())
        assertTrue(spinner.isIndeterminate)
        assertEquals(YummyColors.focus.toArgb(), spinner.indeterminateTintList?.defaultColor)
        val wrap = MeasureSpec.makeMeasureSpec(100, MeasureSpec.AT_MOST)
        spinner.measure(wrap, wrap)
        assertEquals(25, spinner.measuredWidth)
        assertEquals(25, spinner.measuredHeight)
        spinner.measure(
            MeasureSpec.makeMeasureSpec(32, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(18, MeasureSpec.AT_MOST),
        )
        assertEquals(32, spinner.measuredWidth)
        assertEquals(18, spinner.measuredHeight)
    }

    private fun playbackTracks(): Tracks {
        fun group(format: Format, selected: Boolean = true) = Tracks.Group(
            TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(selected),
        )
        val video = Format.Builder().setSampleMimeType("video/avc").setWidth(1280).setHeight(720)
            .setAverageBitrate(2_500_000).setFrameRate(23.976f).build()
        val audio = Format.Builder().setSampleMimeType("audio/mp4a-latm").setLanguage("ja")
            .setChannelCount(2).setSampleRate(48_000).setAverageBitrate(128_000).build()
        fun text(id: String, label: String, language: String) = Format.Builder()
            .setSampleMimeType("text/vtt").setId(id).setLabel(label).setLanguage(language).build()
        val english = group(text("sub-en", "English", "en"))
        val french = group(text("sub-fr", "French", "fr"), selected = false)
        return Tracks(listOf(group(video), group(audio), english, french))
    }

    private fun withOverlay(
        player: Player,
        stream: ResolvedVideoStream = ResolvedVideoStream("file:///episode.mp4", null, emptyMap()),
        verify: (PlayerView, PlayerControllerBinding, TextView) -> Unit,
    ) {
        val cast = PlayerCastSession.localOnly(player)
        var host: PlayerView? = null
        try {
            val binding = overlayBinding(player, cast, stream)
            compose.setContent {
                AndroidView(factory = { context -> inflateYummyPlayerView(context).also { host = it } })
            }
            compose.waitForIdle()
            val view = checkNotNull(host)
            view.bindPlayerDebugOverlay(binding)
            val overlay = checkNotNull(view.findViewById<TextView>(R.id.yummy_player_debug_overlay))
            verify(view, binding, overlay)
        } finally {
            host?.removeTaggedRunnable(R.id.yummy_player_debug_overlay_update_runnable)
            cast.release()
        }
    }

    private fun overlayBinding(
        player: Player,
        cast: PlayerCastSession,
        stream: ResolvedVideoStream,
    ): PlayerControllerBinding {
        val episode = VideoVariant(
            1, 1, "Source", dubbing = "Studio", episode = "1", url = stream.url,
            index = 1, durationSeconds = 60, views = 0,
        )
        val subtitles = player.currentTracks.subtitleOptions(defaultPlayerControlTexts)
        val state = PlayerControllerState(
            player = player, playbackPlayer = player, castSession = cast, isRemotePlayback = false,
            stream = stream, animeTitle = "Example", currentVideo = episode,
            isLocalPlayback = stream.url.startsWith("file:"),
            groups = emptyMap(), voiceOptions = emptyList(), selectedKey = null,
            sourceOptions = listOf(SourceOption("main", "Main source", episode)), selectedSourceKey = "main",
            previousVideo = null, nextVideo = null, allowSubscription = false, subscriptionActive = false,
            qualityOptions = stream.availableQualities.sourceQualityOptions(),
            selectedQualityKey = stream.selectedVideoHeight?.let { "height:$it" },
            subtitleOptions = subtitles, subtitlesLoading = false,
            selectedSubtitleKey = subtitles.firstOrNull { it.language == "en" }?.key ?: SUBTITLE_OFF_KEY,
            canUsePictureInPicture = false, settings = AppSettings(), texts = defaultPlayerControlTexts,
        )
        return PlayerControllerBinding(
            state, onToggleSubscription = {}, onSelectedQualityKeyChange = {}, onSelectedSubtitleKeyChange = {},
            onCastSelection = { _, _ -> }, onEnterPictureInPicture = {}, onSettingsChange = {},
            onBack = {}, onRequestPlay = player::play, onPausePlayback = player::pause,
        )
    }
}
