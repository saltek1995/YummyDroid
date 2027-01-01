package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import com.sun.jna.Pointer
import com.sun.jna.WString
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.yummydroid.app.ContentContext
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.PlaybackQualityPreferences
import me.yummydroid.app.R
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase
import me.yummydroid.app.player.YummyFrameProtocol
import me.yummydroid.app.player.playerSelection
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.jetbrains.skia.Bitmap

class WindowsWebEngineTest {
    @Test
    fun volumeIsLocalToVideoAndRestoredForAReplacementFrame() = runBlocking {
        val host = Host()
        host.engine().use { engine ->
            assertTrue(engine.state.value.canSetVolume)
            engine.setVolume(35)
            val listener = host.attach(engine)
            assertTrue(host.bridge.contains("let level = 35 / 100"))
            assertTrue(host.bridge.contains("video.volume = level"))
            assertTrue(host.bridge.contains("event.source !== window.parent"))
            listener.send("""{"type":"state","ready":true,"time":15,"duration":600}""")
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Playing } }
            assertTrue(host.scripts.any { "type:'yd-volume',percent:35" in it })
            engine.setVolume(-5)
            engine.detach()
            host.attach(engine)
            assertTrue(host.bridge.contains("let level = 0 / 100"))
            assertTrue(host.adChanges.isEmpty())
        }
    }

    @Test
    fun activeFrameFiltersAdRequestsAndLeavesSignedContentToWebViewAfterReattach() {
        val host = Host()
        host.engine().use { engine ->
            repeat(2) {
                host.attach(engine)
                val filter = checkNotNull(host.filter)
                for (url in listOf(
                    "https://doubleclick.net/banner",
                    "http://cdn.doubleclick.net/banner.js",
                    "https://imasdk.googleapis.com/js/sdkloader/ima3.js",
                    "https://cdn.invalid/preroll/spot.mp4",
                )) assertEquals(1, filter.invoke(WString(url)), url)
                for (url in listOf(
                    "https://cdn.invalid/episode.m3u8?next=https://doubleclick.net/ads/spot.mp4",
                    "https://notdoubleclick.net/episode.mp4",
                    "https://cdn.invalid/episode/track.vtt",
                )) assertEquals(0, filter.invoke(WString(url)), url)
                engine.detach()
            }
        }
    }

    @Test
    fun firstValidVideoSizeDeterminesTheOpeningAspect() = runBlocking {
        val host = Host()
        host.engine().use { engine ->
            val listener = host.attach(engine)
            listener.send("yd-video-size:640:0")
            listener.send("yd-video-size:640:480")
            listener.send("yd-video-size:1920:1080")
            assertEquals(4.0 / 3, withTimeout(5_000) { engine.videoAspect.await() })
        }
    }

    @Test
    fun wrapperKeepsEpisodeTimeDuringBreakAndIgnoresOldHostAfterReattach() = runBlocking {
        val host = Host()
        host.engine().use { engine ->
            val listener = host.attach(engine)
            assertTrue(host.html.contains("https://yummyplayer.me/player/1/1"))
            listener.send("""{"type":"state","ready":true,"time":15,"duration":600,"heights":[1080,720,360]}""")
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Playing } }
            assertEquals(listOf(1080, 720, 360), engine.frameMetadata.value.qualities.map { it.height })
            assertTrue(host.scripts.any { "source.setQuality" in it && "height:720" in it })
            listener.send("""{"type":"ad","phase":"started"}""")
            listener.send("""{"type":"state","ready":true,"time":4,"duration":20}""")
            listener.send("""{"type":"ended"}""")
            engine.detach()
            val next = host.attach(engine)
            assertEquals(listOf(1), host.adChanges.toList())
            assertEquals(15_000L, engine.currentPositionMs())
            assertEquals(600_000L, engine.state.value.durationMs)
            listener.send("""{"type":"host-error"}""")
            listener.send("""{"type":"state","ready":true,"time":50}""")
            next.send("""{"type":"state","ready":true,"time":15.5,"buffering":true}""")
            withTimeout(5_000) { engine.state.first { it.positionMs == 15_500L } }
            assertFalse(engine.state.value.embeddedFrameReady)
            next.send("""{"type":"state","ready":true,"time":16}""")
            withTimeout(5_000) { engine.state.first { it.positionMs == 16_000L } }
            assertEquals(VideoPhase.Playing, engine.state.value.phase)
            assertTrue(engine.state.value.embeddedFrameReady)
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun resumingAnEmbeddedEpisodeKeepsTheBrowserVisibleWhileBuffering() = runBlocking(Dispatchers.Swing) {
        val host = Host()
        val engine = host.engine()
        val listener = host.attach(engine)
        val video = VideoVariant(1, 1, "Yummy", 12, "Voice", "1", "https://yummyplayer.me/player/1/1", 1, 60, 0)
        val item = PlayerItem("Title", video, listOf(video), VideoInput(video.url), showControls = false)
        val events = PlayerEvents(
            back = {}, retry = {}, select = {}, progress = { _, _ -> }, ended = {}, transparentSurface = true,
            host = { _, content -> Box(Modifier.background(Color.Red)) { content() } },
        )
        val scene = ImageComposeScene(800, 480, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme { ClientVideoPlayer(item, events, { engine }) { _, _ -> } }
        }
        var time = 0L
        suspend fun expect(color: Color, phase: VideoPhase, position: Long) {
            withTimeout(5_000) { engine.state.first { it.phase == phase && it.positionMs == position } }
            repeat(5) { yield(); scene.render(time).close(); time += 16_666_667 }
            scene.render(time).use { image ->
                Bitmap.makeFromImage(image).use {
                    assertEquals(color.toArgb(), it.getColor(100, 230), "$phase at $position")
                }
            }
        }
        try {
            expect(Color.Black, VideoPhase.Buffering, 0)
            listener.send("""{"type":"state","ready":true,"time":15,"duration":60}""")
            expect(Color.Red, VideoPhase.Playing, 15_000)
            engine.pause()
            expect(Color.Red, VideoPhase.Paused, 15_000)
            engine.play()
            expect(Color.Red, VideoPhase.Buffering, 15_000)
            listener.send("""{"type":"state","ready":true,"time":16,"buffering":true}""")
            expect(Color.Red, VideoPhase.Buffering, 16_000)
            engine.detach()
            val replacement = host.attach(engine)
            listener.send("""{"type":"state","ready":true,"time":17}""")
            replacement.send("""{"type":"state","ready":true,"time":18,"buffering":true}""")
            expect(Color.Black, VideoPhase.Buffering, 18_000)
            replacement.send("""{"type":"state","ready":true,"time":19}""")
            expect(Color.Red, VideoPhase.Playing, 19_000)
        } finally {
            scene.close()
            engine.close()
        }
    }

    @Test
    fun choosingQualityAndVoiceWhilePausedKeepsTheSameBrowserAndEpisodePosition() {
        val url = "https://yummyplayer.me/player/1/1?default_audio="
        val video = VideoVariant(1, 1, "Yummy", 12, "First", "1", url + "41", 1, 60, 0)
        val dubbed = video.copy(id = 2, dubbing = "Second", url = url + "72")
        val host = Host()
        val resolutions = AtomicInteger()
        val engines = mutableListOf<WindowsWebEngine>()
        val preferences = DesktopPreferences()
        val qualities = PlaybackQualityPreferences()
        val session = DesktopPlaybackSession(
            "Title", listOf(video, dubbed), 0, 0, DesktopPlayerOptions(), { _, _, _ -> },
            initialQuality = PreferredQuality.P1080,
            resolve = { item, _ ->
                resolutions.incrementAndGet()
                ResolvedVideoStream(
                    item.url, "text/html", emptyMap(), skipPlaybackProbe = true,
                    runtimeMetadataResolved = true, provider = PlaybackProvider.Yummy,
                )
            },
        )
        try {
            withSettingsWindow({
                DesktopPlayerLayer(
                    session, DesktopFrame(), { emptyList() }, preferences, ContentContext(),
                    qualityPreferences = qualities,
                    create = { input ->
                        WindowsWebEngine(input, input.provider, PreferredQuality.P1080, DEFAULT_SITE_BASE_URL, 1080) { host }
                            .also(engines::add)
                    },
                )
            }) {
                withTimeout(5_000) { while (engines.isEmpty()) settle() }
                val engine = engines.single()
                val listener = host.attach(engine)
                listener.send("""{"type":"state","ready":true,"time":15,"duration":60,"height":1080,"heights":[1080,720]}""")
                withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Playing } }
                settle()
                assertTrue(shows("1080p"))
                press(Key.Spacebar)
                withTimeout(5_000) { while (YummyFrameProtocol.intent(false) !in host.scripts) settle() }
                assertEquals(VideoPhase.Paused, engine.state.value.phase)
                host.scripts.clear()
                clickLabel(russianText(R.string.player_quality))
                clickLabel("720p")
                assertEquals(1, resolutions.get())
                assertSame(engine, engines.single())
                confirmQualityInOpenPicker(engine, listener)
                assertEquals(listOf(YummyFrameProtocol.quality(720)), host.scripts.toList())
                assertEquals(VideoPhase.Paused, engine.state.value.phase)
                assertEquals(15_000L, engine.currentPositionMs())
                assertEquals(PreferredQuality.P720, qualities.forAnime(video.animeId, PreferredQuality.Auto))
                assertTrue(shows("720p"))
                assertFalse(shows("1080p"))
                host.scripts.clear()
                clickLabel(russianText(R.string.player_voice))
                clickLabel(dubbed.dubbing)
                withTimeout(5_000) { while (host.scripts.isEmpty()) settle() }
                assertEquals(listOf(YummyFrameProtocol.audio("72")), host.scripts.toList())
                assertEquals(1, resolutions.get())
                assertSame(engine, engines.single())
                assertEquals(VideoPhase.Paused, engine.state.value.phase)
                assertEquals(15_000L, engine.currentPositionMs())
                assertTrue(shows("720p"))
                assertEquals(dubbed.matchingVoiceKey, preferences.playbackSelections.read(null, video.animeId)?.voiceKey)
                assertFalse(engine.selectVoice(dubbed, dubbed.playerSelection(video, 15_000, PreferredQuality.P720, false)))
                listener.send("""{"type":"dub","studio":"72"}""")
                listener.send("""{"type":"state","ready":true,"paused":true,"time":16,"height":720}""")
                withTimeout(5_000) { while (session.resume(dubbed) != 16_000L) settle() }
                assertEquals(15_000L, session.resume(video))
                assertTrue(host.closed.isEmpty())
                assertTrue(host.created.isEmpty())
                engine.detach()
                host.attach(engine)
                assertTrue("default_audio=72" in host.html && "start_from=16.0" in host.html)
            }
        } finally {
            session.finished.cancel()
        }
    }

    private suspend fun SettingsTestWindow.confirmQualityInOpenPicker(
        engine: WindowsWebEngine, listener: WindowsWebApi.Listener,
    ) {
        listener.send("""{"type":"state","ready":true,"paused":true,"heights":[1080,720],"buffered":19}""")
        withTimeout(5_000) { engine.state.first { it.bufferedPositionMs == 19_000L } }
        settle()
        assertFalse(shows("720p"))
        assertFalse(shows("1080p"))
        clickLabel(russianText(R.string.player_quality))
        assertTrue(shows("Auto") && shows("1080p") && shows("720p"))
        assertFalse(nodes().any { row ->
            row.config.contains(SemanticsProperties.Selected) && row.config[SemanticsProperties.Selected]
        })
        listener.send("""{"type":"state","ready":true,"paused":true,"height":720,"buffered":20}""")
        withTimeout(5_000) { engine.state.first { it.bufferedPositionMs == 20_000L } }
        settle()
        assertTrue(nodes().any { row ->
            row.config.contains(SemanticsProperties.Selected) && row.config[SemanticsProperties.Selected] &&
                row.testSubtree().any { it.hasTestLabel("720p") }
        })
        press(Key.Escape)
    }

    @Test
    fun seekRestoresTheDecodedHeightEvenWhenTheFrameStillClaimsFullHd() = runBlocking {
        val host = Host()
        host.engine(quality = PreferredQuality.P1080).use { engine ->
            val listener = host.attach(engine)
            suspend fun report(second: Int) {
                listener.send("""{"type":"state","ready":true,"time":$second,"duration":600,
                    "height":1080,"heights":[1080,720,480]}""")
                withTimeout(5_000) {
                    engine.state.first { it.positionMs == second * 1_000L && it.phase == VideoPhase.Playing }
                }
            }
            listener.send("yd-video-size:1920:1080")
            report(5)
            host.scripts.clear()
            engine.seekTo(95_000)
            listener.send("yd-video-size:854:480")
            report(96)
            assertEquals(480, engine.frameMetadata.value.currentHeight)
            report(97)
            assertEquals(listOf(YummyFrameProtocol.seek(95_000), YummyFrameProtocol.quality(1080)), host.scripts)
            listener.send("yd-video-size:1920:1080")
            report(98)
            assertEquals(1080, engine.frameMetadata.value.currentHeight)

            listener.send("""{"type":"ad","phase":"started"}""")
            listener.send("yd-video-size:854:480")
            listener.send("""{"type":"ad","phase":"ended"}""")
            report(99)
            assertEquals(1080, engine.frameMetadata.value.currentHeight)
        }
    }

    @Test
    fun openingAndEndingSeeksRestoreQualityOnceWithoutChangingPlaybackIntent() = runBlocking {
        val host = Host()
        host.engine(quality = PreferredQuality.P1080).use { engine ->
            val listener = host.attach(engine)
            fun report(time: Int, height: Int, paused: Boolean, buffered: Int = 0) = listener.send(
                """{"type":"state","ready":true,"time":$time,"duration":600,"paused":$paused,
                    "buffered":$buffered,"height":$height,"heights":[1080,720,360]}""",
            )

            report(15, 1080, paused = false)
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Playing } }
            suspend fun skip(from: Int, to: Int, paused: Boolean) {
                host.scripts.clear()
                if (paused) engine.pause() else engine.play()
                report(from, 1080, paused)
                engine.seekTo(to * 1_000L)
                report(from, 1080, paused)
                repeat(3) { report(to, 360, paused) }
                report(to, 1080, paused, buffered = to + 5)
                val state = withTimeout(5_000) {
                    engine.state.first { it.bufferedPositionMs == (to + 5) * 1_000L }
                }
                assertEquals(to * 1_000L, state.positionMs)
                assertEquals(if (paused) VideoPhase.Paused else VideoPhase.Playing, state.phase)
                assertEquals(PreferredQuality.P1080, engine.frameMetadata.value.preferredQuality)
                assertEquals(listOf(
                    YummyFrameProtocol.intent(!paused),
                    YummyFrameProtocol.seek(to * 1_000L),
                    YummyFrameProtocol.quality(1080),
                ), host.scripts.toList())
            }

            skip(from = 15, to = 90, paused = true)
            skip(from = 510, to = 580, paused = false)
            assertTrue(host.created.isEmpty())
            assertTrue(host.closed.isEmpty())
        }
    }

    @Test
    fun pausedStartDisablesAutoplayBeforeFirstMessage() {
        val host = Host()
        WindowsWebEngine(
            VideoInput("https://yummyplayer.me/player/1/1", startMs = 42_500), PlaybackProvider.Yummy,
            PreferredQuality.Auto, DEFAULT_SITE_BASE_URL, 800, playWhenReady = false, durationSeconds = 600,
        ) { host }.use { engine ->
            host.attach(engine)
            assertEquals(VideoPhase.Paused, engine.state.value.phase)
            assertEquals(600_000L, engine.state.value.durationMs)
            assertTrue("start_from=42.5" in host.html)
            assertTrue("enable=autoplay" !in host.html)
        }
    }

    @Test
    fun wrapperForwardsAdChangesAndReleasesBrowserAfterHostFailure() = runBlocking {
        val host = Host()
        host.engine().use { engine ->
            val listener = host.attach(engine)
            listener.send("""{"type":"ad","phase":"started"}""")
            listener.send("""{"type":"ad","phase":"ended"}""")
            listener.send("""{"type":"host-error"}""")
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Failed } }
            assertEquals(PlaybackFailureKind.PlayerError, engine.failure.kind)
            assertTrue(host.closed.poll(5, TimeUnit.SECONDS) == true)
            assertEquals(listOf(1, 0), host.adChanges.toList())
        }
    }

    @Test
    fun episodeErrorIsReportedAsASourceFailureEvenAfterTheBrowserCloses() = runBlocking {
        val host = Host()
        host.engine().use { engine ->
            host.attach(engine).send("""{"type":"error"}""")
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Failed } }
            assertTrue(host.closed.poll(5, TimeUnit.SECONDS) == true)
            assertEquals(PlaybackFailureKind.SourceUnavailable, engine.failure.kind)
        }
    }

    @Test
    fun onlyYummyUsesTheFramePlayer() {
        val host = Host()
        PlaybackProvider.entries.filterNot { it == PlaybackProvider.Yummy }.forEach { provider ->
            assertFailsWith<IllegalArgumentException> { host.engine(provider = provider) }
        }
        assertTrue(host.created.isEmpty())
    }

    @Test
    fun malformedAndLocalPagesFailBeforeNativeCreation() = runBlocking {
        val host = Host()
        for (url in listOf("http://yummyplayer.me", "https://127.0.0.1/", "https://user@yummyplayer.me", "https://example.invalid")) {
            host.engine(url).use { engine ->
                engine.attach(Pointer(1), 640, 480)
                withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Failed } }
            }
        }
        assertTrue(host.created.isEmpty())
    }

    private fun WindowsWebApi.Listener.send(json: String) = invoke(WString(json))

    private class Host : WindowsWebApi {
        val created = LinkedBlockingQueue<WindowsWebApi.Listener>()
        val closed = LinkedBlockingQueue<Boolean>()
        val scripts = CopyOnWriteArrayList<String>()
        val adChanges = CopyOnWriteArrayList<Int>()
        var html = ""
        var bridge = ""
        var filter: WindowsWebApi.RequestFilter? = null

        fun engine(
            url: String = "https://yummyplayer.me/player/1/1",
            provider: PlaybackProvider = PlaybackProvider.Yummy,
            quality: PreferredQuality = PreferredQuality.Auto,
        ) = WindowsWebEngine(VideoInput(url), provider, quality, DEFAULT_SITE_BASE_URL, 800) { this }

        fun attach(engine: WindowsWebEngine): WindowsWebApi.Listener {
            engine.attach(Pointer(1), 640, 480)
            return checkNotNull(created.poll(5, TimeUnit.SECONDS))
        }

        override fun ydCreateWithFilter(
            parent: Pointer?, directory: WString, url: WString, html: WString, script: WString,
            frameMessages: Int, userAgent: WString?, listener: WindowsWebApi.Listener,
            filter: WindowsWebApi.RequestFilter?,
        ): Pointer {
            assertEquals(0, frameMessages)
            this.filter = filter
            this.html = html.toString()
            bridge = script.toString()
            created.add(listener)
            return Pointer(2)
        }

        override fun ydBounds(handle: Pointer, x: Int, y: Int, width: Int, height: Int) = Unit
        override fun ydEval(handle: Pointer, script: WString) { scripts.add(script.toString()) }
        override fun ydRespond(
            handle: Pointer, id: Long, status: Int, reason: WString, headers: WString, body: ByteArray?, size: Int,
        ) = Unit
        override fun ydAd(handle: Pointer, active: Int) { adChanges.add(active) }
        override fun ydClose(handle: Pointer) { closed.add(true) }
    }
}
