package me.yummydroid.app.ui

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.yummydroid.app.data.AllohaSessionDescriptor
import me.yummydroid.app.data.PlayerBufferPreset
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.VideoStreamResolver
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.defaultVideoPlaybackClient
import me.yummydroid.app.data.defaultVideoResolveClient
import okhttp3.Response
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Opt-in live-source smoke test. It resolves exactly one supplied cached video and makes no
 * attempt to replace or re-resolve it. `liveVideo` is base64 JSON with no persisted credentials.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class LiveProviderBufferingTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun gatedSingleLiveSourceUsesMaximumBufferWithoutRequestBurst() {
        val arguments = InstrumentationRegistry.getArguments()
        val encoded = arguments.getString("liveVideo").orEmpty()
        assumeTrue("Provide one base64 liveVideo JSON argument to enable this test", encoded.isNotBlank())
        val video = decodeVideo(encoded)
        val rawJournal = if (arguments.getString("liveRawHttpCapture") == "true")
            LiveAllohaHttpJournal(InstrumentationRegistry.getInstrumentation().targetContext) else null
        val observedBrowserLanguage = arguments.getString("liveAcceptLanguage")?.takeIf { it.isNotBlank() }
        val quality = arguments.getString("preferredQuality")?.let(::preferredQuality) ?: PreferredQuality.P1080
        val websiteBuffer = arguments.getString("liveBuffer") == "allohaWebsite"
        val transport = LiveProviderTransport(arguments, rawJournal, observedBrowserLanguage)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = resolver(context, arguments, rawJournal, transport)
        val resolveStarted = SystemClock.elapsedRealtime()
        val stream = resolve(resolver, video, quality, rawJournal, transport)
        val baselineCvh = arguments.getString("baselineCvh") == "true"
        transport.mediaHost.set(android.net.Uri.parse(stream.url).host)
        if (arguments.getString("liveRequireNativeBootstrap") == "true") {
            assertNativeBootstrap(rawJournal, stream)
        }
        logProvider(stream)
        android.util.Log.i(LIVE_PROVIDER_LOG, "stage=resolved provider=${stream.provider} mime=${stream.mimeType} session=${stream.sessionDescriptor?.javaClass?.simpleName} elapsed=${SystemClock.elapsedRealtime()-resolveStarted} observations=${transport.requests}")
        assertTrue("resolution hit terminal transport: ${transport.terminalReason.get()}", !transport.terminal.get())
        val reusable = createPlayer(context, stream, baselineCvh, websiteBuffer, transport)
        val monitor = LivePlaybackMonitor(reusable, transport)
        monitor.observe(baselineCvh, resolveStarted)
        playAndVerify(reusable, video, stream, quality, monitor, websiteBuffer)
    }

    private fun resolver(
        context: Context,
        arguments: Bundle,
        rawJournal: LiveAllohaHttpJournal?,
        transport: LiveProviderTransport,
    ) = VideoStreamResolver(
        context = context,
        client = defaultVideoResolveClient().newBuilder().apply {
            rawJournal?.let { eventListenerFactory(it.eventListenerFactory) }
        }.addInterceptor { chain ->
            if (arguments.getString("liveIgnoreSubtitles") == "true" &&
                chain.request().url.encodedPath.endsWith(".vtt", ignoreCase = true)) {
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("Local optional-caption fixture")
                    .body("WEBVTT\n\n".toResponseBody("text/vtt".toMediaType())).build()
            } else chain.proceed(chain.request())
        }.addNetworkInterceptor(transport.networkInterceptor).build(),
    )

    private fun resolve(
        resolver: VideoStreamResolver,
        video: VideoVariant,
        quality: PreferredQuality,
        rawJournal: LiveAllohaHttpJournal?,
        transport: LiveProviderTransport,
    ): ResolvedVideoStream = try {
        runBlocking(rawJournal?.let { me.yummydroid.app.data.AllohaBootstrapDiagnostics(it::bootstrap) }
            ?: kotlin.coroutines.EmptyCoroutineContext) {
            withTimeout(90_000L) {
                resolver.resolve(video, quality, waitForRuntimeSubtitles = true)
            }
        }
    } catch (error: Exception) {
        rawJournal?.resolutionFailure(error)
        val status = (error as? me.yummydroid.app.data.PlaybackHttpException)?.statusCode
        val detail = error.message?.takeIf { it.startsWith("Alloha: ") && it.matches(Regex("[A-Za-z0-9: =,._()-]{1,500}")) }
        android.util.Log.i(LIVE_PROVIDER_LOG, "stage=resolve error=${error.javaClass.simpleName} detail=$detail status=$status terminal=${transport.terminalReason.get()} observations=${transport.requests}")
        throw AssertionError("Live resolution stopped: ${error.javaClass.simpleName}; status=$status; terminal=${transport.terminalReason.get()}")
    }

    private fun assertNativeBootstrap(rawJournal: LiveAllohaHttpJournal?, stream: ResolvedVideoStream) {
        assertTrue("Expected minimal Alloha bootstrap, not browser-player fallback", rawJournal?.nativeBootstrapReady == true)
        val descriptor = stream.sessionDescriptor as? AllohaSessionDescriptor
        assertTrue("Expected a fresh native control session", descriptor != null &&
            descriptor.initialToken == null && descriptor.observedStartupEvents.isEmpty())
    }

    private fun logProvider(stream: ResolvedVideoStream) {
        (stream.sessionDescriptor as? AllohaSessionDescriptor)?.let { descriptor ->
            android.util.Log.i(LIVE_PROVIDER_LOG, "metadataRemainingMs=${descriptor.expiresAtEpochMs?.minus(System.currentTimeMillis())}")
            android.util.Log.i(LIVE_PROVIDER_LOG, "discoveryStartupEvents=${descriptor.observedStartupEvents}")
            val template = JSONObject(descriptor.playbackStartTemplate)
            fun safeProviderId(value: String?) = value?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]{0,32}")) }
            android.util.Log.i(LIVE_PROVIDER_LOG, "providerPair capturedHeight=${safeProviderId(template.optString("resolution"))} " +
                "capturedAudio=${safeProviderId(template.optString("track_id"))} selectedHeight=${stream.selectedVideoHeight} " +
                "selectedAudio=${safeProviderId(stream.providerAudioId)}")
            android.util.Log.i(LIVE_PROVIDER_LOG, "socketTemplateTypes=" + listOf("current_time", "resolution", "track_id", "speed", "subtitle", "ts")
                .associateWith { template.opt(it)?.javaClass?.simpleName })
        }
    }

    private fun createPlayer(
        context: Context,
        stream: ResolvedVideoStream,
        baselineCvh: Boolean,
        websiteBuffer: Boolean,
        transport: LiveProviderTransport,
    ) = onMain {
        createVideoPlayer(
            context = context,
            stream = stream,
            httpClient = (if (baselineCvh) defaultVideoResolveClient() else defaultVideoPlaybackClient())
                .newBuilder().addInterceptor(transport.socketInterceptor)
                .addNetworkInterceptor(transport.networkInterceptor).build(),
            renderersFactory = YummyRenderersFactory(context),
            loadControl = if (websiteBuffer) DefaultLoadControl.Builder()
                .setBufferDurationsMs(90_000, 90_000, 2_500, 5_000)
                .setPrioritizeTimeOverSizeThresholds(true).build()
            else PlayerBufferPreset.Maximum.toLoadControl(),
        )
    }

    private fun playAndVerify(
        reusable: ReusableVideoPlayer,
        video: VideoVariant,
        stream: ResolvedVideoStream,
        quality: PreferredQuality,
        monitor: LivePlaybackMonitor,
        websiteBuffer: Boolean,
    ) {
        val player = reusable.player
        val visible = mutableStateOf(true)
        try {
            compose.setContent {
                if (visible.value) {
                    AndroidView(factory = { viewContext -> PlayerView(viewContext).apply {
                        this.player = player
                        useController = false
                        keepScreenOn = true
                    } })
                    NativePlayerLifecycle(bufferingLifecycle(
                        reusable, stream, video.id, video.durationSeconds,
                        PlayerBufferPreset.Maximum, monitor.callbacks(), quality,
                    ))
                }
            }
            onMain { reusable.load(player, stream, MediaMetadata.EMPTY, "live:${video.id}", 0L, true) }
            monitor.pollPlayback(if (websiteBuffer) 60_000L else 120_000L)
            monitor.assertPlayback()
        } finally {
            onMain {
                player.stop()
                reusable.updateProviderState()
            }
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            onMain {
                monitor.logDiagnostics()
                reusable.closeProviderSession()
                player.release()
            }
        }
    }

    private fun decodeVideo(encoded: String): VideoVariant {
        val json = JSONObject(String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8))
        val sourceName = json.getString("sourceName")
        return VideoVariant(
            id = json.getLong("id"), animeId = json.getLong("animeId"), player = sourceName,
            dubbing = "live", episode = "live", url = json.getString("url"), index = 0,
            durationSeconds = json.optInt("durationSeconds", 0).takeIf { it > 0 }, views = 0L,
        )
    }

    private fun preferredQuality(value: String): PreferredQuality {
        return PreferredQuality.fromName(value)
            ?: PreferredQuality.fromHeight(value.removeSuffix("p").toIntOrNull())
            ?: PreferredQuality.P1080
    }
}
