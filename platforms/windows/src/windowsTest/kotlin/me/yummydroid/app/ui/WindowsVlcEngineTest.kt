package me.yummydroid.app.ui

import com.sun.jna.Memory
import com.sun.jna.Pointer
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.data.PlaybackProvider
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.data.SubtitleAppearance
import me.yummydroid.app.player.VideoPhase
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas

class WindowsVlcEngineTest {
    private val caption = "1\n00:00:00,000 --> 00:00:05,000\nTest caption\n\n".encodeToByteArray()

    @Test
    fun stalledOpeningAndRebufferingEachReportOneTimeoutAndReleaseTheInput() = runBlocking {
        for (opening in listOf(true, false)) {
            val vlc = SubtitlePlayer().apply { phase = if (opening) 1 else 2 }
            val time = java.util.concurrent.atomic.AtomicLong()
            val input = VideoInput("offline.mp4", startMs = 4_000L)
            WindowsVlcEngine(input, nowMs = { time.getAndAdd(3_000L) }) { vlc.api }.use { engine ->
                if (!opening) publishFrame(engine.frames)
                engine.play()
                val failed = withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Failed } }
                assertEquals(PlaybackFailureKind.BufferingTimeout, engine.failureKind)
                assertEquals(4_000L, failed.positionMs)
                assertEquals(if (opening) 15_000L else 6_000L, time.get())
                vlc.verifyCleanup()
                assertEquals(1, vlc.players)
            }
        }
    }

    @Test
    fun packageAndDevelopmentResolveDifferentRuntimeLocations() {
        val root = File("C:/Program Files")
        val app = root.resolve("YummyDroid")
        assertEquals(app.resolve("vlc"), windowsVlcDirectory(app.resolve("YummyDroid.exe").path, root.path))
        assertEquals(root.resolve("VideoLAN/VLC"), windowsVlcDirectory(null, root.path))
    }

    @Test
    fun frameRemainsReadableAfterDecoderReuseAndCleanupAndFitsWithoutStretching() {
        WindowsVlcFrames().use { frames ->
            publishFrame(frames)
            Bitmap().use { bitmap ->
                assertTrue(bitmap.allocN32Pixels(64, 64, true))
                Canvas(bitmap).use { canvas ->
                    canvas.clear(0xff000000.toInt())
                    frames.draw(canvas, 64f, 64f)
                }
                assertEquals(0xff000000.toInt(), bitmap.getColor(32, 8))
                assertEquals(0xffff0000.toInt(), bitmap.getColor(32, 32))
                assertEquals(0xff000000.toInt(), bitmap.getColor(32, 56))
            }
        }
    }

    @Test
    fun unavailableRuntimeReportsFailureWithoutThrowingOnUiThread() = runBlocking {
        WindowsVlcEngine(VideoInput("https://media.test/video.mp4")) { throw UnsatisfiedLinkError() }.use { engine ->
            engine.play()
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Failed } }
            assertEquals(PlaybackFailureKind.PlayerError, engine.failureKind)
            assertFalse(engine.frames.displayed)
        }
    }

    @Test
    fun unknownRemoteErrorRemainsAPlayerErrorEvenWhenVlcReportsEnded() = runBlocking {
        val vlc = SubtitlePlayer()
        WindowsVlcEngine(VideoInput("https://media.test/video.mp4")) { vlc.api }.use { engine ->
            publishFrame(engine.frames)
            engine.play()
            withTimeout(5_000) { engine.state.first { it.seekable } }
            vlc.reportInputError()
            vlc.phase = 6
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Failed } }
            vlc.verifyCleanup()
            assertEquals(PlaybackFailureKind.PlayerError, engine.failureKind)
            assertFalse(engine.failure.isTransientSourceFailure)
        }
    }

    @Test
    fun upstreamTimeoutSurvivesNativeInputErrorAndRelease() = runBlocking {
        val vlc = SubtitlePlayer()
        val session = RecordingVlcSession().apply { requestFailure = SocketTimeoutException() }
        val input = VideoInput("https://media.example.test/media.mp4", sessionDescriptor = session)
        WindowsVlcEngine(input) { vlc.api }.use { engine ->
            engine.play()
            withTimeout(5_000) { engine.state.first { it.seekable } }
            assertTrue(vlc.location.startsWith("http://127.0.0.1:"))
            // The fake lease rejects the request before a connection to the provider is attempted.
            OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build()
                .newCall(Request.Builder().url(vlc.location).build()).execute().use { assertEquals(502, it.code) }
            vlc.reportInputError()
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Failed } }
            vlc.verifyCleanup()
            assertEquals(PlaybackFailureKind.SourceUnavailable, engine.failureKind)
            assertTrue(engine.failure.isTransientSourceFailure)
        }
    }

    @Test
    fun remoteHeadersAndCvhNeedAProxyWhileLocalFilesNeverStartASession() = runBlocking {
        val url = "https://media.example.test/movie.mp4?secret=1"
        for (input in listOf(
            VideoInput(url, mapOf("Origin" to "https://player.example.test")),
            VideoInput(url, mapOf("Cookie" to "private")),
            VideoInput(url, provider = PlaybackProvider.Cvh),
        )) {
            val vlc = SubtitlePlayer()
            WindowsVlcEngine(input) { vlc.api }.use { engine ->
                engine.play()
                withTimeout(5_000) { engine.state.first { it.seekable } }
                assertTrue(vlc.location.startsWith("http://127.0.0.1:"))
                assertFalse("secret" in vlc.location || vlc.location.endsWith(".m3u8"))
            }
            vlc.verifyCleanup()
        }
        val session = RecordingVlcSession()
        val vlc = SubtitlePlayer()
        val file = VideoInput("offline.mp4", mapOf("User-Agent" to "UA", "Cookie" to "private"),
            sessionDescriptor = session, provider = PlaybackProvider.Cvh)
        WindowsVlcEngine(file) { vlc.api }.use { engine ->
            engine.play()
            withTimeout(5_000) { engine.state.first { it.seekable } }
            assertTrue(session.events.isEmpty())
            assertTrue(vlc.location.isEmpty())
            assertFalse(vlc.transport.any { it.startsWith(":http-") })
        }
        vlc.verifyCleanup()
    }

    @Test
    fun brokenFrameCallbackTakesPriorityOverRemoteMediaError() = runBlocking {
        val vlc = SubtitlePlayer().apply { phase = 7 }
        WindowsVlcEngine(VideoInput("https://media.test/video.mp4")) { vlc.api }.use { engine ->
            Memory(48).use { fields ->
                fields.clear()
                assertEquals(0, engine.frames.format.invoke(fields, fields, fields, fields, fields, fields))
            }
            assertTrue(engine.frames.failed)
            engine.play()
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Failed } }
            assertEquals(PlaybackFailureKind.PlayerError, engine.failureKind)
        }
        vlc.verifyCleanup()
    }

    @Test
    fun advancingPlaybackClearsPartialCacheEvenWithoutACompletionEvent() = runBlocking {
        val vlc = SubtitlePlayer(simulatePlayback = true)
        WindowsVlcEngine(VideoInput("offline.mp4")) { vlc.api }.use { engine ->
            publishFrame(engine.frames)
            engine.play()
            withTimeout(5_000) {
                engine.state.first { it.phase == VideoPhase.Playing }
                vlc.reportCache(37.8f)
                val stalled = engine.state.first { it.phase == VideoPhase.Buffering }
                assertEquals(37, stalled.bufferingPercent)
                assertNull(stalled.bufferedPositionMs)

                vlc.timeMs = 400L
                val resumed = engine.state.first { it.positionMs == 400L }
                assertEquals(VideoPhase.Playing, resumed.phase)
                assertNull(resumed.bufferingPercent)

                // A fresh stall is still visible, even at the same clock position.
                vlc.phase = 2
                assertNull(engine.state.first { it.phase == VideoPhase.Buffering }.bufferingPercent)
                vlc.reportCache(0f)
                engine.state.first { it.bufferingPercent == 0 }
                vlc.reportCache(72f)
                engine.state.first { it.bufferingPercent == 72 }
                vlc.reportCache(100f)
                vlc.phase = 3
                assertNull(engine.state.first { it.phase == VideoPhase.Playing }.bufferingPercent)
            }
        }
        vlc.verifyCleanup()
    }

    @Test
    fun openingCacheIsClearedOnSeekPauseAndFailure() = runBlocking {
        val vlc = SubtitlePlayer().apply { phase = 1 }
        WindowsVlcEngine(VideoInput("offline.mp4")) { vlc.api }.use { engine ->
            engine.play()
            withTimeout(5_000) {
                engine.state.first { it.seekable }
                vlc.reportCache(15f)
                val opening = engine.state.first { it.bufferingPercent == 15 }
                assertEquals(VideoPhase.Opening, opening.phase)
                assertNull(opening.bufferedPositionMs)

                engine.seekTo(500L)
                assertNull(engine.state.first { it.positionMs == 500L }.bufferingPercent)
                vlc.phase = 2
                assertNull(engine.state.first { it.phase == VideoPhase.Buffering }.bufferingPercent)
                vlc.reportCache(25f)
                engine.state.first { it.bufferingPercent == 25 }
                publishFrame(engine.frames)
                engine.pause()
                assertNull(engine.state.first { it.phase == VideoPhase.Paused }.bufferingPercent)

                vlc.phase = 3
                engine.play()
                engine.state.first { it.phase == VideoPhase.Playing }
                vlc.reportCache(52f)
                engine.state.first { it.bufferingPercent == 52 }
                vlc.phase = 7
                assertNull(engine.state.first { it.phase == VideoPhase.Failed }.bufferingPercent)
            }
        }
        vlc.verifyCleanup()
    }

    @Test
    fun audioClockAloneDoesNotReportTheFirstPictureAsReady() = runBlocking {
        val vlc = SubtitlePlayer(simulatePlayback = true).apply { timeMs = 300L }
        WindowsVlcEngine(VideoInput("offline.mp4")) { vlc.api }.use { engine ->
            engine.play()
            withTimeout(5_000) {
                assertEquals(VideoPhase.Opening, engine.state.first { it.positionMs == 300L }.phase)
                publishFrame(engine.frames)
                engine.state.first { it.phase == VideoPhase.Playing }
                assertEquals(listOf("play"), vlc.transport)
            }
        }
        vlc.verifyCleanup()
    }

    @Test
    fun pausedStartUsesNativePauseWithoutPlayingAPreviewOrRewinding() = runBlocking {
        val vlc = SubtitlePlayer(simulatePlayback = true)
        WindowsVlcEngine(VideoInput("offline.mp4", startMs = 2_250L)) { vlc.api }.use { engine ->
            engine.pause()
            val paused = withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Paused } }
            assertEquals(2_250L, paused.positionMs)
            assertEquals(listOf(":start-paused", ":start-time=2.25", "play"), vlc.transport)
            engine.play()
            publishFrame(engine.frames)
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Playing } }
        }
        vlc.verifyCleanup()
        assertEquals(
            listOf(":start-paused", ":start-time=2.25", "play", "play"),
            vlc.transport,
        )
    }

    @Test
    fun replayAfterEndUsesOnlyAnExplicitSeekAndWaitsForPlay() = runBlocking {
        for (target in listOf(null, 5_000L)) {
            val vlc = SubtitlePlayer(expectedReleases = 2).apply {
                phase = 3
                durationMs = 20_000L
            }
            WindowsVlcEngine(VideoInput("offline.mp4")) { vlc.api }.use { engine ->
                withTimeout(5_000) {
                    publishFrame(engine.frames)
                    engine.play()
                    engine.state.first { it.phase == VideoPhase.Playing }
                    vlc.timeMs = vlc.durationMs
                    vlc.phase = 6
                    val ended = engine.state.first { it.phase == VideoPhase.Ended }
                    assertTrue(ended.seekable)
                    if (target != null) {
                        engine.seekTo(target)
                        val paused = engine.state.first { it.phase == VideoPhase.Paused }
                        assertEquals(target, paused.positionMs)
                        assertEquals(vlc.durationMs, paused.durationMs)
                        assertTrue(paused.seekable)
                        assertEquals(listOf("play"), vlc.transport)
                        assertEquals(1, vlc.players)
                    }

                    vlc.timeMs = 0L
                    vlc.phase = 2
                    engine.play()
                    val reopened = engine.state.first { it.phase == VideoPhase.Buffering }
                    assertEquals(target ?: 0L, reopened.positionMs)
                    assertEquals(2, vlc.players)
                    val expected = if (target == null) listOf("play", "play")
                    else listOf("play", ":start-time=5.0", "play")
                    assertEquals(expected, vlc.transport)
                }
            }
            vlc.verifyCleanup()
        }
    }

    @Test
    fun sessionUsesTheOriginalManifestAndFollowsPausedSeekAndNaturalEnd() = runBlocking {
        val vlc = SubtitlePlayer()
        val session = RecordingVlcSession()
        val input = VideoInput("https://media.example.test/start.m3u8?secret=1", startMs = 100L,
            targetHeight = 720, providerAudioId = "audio", sessionDescriptor = session)
        WindowsVlcEngine(input) { vlc.api }.use { engine ->
            engine.pause()
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Paused } }
            assertTrue(vlc.location.startsWith("http://127.0.0.1:"))
            assertFalse("secret" in vlc.location)
            assertEquals(input.location, session.states.first().manifestUrl)
            assertEquals(100L, session.states.first().positionMs)
            assertEquals("audio", session.states.first().providerAudioId)
            assertEquals("720", session.states.first().providerResolution)
            assertFalse(session.states.first().playWhenReady)
            engine.setSpeed(1.5f)
            engine.seekTo(500L)
            val sought = withTimeout(5_000) { engine.state.first { it.positionMs == 500L } }
            assertEquals(VideoPhase.Paused, sought.phase)
            assertEquals(listOf(":start-paused", ":start-time=0.1", "play", "seek 500"), vlc.transport)
            publishFrame(engine.frames)
            vlc.phase = 6
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Ended } }
        }
        vlc.verifyCleanup()
        assertEquals(listOf("open", "seek 500", "ended", "close"), session.events.toList())
        assertTrue(session.states.any { it.isSeeking && it.positionMs == 500L && it.speed == 1.5f })
        assertTrue(session.states.last().renderedFirstFrame)
    }

    @Test
    fun failedSessionIsClosedOnceAndNeverReportsCompletion() = runBlocking {
        val vlc = SubtitlePlayer().apply { phase = 7 }
        val session = RecordingVlcSession()
        val input = VideoInput("https://media.example.test/start.m3u8", sessionDescriptor = session)
        WindowsVlcEngine(input) { vlc.api }.use { engine ->
            engine.play()
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Failed } }
            assertEquals(PlaybackFailureKind.PlayerError, engine.failureKind)
            assertFalse(engine.failure.isTransientSourceFailure)
        }
        vlc.verifyCleanup()
        assertTrue(session.states.first().playWhenReady)
        assertEquals(listOf("open", "error", "close"), session.events.toList())
    }

    @Test
    fun externalSubtitleWaitsForANewSelectionAndReusesItWithoutReopeningThePlayer() = runBlocking {
        val vlc = SubtitlePlayer()
        WindowsVlcEngine(VideoInput("offline.mp4")) { vlc.api }.use { engine ->
            engine.pause()
            engine.setSubtitleDelay(-250)
            val id = withTimeout(5_000) { engine.attachSubtitle(caption, "srt") }
            assertEquals(42, id)
            assertEquals(id, engine.state.value.subtitleId)
            assertTrue(engine.state.value.subtitleTracks.any { it.id == id })
            assertEquals("srt", vlc.files.single().extension)
            assertTrue(caption.contentEquals(vlc.files.single().readBytes()))
            engine.setSubtitle(-1)
            withTimeout(5_000) { engine.state.first { it.subtitleId == -1 } }
            engine.setSubtitleDelay(0)
            assertEquals(id, withTimeout(5_000) { engine.attachSubtitle(caption, "srt") })
            assertEquals(listOf(-250_000L, 0L), vlc.delays)
            assertEquals(1, vlc.files.size)
            assertEquals(1, vlc.players)
            assertEquals(VideoPhase.Paused, engine.state.value.phase)
        }
        vlc.verifyCleanup()
    }

    @Test
    fun rejectedSubtitleDoesNotFailPlaybackOrLeaveFilesBehind() = runBlocking {
        val vlc = SubtitlePlayer(reject = true)
        WindowsVlcEngine(VideoInput("offline.mp4")) { vlc.api }.use { engine ->
            engine.pause()
            assertFailsWith<IOException> { engine.attachSubtitle(caption, "../invalid") }
            assertFailsWith<IOException> { engine.attachSubtitle(caption, "srt") }
            engine.seekTo(500L)
            withTimeout(5_000) { engine.state.first { it.phase == VideoPhase.Paused && it.positionMs == 500L } }
            assertEquals(1, vlc.files.size)
            assertEquals(1L, vlc.released.count)
        }
        vlc.verifyCleanup()
    }

    @Test
    fun closingBeforeSelectionCompletesTheRequestAndDeletesTheFile() = runBlocking {
        val vlc = SubtitlePlayer(select = false)
        WindowsVlcEngine(VideoInput("offline.mp4")) { vlc.api }.use { engine ->
            engine.pause()
            val request = async { assertFailsWith<IOException> { engine.attachSubtitle(caption, "srt") } }
            withTimeout(5_000) { engine.state.first { it.subtitleTracks.any { track -> track.id == 42 } } }
            engine.close()
            withTimeout(2_000) { request.await() }
            assertFailsWith<IOException> { engine.attachSubtitle(caption, "srt") }
        }
        vlc.verifyCleanup()
    }

    private class SubtitlePlayer(
        private val reject: Boolean = false,
        private val select: Boolean = true,
        private val simulatePlayback: Boolean = false,
        expectedReleases: Int = 1,
    ) {
        val files = mutableListOf<File>()
        val delays = mutableListOf<Long>()
        val transport = mutableListOf<String>()
        val released = CountDownLatch(expectedReleases)
        var players = 0
        var location = ""
        @Volatile var phase = 4 // Paused
        @Volatile var timeMs = 0L
        var durationMs = 0L
        private lateinit var cacheEvent: WindowsVlcApi.Event
        private lateinit var errorEvent: WindowsVlcApi.Event
        private var selected = 7
        private var polls = 0
        private var filesPresentAtRelease = false

        val api = Proxy.newProxyInstance(
            WindowsVlcApi::class.java.classLoader,
            arrayOf(WindowsVlcApi::class.java),
        ) { _, method, args ->
            when (method.name) {
                "libvlc_new", "libvlc_media_new_path", "libvlc_media_player_event_manager" -> Pointer(1)
                "libvlc_media_new_location" -> Pointer(1).also { location = args[1] as String }
                "libvlc_media_player_new_from_media" -> Pointer((++players).toLong())
                "libvlc_event_attach" -> {
                    if (args[1] == 0x103) cacheEvent = args[2] as WindowsVlcApi.Event
                    if (args[1] == 0x10A) errorEvent = args[2] as WindowsVlcApi.Event
                    0
                }
                "libvlc_media_add_option" -> transport.add(args[1] as String)
                "libvlc_media_player_play" -> {
                    if (simulatePlayback) phase = if (":start-paused" in transport && "play" !in transport) 4 else 3
                    transport.add("play")
                    0
                }
                "libvlc_media_player_can_pause" -> 1
                "libvlc_media_player_is_seekable" -> if (phase == 6) 0 else 1
                "libvlc_media_player_set_pause" -> {
                    transport.add("pause ${args[1]}")
                    phase = 4
                }
                "libvlc_media_player_set_time" -> transport.add("seek ${args[1]}")
                "libvlc_media_player_get_state" -> phase
                "libvlc_media_player_get_time" -> timeMs
                "libvlc_media_player_get_length" -> durationMs
                "libvlc_media_player_add_slave" -> {
                    files.add(File(URI(args[2] as String)))
                    if (reject || args[1] != 0 || args[3] != 1.toByte()) -1 else 0
                }
                "libvlc_video_get_spu_description" -> Memory(24).apply {
                    clear()
                    setInt(0, if (files.isEmpty() || reject) 7 else 42)
                }
                "libvlc_track_description_list_release" -> (args[0] as Memory).close()
                "libvlc_video_get_spu" -> {
                    if (select && !reject && files.isNotEmpty() && ++polls == 2) selected = 42
                    selected
                }
                "libvlc_video_set_spu" -> {
                    selected = args[1] as Int
                    0
                }
                "libvlc_video_set_spu_delay" -> {
                    delays.add(args[1] as Long)
                    0
                }
                "libvlc_media_player_release" -> { filesPresentAtRelease = files.all { it.isFile } }
                "libvlc_release" -> released.countDown()
                else -> when (method.returnType) {
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as WindowsVlcApi

        fun reportCache(percent: Float) {
            Memory(24).use {
                it.setInt(0, 0x103)
                it.setFloat(16, percent)
                cacheEvent.invoke(it, null)
            }
        }

        fun reportInputError() {
            Memory(24).use {
                it.setInt(0, 0x10A)
                errorEvent.invoke(it, null)
            }
        }

        fun verifyCleanup() {
            assertTrue(released.await(5, TimeUnit.SECONDS))
            assertTrue(filesPresentAtRelease)
            assertTrue(files.none { it.exists() })
        }
    }

    @Test
    fun nativeErrorFollowedByEndedDoesNotAdvanceTheQueueAndReleasesOnce() = runBlocking {
        val calls = mutableListOf<String>()
        var arguments = emptyList<Any?>()
        val released = CountDownLatch(1)
        lateinit var onError: WindowsVlcApi.Event
        val api = Proxy.newProxyInstance(
            WindowsVlcApi::class.java.classLoader,
            arrayOf(WindowsVlcApi::class.java),
        ) { _, method, args ->
            calls.add(method.name)
            when (method.name) {
                "libvlc_new" -> {
                    arguments = (args[1] as Array<*>).toList()
                    Pointer(1)
                }
                "libvlc_media_new_path", "libvlc_media_player_new_from_media",
                "libvlc_media_player_event_manager" -> Pointer(1)
                "libvlc_event_attach" -> {
                    if (args[1] == 0x10A) onError = args[2] as WindowsVlcApi.Event
                    0
                }
                "libvlc_media_player_play" -> {
                    Memory(24).use {
                        it.setInt(0, 0x10A)
                        onError.invoke(it, null)
                    }
                    0
                }
                "libvlc_media_player_get_state" -> 6 // Ended
                "libvlc_release" -> released.countDown()
                else -> when (method.returnType) {
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as WindowsVlcApi
        WindowsVlcEngine(VideoInput("offline.mp4", subtitleAppearance = SubtitleAppearance(sizePercent = 125))) { api }.use { engine ->
            publishFrame(engine.frames)
            engine.play()
            val terminal = withTimeout(5_000) {
                engine.state.first { it.phase == VideoPhase.Failed || it.phase == VideoPhase.Ended }
            }
            assertEquals(VideoPhase.Failed, terminal.phase)
            assertEquals(PlaybackFailureKind.PlayerError, engine.failureKind)
            engine.close()
            assertTrue(released.await(5, TimeUnit.SECONDS))
            assertTrue("--sub-text-scale=125" in arguments)
            assertTrue("--aout=directsound,none" in arguments)
            assertTrue("--no-volume-save" in arguments)
            assertTrue("--no-drop-late-frames" in arguments)
            assertEquals(1, calls.count { it == "libvlc_media_release" })
            assertEquals(1, calls.count { it == "libvlc_media_player_release" })
            assertEquals(1, calls.count { it == "libvlc_release" })
        }
    }

    private fun publishFrame(frames: WindowsVlcFrames) {
        Memory(48).use { fields ->
            val width = fields.share(16)
            val height = fields.share(20)
            val pitch = fields.share(24)
            val lines = fields.share(28)
            width.setInt(0, 6)
            height.setInt(0, 3)
            assertEquals(1, frames.format.invoke(fields, fields.share(8), width, height, pitch, lines))
            assertEquals("RV32", fields.getByteArray(8, 4).decodeToString())
            assertEquals(32, pitch.getInt(0))
            assertEquals(32, lines.getInt(0))
            val opaque = fields.getPointer(0)
            val picture = frames.lock.invoke(opaque, fields.share(32))
            val pixels = fields.getPointer(32)
            assertEquals(0L, Pointer.nativeValue(pixels) % 32)
            for (y in 0..2) for (x in 0..5) pixels.setInt(y * 32L + x * 4, 0xffff0000.toInt())
            frames.display.invoke(opaque, picture)
            assertTrue(frames.displayed)
            pixels.clear(32 * 3L)
            frames.cleanup.invoke(opaque)
        }
    }
}
