package me.yummydroid.app.ui

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.DeferredPlaybackSubtitle
import me.yummydroid.app.data.ResolvedEmbeddedSubtitleTrack
import me.yummydroid.app.data.ResolvedSubtitleTrack
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoVariant
import org.junit.After
import org.junit.Test
import org.robolectric.RuntimeEnvironment

@androidx.annotation.OptIn(UnstableApi::class)
class DeferredSubtitleRetryTest : RobolectricComposeFixture() {
    private val player = CaptionPlayer(TestTransportPlayer())
    private var current by mutableStateOf<ResolvedVideoStream?>(null)
    private var retry: (() -> Unit)? = null

    @After
    fun release() {
        player.release()
    }

    @Test
    fun retryOnlyLoadsFailedCaptionsAndAppliesOneUpdateWithoutLosingPauseOrMetadata() {
        val requests = AtomicInteger()
        val response = CompletableDeferred<String>()
        val english = failedCaption {
            requests.incrementAndGet()
            response.await()
        }
        val untouched = AtomicInteger()
        val french = DeferredPlaybackSubtitle { untouched.incrementAndGet(); null }
        val local = ResolvedSubtitleTrack("file:///local.vtt", "Local", "ja", "text/vtt")
        mount(stream(track("en", english), track("fr", french), local))
        compose.runOnIdle {
            val action = checkNotNull(retry)
            action()
            action()
        }
        compose.waitUntil(5_000) { requests.get() > 0 }
        assertEquals(0, player.replacements)
        response.complete("file:///english.vtt")
        compose.waitUntil(5_000) { player.replacements > 0 && retry == null }
        compose.runOnIdle {
            assertEquals(1, requests.get())
            assertEquals(0, untouched.get())
            assertEquals(1, player.replacements)
            assertEquals(listOf("file:///english.vtt", "memory://captions/fr.vtt", "file:///local.vtt"), player.uris)
            assertEquals("Episode 3", player.item.mediaMetadata.title)
            assertEquals(35_000L, player.currentPosition)
            assertFalse(player.playWhenReady)
        }
    }

    @Test
    fun oneFailedTrackRemainsRetryableWhenAnotherTrackRecovers() {
        val recovered = failedCaption { "file:///english.vtt" }
        val unavailable = failedCaption { null }
        mount(stream(track("en", recovered), track("fr", unavailable)))
        compose.runOnIdle { checkNotNull(retry).invoke() }
        compose.waitUntil(5_000) { player.replacements == 1 }
        compose.runOnIdle {
            assertFalse(recovered.failed.value)
            assertTrue(unavailable.failed.value)
            assertTrue(retry != null)
            assertEquals(listOf("file:///english.vtt", "memory://captions/fr.vtt"), player.uris)
        }
    }

    @Test
    fun newPlaybackAtTheSameUrlCancelsTheOldLoadAndCanRetryImmediately() {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val old = failedCaption {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        val original = stream(track("en", old))
        mount(original)
        compose.runOnIdle { checkNotNull(retry).invoke() }
        compose.waitUntil(5_000) { started.isCompleted }
        val replacement = failedCaption { "file:///replacement.vtt" }
        val next = original.copy(playbackGeneration = 2L, subtitles = listOf(track("fr", replacement)))
        compose.runOnIdle {
            player.item = next.toMediaItem()
            current = next
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { cancelled.isCompleted }
        compose.runOnIdle {
            assertTrue(old.failed.value)
            assertEquals(0, player.replacements)
            checkNotNull(retry).invoke()
        }
        compose.waitUntil(5_000) { player.replacements == 1 && retry == null }
        assertEquals(listOf("file:///replacement.vtt"), player.uris)
    }

    @Test
    fun closingThePlayerDuringBufferingRemovesThePendingUpdateListener() {
        val loader = failedCaption { "file:///ready.vtt" }
        player.transport.transition(Player.STATE_BUFFERING)
        mount(stream(track("en", loader)))
        compose.runOnIdle { checkNotNull(retry).invoke() }
        compose.waitUntil(5_000) { player.waitingForReady }
        compose.runOnIdle {
            assertEquals(0, player.replacements)
            current = null
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { !player.waitingForReady }
        compose.runOnIdle { player.transport.transition(Player.STATE_READY) }
        compose.runOnIdle {
            assertEquals(0, player.replacements)
            assertEquals(listOf("memory://captions/en.vtt"), player.uris)
        }
    }

    @Test
    fun lateCaptionMetadataUpdatesOnlyThePausedEpisodeItBelongsTo() {
        val pending = ResolvedSubtitleTrack("memory://captions/pending.vtt", "English", "en", "text/vtt")
        val ready = pending.copy(uri = "file:///ready.vtt")
        var source by mutableStateOf(stream(pending))
        val episode = VideoVariant(
            3, 1, "Local", dubbing = "Studio", episode = "3", url = source.url,
            index = 3, durationSeconds = 100, views = 0,
        )
        val engine = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            player.pause()
            player.item = source.toMediaItem()
            lateinit var presentation: NativePlayerSubtitlePresentation
            compose.setContent {
                presentation = rememberNativePlayerSubtitlePresentation(
                    stream = source, currentVideo = episode, player = engine, mediaItemPlayer = player,
                    playerControlTexts = defaultPlayerControlTexts, sourceSubtitleLabel = "Subtitles",
                    playbackMetadataLoading = true, sourceOptions = emptyList(), tracks = Tracks.EMPTY,
                )
            }
            compose.runOnIdle {
                assertTrue(presentation.loading)
                assertTrue(player.uris.isEmpty())
                source = stream(ready).copy(
                    embeddedSubtitles = listOf(ResolvedEmbeddedSubtitleTrack("cc", "Signs", "ja")),
                )
            }
            compose.runOnIdle {
                assertFalse(presentation.loading)
                assertEquals(listOf(ready.uri), player.uris)
                player.item = MediaItem.fromUri("file:///next.mp4")
                source = stream(ready.copy(uri = "file:///newer.vtt"))
            }
            compose.runOnIdle {
                assertEquals(1, player.replacements)
                assertEquals("file:///next.mp4", player.item.localConfiguration?.uri.toString())
                assertTrue(player.uris.isEmpty())
            }
        } finally {
            engine.release()
        }
    }

    private fun mount(stream: ResolvedVideoStream) {
        player.pause()
        player.item = stream.toMediaItem(MediaMetadata.Builder().setTitle("Episode 3").build())
        current = stream
        compose.setContent {
            val action = current?.let { rememberDeferredSubtitleRetry(it, player, reusable = null) }
            SideEffect { retry = action }
        }
    }

    private fun stream(vararg tracks: ResolvedSubtitleTrack) = ResolvedVideoStream(
        "file:///episode.mp4", "video/mp4", emptyMap(), subtitles = tracks.toList(), playbackGeneration = 1L,
    )

    private fun track(language: String, loader: DeferredPlaybackSubtitle) = ResolvedSubtitleTrack(
        "memory://captions/$language.vtt", language, language, "text/vtt", deferredLoad = loader,
    )

    private fun failedCaption(retryLoad: suspend () -> String?): DeferredPlaybackSubtitle {
        var firstAttempt = true
        val loader = DeferredPlaybackSubtitle {
            if (firstAttempt) {
                firstAttempt = false
                throw IOException("Caption unavailable")
            }
            retryLoad()
        }
        runBlocking { assertNull(loader.resolve()) }
        return loader
    }

    private class CaptionPlayer(val transport: TestTransportPlayer) : ForwardingPlayer(transport) {
        lateinit var item: MediaItem
        var replacements = 0
            private set
        private val listeners = mutableSetOf<Player.Listener>()
        val waitingForReady get() = listeners.isNotEmpty()
        val uris get() = checkNotNull(item.localConfiguration).subtitleConfigurations.map { it.uri.toString() }

        override fun getCurrentMediaItem() = item
        override fun replaceMediaItem(index: Int, mediaItem: MediaItem) {
            assertEquals(currentMediaItemIndex, index)
            item = mediaItem
            replacements++
        }

        override fun addListener(listener: Player.Listener) {
            listeners += listener
            super.addListener(listener)
        }

        override fun removeListener(listener: Player.Listener) {
            listeners -= listener
            super.removeListener(listener)
        }
    }
}
