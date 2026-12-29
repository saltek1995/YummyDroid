package me.yummydroid.app.data

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

// PlaybackStreamModels
data class ResolvedPlayback(
    val video: VideoVariant,
    val stream: ResolvedVideoStream,
)

data class ResolvedVideoStream(
    val url: String,
    val mimeType: String?,
    val headers: Map<String, String>,
    val maxVideoHeight: Int? = null,
    val availableQualities: List<SourceQuality> = emptyList(),
    val selectedVideoHeight: Int? = null,
    val fallbackUrls: List<String> = emptyList(),
    val skipPlaybackProbe: Boolean = false,
    val subtitles: List<ResolvedSubtitleTrack> = emptyList(),
    val embeddedSubtitles: List<ResolvedEmbeddedSubtitleTrack> = emptyList(),
    val hasEmbeddedSubtitles: Boolean = false,
    val sourceSubtitleSourceKeys: Set<String> = emptySet(),
    val runtimeMetadataResolved: Boolean = false,
    val provider: PlaybackProvider = PlaybackProvider.Unknown,
    val sessionDescriptor: PlaybackSessionDescriptor? = null,
    val alternatives: List<PlaybackStreamAlternative> = emptyList(),
    val playbackGeneration: Long = 0L,
    val providerAudioId: String? = null,
    val cvhRequestRecovery: CvhMediaRequestRecovery? = null,
    val subtitleValidationFailed: Boolean = false,
) {
    val isBrowserFrame: Boolean
        get() = mimeType == "text/html" && skipPlaybackProbe && runtimeMetadataResolved

    val isYummyFrame: Boolean
        get() = provider == PlaybackProvider.Yummy && mimeType == "text/html"

    val hasResolvedSubtitles: Boolean
        get() = subtitles.isNotEmpty() || embeddedSubtitles.isNotEmpty()

    val hasSubtitles: Boolean
        get() = hasResolvedSubtitles || hasEmbeddedSubtitles
}

fun ResolvedVideoStream.sourceResolutionHeight(): Int {
    return (
        availableQualities.mapNotNull { it.height } +
            listOfNotNull(maxVideoHeight, selectedVideoHeight)
        )
        .mapNotNull { it.validVideoQualityHeight() }
        .maxOrNull()
        ?: 0
}

// VideoHttpClients
fun defaultVideoResolveClient(): OkHttpClient {
    return OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
}

fun defaultVideoPlaybackClient(): OkHttpClient {
    // A media response can stay open while playback is paused or the buffer is full.
    // Keep stalled reads bounded, but never expire the entire streaming response.
    return defaultVideoResolveClient().newBuilder()
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()
}

fun ResolvedVideoStream.isHlsStream(): Boolean {
    return (mimeType.playbackMimeType() ?: url.mimeTypeFromUrl()) == "application/x-mpegURL"
}

fun ResolvedVideoStream.isDashStream(): Boolean {
    return (mimeType.playbackMimeType() ?: url.mimeTypeFromUrl()) == "application/dash+xml"
}

fun ResolvedVideoStream.directDownloadExtension(): String = when (mimeType.playbackMimeType()) {
    "video/webm" -> "webm"
    "video/x-matroska" -> "mkv"
    "video/mp4" -> "mp4"
    else -> url.fileExtensionForDownload()
}
