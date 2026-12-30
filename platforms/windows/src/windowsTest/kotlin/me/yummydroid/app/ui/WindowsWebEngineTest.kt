package me.yummydroid.app.ui

import com.sun.jna.Pointer
import com.sun.jna.WString
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoPhase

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
            next.send("""{"type":"state","ready":true,"time":16}""")
            withTimeout(5_000) { engine.state.first { it.positionMs == 16_000L } }
            assertEquals(VideoPhase.Playing, engine.state.value.phase)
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

        fun engine(url: String = "https://yummyplayer.me/player/1/1", provider: PlaybackProvider = PlaybackProvider.Yummy) =
            WindowsWebEngine(VideoInput(url), provider, PreferredQuality.Auto, DEFAULT_SITE_BASE_URL, 800) { this }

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
