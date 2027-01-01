package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.awt.Canvas
import java.awt.event.MouseEvent
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.ContentContext
import me.yummydroid.app.PlaybackFailure
import me.yummydroid.app.PlaybackFailureKind
import me.yummydroid.app.data.*
import me.yummydroid.app.player.*
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalComposeUiApi::class)
class DesktopPlaybackRecoveryTest {
    private val video = VideoVariant(
        id = 42, animeId = 7, player = "Player", dubbing = "Voice", episode = "1",
        url = "https://player.test/1", index = 1, durationSeconds = null, views = 0,
    )
    private val first = PlaybackStreamAlternative("https://a.test/p.mp4?token=1", "video/mp4",
        mapOf("Referer" to "https://player.test/1"), 720)
    private val second = first.copy(url = "https://b.test/p.mp4", headers = mapOf("User-Agent" to "second"))
    private val caption = ResolvedSubtitleTrack("https://a.test/caption.vtt", "English", "en")
    private val media = ResolvedVideoStream(
        first.url, first.mimeType, first.headers, selectedVideoHeight = first.videoHeight,
        alternatives = listOf(first.copy(url = "file:///source"), first.copy(url = "https://a.test/p.mp4?token=2"),
            first.copy(url = "https://lower.test/360.mp4", videoHeight = 360), second),
        subtitles = listOf(caption, ResolvedSubtitleTrack("file:///bad")),
        runtimeMetadataResolved = true,
    )

    private fun CoroutineScope.playerScene(
        session: DesktopPlaybackSession, engines: MutableList<Engine>, frame: DesktopFrame = DesktopFrame(),
        preferences: DesktopPreferences = DesktopPreferences(),
        context: () -> ContentContext = { ContentContext() },
    ) =
        ImageComposeScene(960, 540, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                AppAppearanceTheme(AppAppearance.Classic) {
                    DesktopPlayerLayer(session, frame, { emptyList() }, preferences, context(),
                        create = { Engine(it).also(engines::add) },
                        surface = { _, modifier -> Box(modifier) })
                }
            }
        }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test
    fun replacingAnEpisodePausesTheOldSurfaceAndIgnoresItsLateEnd() = runBlocking(Dispatchers.Swing) {
        val next = video.copy(id = 43, episode = "2", index = 2)
        val requested = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val history = mutableListOf<Long>()
        val session = DesktopPlaybackSession("Title", listOf(video, next), 0, 7_000L, DesktopPlayerOptions(),
            { item, _, _ -> history += item.id },
            resolve = { item, _ ->
                if (item == next) {
                    requested.complete(Unit)
                    check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                }
                media
            })
        val engines = mutableListOf<Engine>()
        val scene = playerScene(session, engines)
        var time = 0L
        suspend fun frame() {
            scene.render(time).close()
            time += 16_000_000L
            delay(5)
        }
        try {
            withTimeout(5_000) {
                while (engines.firstOrNull()?.playing != true) frame()
                val original = engines.single()
                original.state.value = VideoSnapshot(VideoPhase.Playing, 8_000L, 30_000L)
                repeat(5) { frame() }
                scene.sendPointerEvent(PointerEventType.Scroll, Offset(480f, 260f), scrollDelta = Offset(0f, 3f))
                assertEquals(listOf(85), original.volumes)
                scene.sendKeyEvent(KeyEvent(Key.PageDown, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(Key.PageDown, KeyEventType.KeyUp))
                while (!requested.isCompleted || original.playing != false) frame()
                assertFalse(original.closed)
                assertEquals(8_000L, session.resume(video))
                original.state.value = VideoSnapshot(VideoPhase.Ended, 30_000L, 30_000L)
                repeat(3) { frame() }
                assertEquals(listOf(video.id), history)
                assertTrue(session.finished.isActive)
                release.countDown()
                while (engines.size < 2 || engines.last().playing != true) frame()
                assertTrue(original.closed)
                assertEquals(0L, engines.last().input.startMs)
                assertEquals(listOf(85), engines.last().volumes)
                assertEquals(listOf(video.id), history)
            }
        } finally {
            release.countDown()
            scene.close()
            session.finished.cancel()
        }
    }

    @Test
    fun partialMetadataDoesNotBlockOrReplaceThePlayingEngine() = checkDeferredMetadata(replaceFirst = false)

    @Test
    fun deferredMetadataCannotUpdateAReplacementInput() = checkDeferredMetadata(replaceFirst = true)

    @Test
    fun goingOfflineCancelsMetadataButKeepsThePlayingInputUntilFailure() = runBlocking(Dispatchers.Swing) {
        val context = mutableStateOf(ContentContext())
        val metadata = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val calls = java.util.concurrent.CopyOnWriteArrayList<VideoVariant>()
        val session = DesktopPlaybackSession("Title", listOf(video), 0, 7_000L, DesktopPlayerOptions(),
            { _, _, _ -> }, resolve = { item, _ ->
                calls.add(item)
                if (calls.size == 1) media.copy(runtimeMetadataResolved = false)
                else {
                    metadata.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
            })
        val engines = mutableListOf<Engine>()
        val scene = playerScene(session, engines, context = { context.value })
        var time = 0L
        suspend fun frame() {
            scene.render(time).close()
            time += 16_000_000L
            delay(5)
        }
        try {
            withTimeout(5_000) {
                while (engines.firstOrNull()?.playing != true || !metadata.isCompleted) frame()
                val original = engines.single()
                original.state.value = VideoSnapshot(VideoPhase.Playing, 8_000L, 30_000L)
                repeat(3) { frame() }
                context.value = context.value.copy(offline = true)
                while (!cancelled.isCompleted) frame()
                repeat(3) { frame() }
                assertSame(original, engines.single())
                assertFalse(original.closed)
                assertEquals(true, original.playing)
                original.failure = PlaybackFailure(PlaybackFailureKind.SourceUnavailable)
                original.state.value = VideoSnapshot(VideoPhase.Failed, 9_000L)
                while (!original.closed) frame()
                repeat(3) { frame() }
                assertEquals(listOf(first.url), engines.map { it.input.location })
                assertEquals(listOf(video, video), calls.toList())
                assertTrue(session.finished.isActive)
            }
        } finally {
            scene.close()
            session.finished.cancel()
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test
    fun pendingOnlineRequestIsCancelledAndNextEpisodeRequiresReconnection() = runBlocking(Dispatchers.Swing) {
        val context = mutableStateOf(ContentContext(profileId = 12L))
        val next = video.copy(id = 43, episode = "2", index = 2)
        val calls = java.util.concurrent.CopyOnWriteArrayList<VideoVariant>()
        val cancelled = CompletableDeferred<Unit>()
        val session = DesktopPlaybackSession("Title", listOf(video, next), 0, 7_000L, DesktopPlayerOptions(),
            { _, _, _ -> }, resolve = { item, _ ->
                calls.add(item)
                if (item == video) try { awaitCancellation() } finally { cancelled.complete(Unit) }
                media
            })
        val engines = mutableListOf<Engine>()
        val scene = playerScene(session, engines, context = { context.value })
        var time = 0L
        suspend fun frame() {
            scene.render(time).close()
            time += 16_000_000L
            delay(5)
        }
        fun advance() {
            scene.sendKeyEvent(KeyEvent(Key.PageDown, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.PageDown, KeyEventType.KeyUp))
        }
        try {
            withTimeout(5_000) {
                while (calls.isEmpty()) frame()
                context.value = context.value.copy(offline = true)
                while (!cancelled.isCompleted) frame()
                repeat(5) { frame() }
                advance()
                repeat(5) { frame() }
                context.value = context.value.copy(offline = false)
                repeat(5) { frame() }
                assertEquals(listOf(video), calls.toList())
                assertTrue(engines.isEmpty())
                advance()
                while (engines.firstOrNull()?.playing != true) frame()
                assertEquals(listOf(video, next), calls.toList())
                assertEquals(0L, engines.single().input.startMs)
            }
        } finally {
            scene.close()
            session.finished.cancel()
        }
    }

    private inner class DeferredMetadata {
        val calls = java.util.concurrent.CopyOnWriteArrayList<VideoVariant>()
        val release = CompletableDeferred<Unit>()
        val completed = CompletableDeferred<Unit>()
        val selected = video.copy(player = "CVH")
        val next = selected.copy(id = 43, episode = "2", index = 2, url = "https://player.test/2")

        suspend fun resolve(item: VideoVariant): ResolvedVideoStream {
            calls.add(item)
            if (item == next) return media.copy(url = "https://a.test/episode2.mp4", subtitles = emptyList())
            if (calls.size == 1) return media.copy(
                subtitles = emptyList(), runtimeMetadataResolved = false,
                alternatives = listOf(second, second.copy(url = "https://third.test/p.mp4")),
            )
            release.await()
            completed.complete(Unit)
            return media.copy(url = "https://metadata.test/another.mp4", maxVideoHeight = 1080)
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private fun checkDeferredMetadata(replaceFirst: Boolean) = runBlocking(Dispatchers.Swing) {
        val metadata = DeferredMetadata()
        val session = DesktopPlaybackSession(
            "Title", listOf(metadata.selected, metadata.next), 0, 7_000L, DesktopPlayerOptions(), { _, _, _ -> },
            resolve = { item, _ -> metadata.resolve(item) },
        )
        val engines = mutableListOf<Engine>()
        val scene = playerScene(session, engines)
        var time = 0L
        suspend fun frame() {
            scene.render(time).close()
            time += 16_000_000L
            delay(5)
        }
        suspend fun changeEpisode(): Engine {
            engines.single().state.value = VideoSnapshot(VideoPhase.Playing, 8_000L, 30_000L)
            repeat(5) { frame() }
            scene.sendKeyEvent(KeyEvent(Key.PageDown, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.PageDown, KeyEventType.KeyUp))
            while (engines.getOrNull(1)?.playing == null) frame()
            return engines[1]
        }
        try {
            withTimeout(5_000) {
                while (engines.firstOrNull()?.playing != true || metadata.calls.size < 2) frame()
                val original = engines.single()
                assertTrue(original.input.subtitles.isEmpty())
                val active = if (replaceFirst) changeEpisode() else original
                metadata.release.complete(Unit)
                if (!replaceFirst) while (!metadata.completed.isCompleted) frame()
                repeat(5) { frame() }
                val expected = listOf(metadata.selected, metadata.selected)
                assertEquals(if (replaceFirst) expected + metadata.next else expected, metadata.calls.toList())
                assertSame(active, engines.last())
                assertEquals(if (replaceFirst) "https://a.test/episode2.mp4" else first.url, active.input.location)
                assertFalse(active.closed)
                assertTrue(active.input.subtitles.isEmpty())
                assertTrue(session.finished.isActive)
                assertEquals(replaceFirst, original.closed)
            }
        } finally {
            metadata.release.complete(Unit)
            scene.close()
            session.finished.cancel()
        }
    }

    @Test
    fun failureWithoutARefreshableProviderNeverOpensAnotherAddress() = runBlocking(Dispatchers.Swing) {
        val preferences = DesktopPreferences().apply { changePlayerSpeed(PlayerSpeed.X125) }
        val session = DesktopPlaybackSession("Title", listOf(video), 0, 7_000L, preferences.player, { _, _, _ -> },
            resolve = { _, _ -> media })
        val engines = mutableListOf<Engine>()
        val scene = playerScene(session, engines, preferences = preferences)
        var time = 0L
        suspend fun until(condition: () -> Boolean) = withTimeout(5_000) {
            while (!condition()) {
                scene.render(time).close()
                time += 16_000_000L
                delay(5)
            }
        }
        try {
            until { engines.firstOrNull()?.playing == true }
            val original = engines.single()
            assertEquals(7_000L, original.input.startMs)
            assertEquals(PlayerSpeed.X125.value, original.input.speed)
            assertEquals(listOf(caption.copy(headers = first.headers)), original.input.subtitles)
            assertEquals(first.headers, original.input.headers)
            // Allow the surface to process the playing frame before the engine reports a pause.
            original.state.value = VideoSnapshot(VideoPhase.Playing, 8_000L, 30_000L)
            yield()
            scene.render(time).close()
            time += 16_000_000L
            yield()
            original.state.value = VideoSnapshot(VideoPhase.Paused, 9_000L, 30_000L)
            until { session.resume(video) == 9_000L }
            preferences.changePlayerSpeed(PlayerSpeed.X075)
            original.failure = PlaybackFailure(PlaybackFailureKind.SourceUnavailable)
            original.state.value = original.state.value.copy(phase = VideoPhase.Failed)
            until { original.closed }
            repeat(6) { scene.render(time).close(); time += 16_000_000L; yield() }
            assertEquals(listOf(first.url), engines.map { it.input.location })
            assertEquals(9_000L, session.resume(video))
            assertTrue(session.finished.isActive)
        } finally {
            scene.close()
            session.finished.cancel()
        }
    }

    @Test
    fun decoderAndRateLimitFailuresCloseTheCurrentInputWithoutOpeningAMirror() = runBlocking(Dispatchers.Swing) {
        for (failure in listOf(
            PlaybackFailure(PlaybackFailureKind.PlayerError),
            PlaybackFailure(PlaybackFailureKind.SourceUnavailable, httpStatusCode = 429),
        )) {
            val selected = video.copy(player = "Alloha")
            var resolutions = 0
            val session = DesktopPlaybackSession("Title", listOf(selected), 0, 7_000L, DesktopPlayerOptions(),
                { _, _, _ -> }, resolve = { _, _ -> resolutions++; media })
            val engines = mutableListOf<Engine>()
            val scene = playerScene(session, engines)
            var time = 0L
            suspend fun frame() {
                scene.render(time).close()
                time += 16_000_000L
                delay(5)
            }
            try {
                withTimeout(5_000) {
                    while (engines.firstOrNull()?.playing != true) frame()
                    val original = engines.single()
                    original.failure = failure
                    original.state.value = VideoSnapshot(VideoPhase.Failed, 9_000L)
                    while (!original.closed) frame()
                    repeat(3) { frame() }
                    assertEquals(1, resolutions)
                    assertEquals(listOf(first.url), engines.map { it.input.location })
                    assertTrue(session.finished.isActive)
                }
            } finally {
                scene.close()
                session.finished.cancel()
            }
        }
    }

    @Test
    fun pendingTransportCommandsTargetTheReplacementAndNeverSeekTheRetainedEngine() = runBlocking(Dispatchers.Swing) {
        val retained = Engine(VideoInput(first.url))
        var remote: PlayerRemote? = null
        val positions = mutableListOf<Long>()
        val intents = mutableListOf<Boolean>()
        val events = PlayerEvents(
            back = {}, retry = {}, select = {}, progress = { _, _ -> }, ended = {},
            bindControls = { remote = it }, seek = { positions += it }, intent = { intents += it },
        )
        val pending = PlayerItem("Title", video.copy(durationSeconds = 120), listOf(video),
            retained.input, loading = true, resumeMs = 7_000L, retained = true)
        val scene = ImageComposeScene(960, 540, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                ClientVideoPlayer(pending, events, { retained }) { _, modifier -> Box(modifier) }
            }
        }
        try {
            withTimeout(5_000) {
                var time = 0L
                while (remote == null || retained.playing != false) {
                    scene.render(time).close()
                    time += 16_000_000L
                    delay(5)
                }
            }
            val controls = checkNotNull(remote)
            controls.seekBy(10_000L)
            controls.seekTo(500_000L)
            controls.setPlaying(false)
            assertEquals(listOf(17_000L, 120_000L), positions)
            assertEquals(listOf(false), intents)
            assertTrue(retained.seeks.isEmpty())
            assertEquals(false, retained.playing)
        } finally {
            scene.close()
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test
    fun remoteFailureRefreshesOnlyThePinnedSourceAndKeepsPosition() = runBlocking(Dispatchers.Swing) {
        val selected = video.copy(player = "Alloha")
        val resolutions = java.util.concurrent.CopyOnWriteArrayList<VideoVariant>()
        val refreshed = "https://fresh.test/p.mp4"
        val session = DesktopPlaybackSession("Title", listOf(selected), 0, 7_000L, DesktopPlayerOptions(),
            { _, _, _ -> },
            resolve = { item, _ ->
                resolutions.add(item)
                if (resolutions.size == 1) media else media.copy(url = refreshed, alternatives = emptyList())
            })
        val engines = mutableListOf<Engine>()
        val scene = playerScene(session, engines)
        var time = 0L
        suspend fun awaitEngine(index: Int): Engine = withTimeout(7_000) {
            while (engines.getOrNull(index)?.playing == null) {
                scene.render(time).close()
                time += 32_000_000L
                delay(32)
            }
            engines[index]
        }
        try {
            val firstEngine = awaitEngine(0)
            assertEquals(first.url, firstEngine.input.location)
            assertEquals(listOf(selected), resolutions.toList())
            firstEngine.failure = PlaybackFailure(PlaybackFailureKind.SourceUnavailable)
            firstEngine.state.value = VideoSnapshot(VideoPhase.Failed, 9_000L)
            val retry = awaitEngine(1)
            assertTrue(firstEngine.closed)
            assertEquals(listOf(first.url, refreshed), engines.map { it.input.location })
            assertEquals(refreshed, retry.input.location)
            assertEquals(9_000L, retry.input.startMs)
            assertEquals(true, retry.playing)
            assertEquals(listOf(selected, selected), resolutions.toList())
            assertTrue(session.finished.isActive)
        } finally {
            scene.close()
            session.finished.cancel()
        }
    }

    @Test
    fun transportCommandsCancelTheCountdownBeforeItCanChangeTheEpisode() = runBlocking(Dispatchers.Swing) {
        val engine = Engine(VideoInput(first.url))
        engine.state.value = VideoSnapshot(VideoPhase.Ended, 30_000L, 30_000L, seekable = true)
        val countdown = NextEpisodeCountdown(this, { AppSettings(nextEpisodeDelaySeconds = 5) }, { true }) {
            fail("cancelled automatic advance")
        }
        var remote: PlayerRemote? = null
        val events = PlayerEvents(
            back = {}, retry = {}, select = {}, progress = { _, _ -> }, ended = countdown::start,
            episodeAdvance = countdown, bindControls = { remote = it },
        )
        val item = PlayerItem("Title", video, listOf(video), engine.input)
        val scene = ImageComposeScene(960, 540, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                ClientVideoPlayer(item, events, { engine }) { _, modifier -> Box(modifier) }
            }
        }
        try {
            withTimeout(5_000) {
                var t = 0L
                while (countdown.remainingSeconds == 0) {
                    scene.render(t).close()
                    t += 16_000_000L
                    delay(5)
                }
            }
            val controls = checkNotNull(remote)
            controls.setPlaying(false)
            assertEquals(0, countdown.remainingSeconds)
            countdown.start()
            assertTrue(countdown.remainingSeconds > 0)
            controls.seekTo(500L)
            assertEquals(0, countdown.remainingSeconds)
            countdown.start()
            controls.setPlaying(true)
            assertEquals(0, countdown.remainingSeconds)
        } finally {
            countdown.cancel()
            scene.close()
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test
    fun cursorFollowsTheControlsOnlyInsideTheVideoSurface() = runBlocking(Dispatchers.Swing) {
        val engine = Engine(VideoInput(first.url))
        val item = PlayerItem("Title", video, listOf(video), engine.input)
        val fullscreen = mutableStateOf(false)
        val hidden = if (java.awt.GraphicsEnvironment.isHeadless()) PointerIcon.Crosshair else desktopHiddenCursor
        assertNotEquals(PointerIcon.Default, hidden)
        // ImageComposeScene has no AWT component. Observe the cursor Compose sends to its platform service.
        val serviceLocal = Class.forName("androidx.compose.ui.platform.CompositionLocalsKt")
            .getMethod("getLocalPointerIconService").invoke(null) as androidx.compose.runtime.CompositionLocal<*>
        val currentIcon = Class.forName("androidx.compose.ui.input.pointer.PointerIconService").getMethod("getIcon")
        var remote: PlayerRemote? = null
        lateinit var icon: () -> PointerIcon?
        val scene = ImageComposeScene(960, 540, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                val service = checkNotNull(serviceLocal.current)
                icon = { currentIcon.invoke(service) as PointerIcon? }
                val events = PlayerEvents(
                    back = { fail("Unexpected back") }, retry = { fail("Unexpected retry") },
                    select = { fail("Unexpected selection") }, progress = { _, _ -> error("Unexpected progress") },
                    ended = { fail("Unexpected end") }, fullscreen = fullscreen.value,
                    hiddenCursor = hidden, bindControls = { remote = it },
                )
                ClientVideoPlayer(item, events, { engine }) { _, modifier -> Box(modifier) }
            }
        }
        var time = 0L
        suspend fun settle() = repeat(5) {
            scene.render(time).close()
            time += 16_000_000L
            delay(5)
        }
        try {
            for (full in listOf(false, true)) {
                fullscreen.value = full
                settle()
                scene.sendPointerEvent(PointerEventType.Move, Offset(480f, 260f))
                settle()
                assertNotEquals(hidden, icon())
                checkNotNull(remote).hide()
                settle()
                assertEquals(hidden, icon())
                scene.sendPointerEvent(PointerEventType.Move, Offset(504f, 260f))
                settle()
                assertTrue(checkNotNull(remote).visible)
                assertNotEquals(hidden, icon())
                checkNotNull(remote).hide()
                settle()
                assertEquals(hidden, icon())
                scene.sendPointerEvent(PointerEventType.Exit, Offset(-1f, 260f))
                settle()
                assertNotEquals(hidden, icon())
            }
        } finally {
            scene.close()
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test
    fun playerCaptionVideoAndKeysSwitchTheSameFullscreenMode() = runBlocking(Dispatchers.Swing) {
        val changes = mutableListOf<Boolean>()
        val session = DesktopPlaybackSession("Title", listOf(video), 0, 7_000L, DesktopPlayerOptions(), { _, _, _ -> },
            resolve = { _, _ -> media })
        val engines = mutableListOf<Engine>()
        var maximizations = 0
        val frame = DesktopFrame(fullscreen = { changes += it }, maximize = { maximizations++ })
        val scene = playerScene(session, engines, frame)
        val frames = DesktopDialogFrames(scene, 6, 16_000_000L)
        val source = Canvas()
        val title = Offset(110f, 24f)
        val center = Offset(480f, 270f)
        suspend fun doubleClick(point: Offset) {
            scene.sendPointerEvent(PointerEventType.Move, point)
            frames.settle()
            val now = System.currentTimeMillis()
            for (count in 1..2) {
                val time = now + (count - 1) * 90
                val press = MouseEvent(source, MouseEvent.MOUSE_PRESSED, time, 0,
                    point.x.toInt(), point.y.toInt(), count, false, MouseEvent.BUTTON1)
                scene.sendPointerEvent(PointerEventType.Press, point, timeMillis = time, nativeEvent = press,
                    buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
                scene.sendPointerEvent(PointerEventType.Release, point, timeMillis = time + 20,
                    buttons = PointerButtons(), button = PointerButton.Primary)
            }
            frames.settle()
        }
        try {
            withTimeout(5_000) { while (engines.isEmpty()) frames.settle() }
            engines.single().state.value = VideoSnapshot(VideoPhase.Playing, 7_000L, 30_000L, seekable = true)
            frames.settle()
            doubleClick(title)
            assertEquals(listOf(false, true), changes)
            doubleClick(center)
            doubleClick(center)
            doubleClick(title)
            assertEquals(listOf(false, true, false, true, false), changes)
            doubleClick(title)
            frames.press(Key.F)
            frames.press(Key.F11)
            doubleClick(title)
            assertEquals(List(9) { it % 2 == 1 }, changes)
            assertEquals(0, maximizations)
            assertTrue(session.finished.isActive)
            assertTrue(engines.single().seeks.isEmpty())
        } finally {
            scene.close()
            session.finished.cancel()
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test
    fun videoDragsTheWindowWithAndWithoutControlsAndTheTimelineStillSeeks() = runBlocking(Dispatchers.Swing) {
        var drags = 0
        val snap = object : DesktopWindowSnap {
            override fun beginDrag() { drags++ }
            override fun close() = Unit
        }
        val session = DesktopPlaybackSession("Title", listOf(video), 0, 7_000L, DesktopPlayerOptions(), { _, _, _ -> },
            resolve = { _, _ -> media })
        val engines = mutableListOf<Engine>()
        val scene = playerScene(session, engines, DesktopFrame(snap = snap))
        var time = 0L
        suspend fun frame() {
            scene.render(time).close()
            time += 16_000_000L
            delay(5)
        }
        fun drag(y: Float) {
            val held = PointerButtons(isPrimaryPressed = true)
            scene.sendPointerEvent(PointerEventType.Press, Offset(110f, y), buttons = held, button = PointerButton.Primary)
            for (x in listOf(180f, 300f, 520f)) scene.sendPointerEvent(PointerEventType.Move, Offset(x, y), buttons = held)
            scene.sendPointerEvent(PointerEventType.Release, Offset(520f, y), buttons = PointerButtons(), button = PointerButton.Primary)
        }
        try {
            withTimeout(5_000) {
                while (engines.firstOrNull()?.playing != true) frame()
                val engine = engines.single()
                engine.state.value = VideoSnapshot(VideoPhase.Playing, 7_000L, 30_000L, seekable = true)
                repeat(5) { frame() }
                drag(24f)
                assertEquals(1, drags)
                scene.sendPointerEvent(PointerEventType.Move, Offset(110f, 160f))
                repeat(3) { frame() }
                drag(160f)
                frame()
                assertEquals(2, drags)
                assertTrue(engine.seeks.isEmpty())
                scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
                scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyUp))
                repeat(4) { frame() }
                drag(160f)
                repeat(4) { frame() }
                assertEquals(3, drags)
                // A second drag where the timeline used to be must still move the window.
                drag(464f)
                frame()
                assertEquals(4, drags)
                assertTrue(engine.seeks.isEmpty())
                assertEquals(true, engine.playing)
                val center = Offset(480f, 260f)
                scene.sendPointerEvent(PointerEventType.Press, center, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
                scene.sendPointerEvent(PointerEventType.Release, center, buttons = PointerButtons(), button = PointerButton.Primary)
                delay(400)
                repeat(5) { frame() }
                assertEquals(true, engine.playing)
                drag(464f)
                frame()
                assertEquals(4, drags)
                assertTrue(engine.seeks.last() > 7_000L)
            }
        } finally {
            scene.close()
            session.finished.cancel()
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test
    fun wheelAdjustsOnlyPlayerVolumeAndFeedbackDisappears() = runBlocking(Dispatchers.Swing) {
        val session = DesktopPlaybackSession("Title", listOf(video), 0, 7_000L, DesktopPlayerOptions(), { _, _, _ -> },
            resolve = { _, _ -> media })
        val engines = mutableListOf<Engine>()
        val scene = playerScene(session, engines)
        var time = 0L
        suspend fun frame() {
            scene.render(time).close()
            time += 16_000_000L
            delay(5)
        }
        fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)
        fun nodes() = scene.semanticsOwners.flatMap { descendants(it.rootSemanticsNode) }
        fun feedback(percent: Int) = nodes().any { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.endsWith(" $percent%") }
        }
        fun scroll(y: Float, x: Float = 0f) {
            scene.sendPointerEvent(PointerEventType.Scroll, Offset(480f, 260f), scrollDelta = Offset(x, y))
        }
        fun key(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        }
        try {
            withTimeout(8_000) {
                while (engines.firstOrNull()?.playing != true) frame()
                val engine = engines.single()
                engine.state.value = VideoSnapshot(VideoPhase.Playing, 2_353_000L, 7_472_000L,
                    seekable = true, receivedThroughMs = 2_365_000L)
                repeat(4) { frame() }
                assertTrue(nodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "+00:12" }
                })
                assertFalse(feedback(100))
                scroll(0f, 1f)
                scroll(.5f)
                assertTrue(engine.volumes.isEmpty())
                scroll(.5f)
                scroll(1f)
                scroll(1f)
                repeat(4) { frame() }
                assertEquals(listOf(95, 90, 85), engine.volumes)
                assertTrue(feedback(85))
                key(Key.M)
                repeat(4) { frame() }
                assertTrue(feedback(0))
                key(Key.M)
                repeat(4) { frame() }
                assertEquals(85, engine.volumes.last())
                key(Key.Escape)
                repeat(4) { frame() }
                scroll(-9f)
                repeat(4) { frame() }
                assertEquals(100, engine.volumes.last())
                assertTrue(feedback(100))
                scroll(30f)
                repeat(4) { frame() }
                assertEquals(0, engine.volumes.last())
                assertTrue(feedback(0))
                delay(1_300)
                repeat(4) { frame() }
                assertFalse(feedback(0))
                key(Key.S)
                repeat(4) { frame() }
                scroll(-1f)
                assertEquals(0, engine.volumes.last())
                assertTrue(engine.seeks.isEmpty())
                assertEquals(true, engine.playing)
            }
        } finally {
            scene.close()
            session.finished.cancel()
        }
    }

    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    @Test
    fun playerMenusFollowButtonsWithoutDimmingOrPausingVideo() = runBlocking(Dispatchers.Swing) {
        val engine = Engine(VideoInput(first.url))
        engine.state.value = VideoSnapshot(VideoPhase.Playing, 7_000L, 30_000L, seekable = true)
        val variants = listOf(video, video.copy(player = "Other", id = 2, url = second.url),
            video.copy(id = 3, dubbing = "Dub")) +
            (2..40).map { video.copy(id = 100L + it, index = it, episode = it.toString()) }
        val item = PlayerItem("Title", video, variants, engine.input, qualities = listOf(SourceQuality(720), SourceQuality(480)))
        val width = mutableStateOf(1200.dp)
        val scene = ImageComposeScene(1200, 640, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                val session = rememberEpisodeSubtitles<SubtitleDocument>(video)
                val anchor = remember { ShelfPopupAnchor() }.takeIf { session.open }
                val open = rememberPlayerSubtitles(
                    session, video, "Title", ContentLanguage.Russian, true, emptyList(), off = true,
                    disable = {}, search = { error("Offline") }, decode = { _, _ -> error("No file") },
                    pick = { null }, applyFile = {}, popup = anchor,
                )
                val events = PlayerEvents(back = { fail("Player closed") }, retry = {}, select = { fail("Selection") },
                    progress = { _, _ -> }, ended = {}, subtitles = open, subtitlePopup = anchor)
                Box(Modifier.width(width.value)) {
                    ClientVideoPlayer(item, events, { engine }) { _, modifier -> Box(modifier.background(Color.White)) }
                }
            }
        }
        var time = 0L
        suspend fun settle() {
            repeat(10) { yield(); scene.render(time).close(); time += 40_000_000L }
        }
        fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)
        fun nodes() = scene.semanticsOwners.flatMap { descendants(it.rootSemanticsNode) }
        fun button(label: String) = nodes().first { label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
        fun panel() = nodes().singleOrNull { SemanticsProperties.PaneTitle in it.config }
        fun click(point: Offset, secondary: Boolean = false) {
            val button = if (secondary) PointerButton.Secondary else PointerButton.Primary
            scene.sendPointerEvent(PointerEventType.Press, point, button = button,
                buttons = PointerButtons(isPrimaryPressed = !secondary, isSecondaryPressed = secondary))
            scene.sendPointerEvent(PointerEventType.Release, point, button = button, buttons = PointerButtons())
        }
        fun key(key: Key) {
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp))
        }
        try {
            settle()
            val labels = listOf("Серии", "Качество", "Источник", "Озвучка", "Субтитры", "Скорость", "Громкость плеера")
            for ((index, label) in labels.withIndex()) {
                val bounds = button(label).boundsInWindow
                click(bounds.center)
                settle()
                val popup = assertNotNull(panel(), label).boundsInWindow
                assertTrue(popup.bottom <= bounds.top && bounds.top - popup.bottom < 12f, "$label $bounds $popup")
                assertTrue(bounds.center.x in popup.left..popup.right && popup.right <= 1200 && popup.top >= 0, "$label $popup")
                scene.render(time).use { image ->
                    Bitmap.makeFromImage(image).use { assertEquals(Color.White.toArgb(), it.getColor(160, 300), label) }
                }
                if (label == "Громкость плеера") {
                    val slider = nodes().single { SemanticsActions.SetProgress in it.config && it.boundsInWindow.height > it.boundsInWindow.width }.boundsInWindow
                    click(Offset(slider.center.x, slider.bottom - 20))
                    settle()
                    assertTrue(engine.volumes.last() < 25)
                    click(Offset(slider.center.x, slider.top + 20))
                    settle()
                    assertTrue(engine.volumes.last() > 75)
                    val before = engine.volumes.last()
                    scene.sendPointerEvent(PointerEventType.Scroll, slider.center, scrollDelta = Offset(0f, 1f))
                    settle()
                    assertEquals(before - 5, engine.volumes.last())
                    key(Key.DirectionUp)
                    settle()
                    assertEquals(before, engine.volumes.last())
                }
                when (index % 3) {
                    0 -> key(Key.Escape)
                    1 -> click(Offset(240f, 220f))
                    else -> click(popup.center, secondary = true)
                }
                settle()
                assertNull(panel(), label)
                assertTrue(nodes().any {
                    it.config.getOrNull(SemanticsProperties.Focused) == true && it.boundsInWindow == bounds
                }, "Focus did not return to $label")
                assertEquals(true, engine.playing)
                assertTrue(engine.seeks.isEmpty())
            }
            width.value = 360.dp
            settle()
            val more = button("Ещё").boundsInWindow
            click(more.center)
            settle()
            val options = assertNotNull(panel()).boundsInWindow
            assertTrue(more.center.x in options.left..options.right && options.bottom <= more.top)
            click(button("Скорость").boundsInWindow.center)
            settle()
            val compact = assertNotNull(panel()).boundsInWindow
            assertTrue(more.center.x in compact.left..compact.right && compact.bottom <= more.top, "$more $compact")
            width.value = 1200.dp
            settle()
            val speed = button("Скорость").boundsInWindow
            val expanded = assertNotNull(panel()).boundsInWindow
            assertTrue(speed.center.x in expanded.left..expanded.right && expanded.bottom <= speed.top)
            key(Key.Escape)
            settle()
            assertNull(panel())
            assertTrue(nodes().any {
                it.config.getOrNull(SemanticsProperties.Focused) == true && it.boundsInWindow == speed
            })
        } finally {
            scene.close()
        }
    }

    private class Engine(val input: VideoInput) : VideoEngine, DesktopPlaybackFailure {
        override var failure = PlaybackFailure(PlaybackFailureKind.PlayerError)
        override val state = MutableStateFlow(VideoSnapshot(positionMs = input.startMs))
        var closed = false
        var playing: Boolean? = null
        override fun play() { playing = true }
        override fun pause() { playing = false }
        val seeks = mutableListOf<Long>()
        override fun seekTo(positionMs: Long) { seeks += positionMs }
        val volumes = mutableListOf<Int>()
        override fun setVolume(percent: Int) { volumes += percent }
        override fun setSpeed(speed: Float) {}
        override fun close() { closed = true }
    }
}
