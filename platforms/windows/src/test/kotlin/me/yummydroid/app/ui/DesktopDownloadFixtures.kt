package me.yummydroid.app.ui

import java.io.File
import kotlinx.coroutines.CoroutineScope
import me.yummydroid.app.DownloadPlan
import me.yummydroid.app.buildDownloadPlan
import me.yummydroid.app.data.DownloadBandwidthLimiter
import me.yummydroid.app.data.NoOpDownloadBandwidthLimiter
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.ResolvedVideoStream
import me.yummydroid.app.data.SourceQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.downloadPlanVoiceKey
import me.yummydroid.app.data.mimeTypeFromUrl
import me.yummydroid.app.data.resolveDownloadPlaybacks
import me.yummydroid.app.data.transferDownloadPlaybacks
import me.yummydroid.app.downloadTicketGroups
import okhttp3.OkHttpClient

// Queue and layout tests supply a local writer. Exercise the same resolver and plan as the client.
internal fun fixtureDownloads(
    scope: CoroutineScope,
    folder: File,
    transfer: suspend (VideoVariant, File, PreferredQuality, DownloadBandwidthLimiter, (Long, Long) -> Unit) -> File,
) = DesktopDownloads(scope, folder, resolveStream = { video, quality ->
    ResolvedVideoStream(
        video.url, video.url.mimeTypeFromUrl(), emptyMap(),
        selectedVideoHeight = quality.height,
        availableQualities = listOf(SourceQuality(720), SourceQuality(480)),
    )
}) { playback, directory, quality, limiter, report ->
    transfer(playback.video, directory, quality, limiter, report)
}.apply {
    // Tests with a static catalogue can resume the same fixture without a live provider.
    resolveVideos = { _, item -> listOf(item) }
}

internal fun fixturePlan(
    videos: List<VideoVariant>,
    quality: PreferredQuality = PreferredQuality.Auto,
    title: String = "Title",
): DownloadPlan {
    val first = videos.first()
    val voices = videos.filter { it.animeId == first.animeId }.downloadTicketGroups(emptySet(), playerEpisodeOrder)
    val plans = voices.map { voice ->
        val key = voice.source.downloadPlanVoiceKey
        buildDownloadPlan(first.animeId, title, voice.variants, listOf(quality), setOf(key), listOf(key), true).plan
    }
    return plans.first().copy(items = plans.flatMap { it.items })
}

internal suspend fun transferDesktopMp4(
    video: VideoVariant,
    downloads: File,
    client: OkHttpClient,
    quality: PreferredQuality = PreferredQuality.Auto,
    limiter: DownloadBandwidthLimiter = NoOpDownloadBandwidthLimiter,
    onProgress: (Long, Long) -> Unit = { _, _ -> },
): File {
    val playbacks = resolveDownloadPlaybacks(video, listOf(video), quality) { candidate, preference ->
        resolveDesktopMedia(candidate, preference, client, embedded = true)
    }
    return transferDownloadPlaybacks(playbacks) {
        transferResolvedDesktopMp4(it, downloads, client, quality, limiter, onProgress)
    }
}
