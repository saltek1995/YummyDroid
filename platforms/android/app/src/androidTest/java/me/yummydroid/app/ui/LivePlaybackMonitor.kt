package me.yummydroid.app.ui

import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/** Per-run Media3 observations and progress checks for the live provider test. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LivePlaybackMonitor(
    private val reusable: ReusableVideoPlayer,
    private val transport: LiveProviderTransport,
) {
    private val player = reusable.player
    private val terminal = transport.terminal
    private val failures = Collections.synchronizedList(mutableListOf<String>())
    private val loadingStarts = AtomicInteger()
    private val loadStopped = AtomicBoolean(false)
    private val peakBufferedMs = AtomicInteger()
    private val reachedReady = AtomicBoolean(false)
    private val rebuffers = AtomicInteger()
    private val audioUnderruns = AtomicInteger()
    private val firstFrameRecorded = AtomicBoolean()

    fun observe(baselineCvh: Boolean, resolveStarted: Long) {
        onMain {
            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int,
                    bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                    audioUnderruns.incrementAndGet()
                }

                override fun onLoadError(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo,
                    mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean) {
                    val detail = error.stackTraceToString().replace(Regex("https?://[^\\s]+"), "<url>")
                    android.util.Log.i(LIVE_PROVIDER_LOG, "loadError baseline=$baselineCvh bytes=${loadEventInfo.bytesLoaded} " +
                        "offset=${loadEventInfo.dataSpec.position} canceled=$wasCanceled detail=$detail")
                    if (error is androidx.media3.common.ParserException) {
                        failures += "parser:${error.message.replace(Regex("https?://[^\\s]+"), "<url>")}"
                        terminal.set(true)
                    }
                }
            })
            player.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (firstFrameRecorded.compareAndSet(false, true)) {
                        android.util.Log.i(LIVE_PROVIDER_LOG, "firstFrameAfterResolveStartMs=${SystemClock.elapsedRealtime() - resolveStarted}")
                    }
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) reachedReady.set(true)
                    if (playbackState == Player.STATE_BUFFERING && reachedReady.get()) rebuffers.incrementAndGet()
                }

                override fun onIsLoadingChanged(isLoading: Boolean) {
                    if (isLoading) loadingStarts.incrementAndGet() else loadStopped.set(true)
                }

                override fun onPlayerError(error: PlaybackException) {
                    failures += "player:${error.errorCodeName}"
                }
            })
        }
    }

    fun callbacks() = NativePlayerEventCallbacks(
        onPlaybackStarted = {}, onPlaybackEnded = {},
        onBufferingTimeout = { failures += "watchdog@$it"; terminal.set(true) },
        onAutoAdvance = {},
        onPlaybackError = { position, error ->
            failures += "lifecycle:${error.errorCodeName}@$position"; terminal.set(true)
        },
        onProgressSnapshot = { _, _ -> }, onDispose = {},
    )

    fun assertPlayback() {
        if (InstrumentationRegistry.getArguments().getString("liveFullEpisode") == "true" && !terminal.get()) {
            Thread.sleep(5_000L)
        }
        val requests = transport.requests
        val requestCount = transport.requestCount
        assertTrue("terminal=${transport.terminalReason.get()} requests=$requests", !terminal.get())
        assertTrue("playback failures=$failures requests=$requests", failures.isEmpty())
        assertTrue("request cap exceeded: ${requestCount.get()}", requestCount.get() <= LiveProviderTransport.MAX_REQUESTS)
        assertTrue("Playback rebuffered ${rebuffers.get()} times", rebuffers.get() == 0)
        assertTrue("Audio underruns: ${audioUnderruns.get()}", audioUnderruns.get() == 0)
        assertTrue("MediaItem was reloaded", loadRequests(player) == 1L)
    }

    fun logDiagnostics() {
        val requestCount = transport.requestCount
        android.util.Log.i(LIVE_PROVIDER_LOG, "requests=${requestCount.get()} loads=${loadRequests(player)} " +
            "loadingStarts=${loadingStarts.get()} stopped=${loadStopped.get()} peakBuffer=${peakBufferedMs.get()} " +
            "rebuffers=${rebuffers.get()} audioUnderruns=${audioUnderruns.get()} " +
            "terminal=${transport.terminalReason.get()} failures=$failures " +
            player.playbackLoadDiagnosticsText())
        reusable.providerSessionDiagnostics()?.let { android.util.Log.i(LIVE_PROVIDER_LOG, it) }
        transport.logRequestBatches()
    }

    fun pollPlayback(requiredFinalBufferMs: Long) {
        val started = SystemClock.elapsedRealtime()
        val window = PlaybackWindow(started)
        val progress = ObservedPlayback(started)
        var nextProviderUpdate = 0L
        var nextLog = 0L
        var completedRefills = false
        while (SystemClock.elapsedRealtime() < window.deadline) {
            val now = SystemClock.elapsedRealtime()
            val snapshot = onMain {
                if (now >= nextProviderUpdate) {
                    reusable.updateProviderState()
                    nextProviderUpdate = now + reusable.providerStateUpdateIntervalMs
                }
                PlaybackSnapshot(player.currentPosition, player.totalBufferedDuration, player.isLoading,
                    player.playbackState, reusable.networkProgress.receivedBytes)
            }
            progress.record(snapshot.positionMs, now)
            peakBufferedMs.updateAndGet { max(it, snapshot.bufferMs.coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
            if (now >= nextLog) {
                logSnapshot(snapshot)
                nextLog = now + 15_000L
            }
            if (stopPolling(window, snapshot, progress.playedMs)) return
            if (window.canFinish(now) && refillCyclesObserved() && snapshot.fullyBuffered(requiredFinalBufferMs)) {
                completedRefills = true
                break
            }
            Thread.sleep(250L)
        }
        assertRefillProgress(window.minimumPlaybackMs, completedRefills)
    }

    private fun stopPolling(window: PlaybackWindow, snapshot: PlaybackSnapshot, playedMs: Long): Boolean {
        if (terminal.get() || failures.isNotEmpty()) {
            onMain { player.stop() }
            return true
        }
        if (window.startupVerified(snapshot, playedMs)) {
            android.util.Log.i(LIVE_PROVIDER_LOG, "startupPlaybackVerified=true playedMs=$playedMs")
            return true
        }
        if (snapshot.state == Player.STATE_ENDED) {
            assertEpisodeEnd(window, playedMs)
            return true
        }
        return false
    }

    private fun refillCyclesObserved() = loadStopped.get() && loadingStarts.get() >= 3

    private fun logSnapshot(snapshot: PlaybackSnapshot) {
        android.util.Log.i(LIVE_PROVIDER_LOG, "pos=${snapshot.positionMs} buffer=${snapshot.bufferMs} loading=${snapshot.loading} " +
            "state=${snapshot.state} bytes=${snapshot.bytes} loads=${loadRequests(player)} " +
            player.playbackLoadDiagnosticsText())
        reusable.providerSessionDiagnostics()?.let { android.util.Log.i(LIVE_PROVIDER_LOG, it) }
    }

    private fun assertEpisodeEnd(window: PlaybackWindow, playedMs: Long) {
        onMain {
            assertTrue("Premature end: position=${player.currentPosition}, duration=${player.duration}",
                player.duration > 0L && player.currentPosition + 5_000L >= player.duration)
            assertTrue("Episode ended before the requested long-playback interval",
                player.currentPosition >= window.minimumPlaybackMs - 10_000L)
            assertTrue("Episode ended without completing refill cycles",
                refillCyclesObserved())
            if (window.fullEpisode) {
                assertTrue("Episode skipped playback: played=$playedMs duration=${player.duration}",
                    playedMs >= player.duration - 10_000L)
                android.util.Log.i(LIVE_PROVIDER_LOG, "episodeCompleted=true playedMs=$playedMs durationMs=${player.duration}")
            }
        }
    }

    private fun assertRefillProgress(minimumPlaybackMs: Long, completedRefills: Boolean) {
        onMain {
            assertTrue("Insufficient playback progress: ${player.currentPosition} ms; expected $minimumPlaybackMs ms",
                player.currentPosition >= minimumPlaybackMs - 10_000L)
            assertTrue("Two stop/refill cycles did not complete within the live-test window", completedRefills)
            assertTrue("Loader stopped after an unrecovered error",
                !player.playbackLoadDiagnosticsText().contains("loadStopped=true"))
        }
    }

    private class PlaybackWindow(private val started: Long) {
        private val requestedMinutes = InstrumentationRegistry.getArguments().getString("liveMinutes")
            ?.toLongOrNull()?.coerceIn(6L, 30L)
        val minimumPlaybackMs = requestedMinutes?.times(60_000L) ?: MIN_PLAYBACK_MS
        val fullEpisode = InstrumentationRegistry.getArguments().getString("liveFullEpisode") == "true"
        private val startupOnly = InstrumentationRegistry.getArguments().getString("liveStartupOnly") == "true"
        private val startupPlaybackMs = (InstrumentationRegistry.getArguments().getString("liveStartupSeconds")
            ?.toLongOrNull()?.coerceIn(15L, 120L) ?: 15L) * 1_000L
        val deadline = started + when {
            startupOnly -> startupPlaybackMs + 45_000L
            fullEpisode -> 40 * 60_000L
            else -> requestedMinutes?.plus(3L)?.times(60_000L) ?: MAX_PLAYBACK_MS
        }

        fun startupVerified(snapshot: PlaybackSnapshot, playedMs: Long) =
            startupOnly && snapshot.state == Player.STATE_READY && playedMs >= startupPlaybackMs

        fun canFinish(now: Long) = !fullEpisode && now - started >= minimumPlaybackMs
    }

    private data class PlaybackSnapshot(
        val positionMs: Long,
        val bufferMs: Long,
        val loading: Boolean,
        val state: Int,
        val bytes: Long,
    ) {
        fun fullyBuffered(requiredMs: Long) = !loading && bufferMs >= requiredMs
    }

    private companion object {
        const val MIN_PLAYBACK_MS = 6 * 60 * 1_000L
        const val MAX_PLAYBACK_MS = 9 * 60 * 1_000L
    }
}
