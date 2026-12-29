package me.yummydroid.app.ui

import me.yummydroid.app.data.normalized
import me.yummydroid.app.data.playbackRequest
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.BrowserStreamRuntime
import me.yummydroid.app.data.ResolvedPlayback
import me.yummydroid.app.data.ClientStreamResolver
import java.util.concurrent.TimeUnit
import me.yummydroid.app.data.DownloadBandwidthLimiter
import me.yummydroid.app.data.DownloadSourcePolicy
import me.yummydroid.app.data.supportsDownload
import me.yummydroid.app.data.directDownloadUrl
import me.yummydroid.app.data.AppSettings
import java.io.File
import java.io.IOException
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.URI
import me.yummydroid.app.player.playbackWebUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.defaultVideoDownloadClient
import me.yummydroid.app.data.externalVideoUrl
import okhttp3.Dns

internal fun desktopPlaybackSource(video: VideoVariant): URI? {
    val url = if (video.isExternalVideo) video.externalVideoUrl() else video.playbackRequest()?.url
    return url?.let(::desktopWebUri)
}

internal fun desktopWebUri(url: String): URI? = playbackWebUri(url)

internal interface DesktopVideoPlayer {
    val session: DesktopPlaybackSession? get() = null

    /** Set only when the selected episode was still naturally ended at normal player close. */
    val completedVideoId: Long? get() = null

    suspend fun playEpisodes(
        title: String, playback: DesktopEpisodePlayback, resumeMs: Long,
        onProgress: (VideoVariant, Long, Long) -> Unit,
    )

    suspend fun playRecordings(
        queue: DesktopRecordingQueue,
        resumeMs: Long,
        onProgress: (DesktopDownloads.Recording, Long, Long) -> Unit,
    )
}

/** Window placement belongs to this host. */
internal data class DesktopPlayerOptions(
    val fullscreen: Boolean = false,
    val client: AppSettings = AppSettings(),
) {
    companion object {
        val subtitleChoices = listOf(0.75, 1.0, 1.25, 1.5)
    }

    fun normalized() = copy(client = client.normalized())
}

internal val URI.isHlsManifest: Boolean get() = rawPath.endsWith(".m3u8", ignoreCase = true)

internal fun desktopDownloadSource(video: VideoVariant): URI? =
    video.directDownloadUrl()?.let(::desktopWebUri)

internal fun canDownloadDesktopVideo(video: VideoVariant): Boolean =
    video.supportsDownload(DownloadSourcePolicy.Mp4ProviderResolver)

/** The shared resolver owns provider selection and request context. This host only accepts public HTTPS media. */
internal suspend fun resolveDesktopMedia(
    video: VideoVariant, quality: PreferredQuality, client: OkHttpClient,
    embedded: Boolean = false, screenHeightPx: Int? = null,
    waitForRuntimeSubtitles: Boolean = true,
): ResolvedVideoStream {
    if (desktopPlaybackSource(video) == null) throw IOException("Нет источника для встроенного плеера.")
    val transport = client.newBuilder()
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            if (desktopWebUri(request.url.toString()) == null) throw IOException("Недоступный адрес источника.")
            chain.proceed(request)
        }.build()
    val stream = if (embedded) {
        BrowserStreamRuntime(WindowsPlaybackBrowser, transport).resolve(video, quality, waitForRuntimeSubtitles, screenHeightPx)
    } else ClientStreamResolver(transport).resolve(video, quality, waitForRuntimeSubtitles, screenHeightPx)
    if ((!embedded && stream.isBrowserFrame) || desktopWebUri(stream.url) == null) throw IOException("Недоступный адрес потока.")
    return stream
}

internal fun desktopMp4FileName(video: VideoVariant, quality: PreferredQuality = PreferredQuality.Auto): String {
    val suffix = quality.height?.let { "-${it}p" }.orEmpty()
    return "YummyDroid-${video.animeId}-${video.id}$suffix.mp4"
}

internal val desktopDownloadClient by lazy {
    defaultVideoDownloadClient().newBuilder()
        .followRedirects(true)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            if (desktopWebUri(request.url.toString()) == null) throw IOException("Недоступный адрес загрузки.")
            chain.proceed(request)
        }
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).filterNot {
                    it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress ||
                        it.isSiteLocalAddress || it.isMulticastAddress ||
                        (it.address.size == 16 && (it.address[0].toInt() and 0xfe) == 0xfc)
                }
        })
        .build()
}

internal fun hasDesktopMp4Header(header: ByteArray, length: Long): Boolean =
    me.yummydroid.app.data.hasMp4Header(header, length)

internal suspend fun resolveDesktopDownloadStream(video: VideoVariant, quality: PreferredQuality): ResolvedVideoStream =
    withContext(Dispatchers.IO) {
        resolveDesktopMedia(video, quality, desktopDownloadClient, embedded = true)
    }

/** Save a standalone MP4. A total of -1 means unknown, 0 means indexing a completed stream. */
internal suspend fun downloadDesktopMp4(
    playback: ResolvedPlayback,
    downloads: File,
    quality: PreferredQuality,
    limiter: DownloadBandwidthLimiter,
    onProgress: (Long, Long) -> Unit = { _, _ -> },
): File = withContext(Dispatchers.IO) {
    transferResolvedDesktopMp4(playback, downloads, desktopDownloadClient, quality, limiter, onProgress)
}
