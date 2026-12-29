package me.yummydroid.app.data

import android.webkit.CookieManager

internal object AndroidPlaybackCookieProvider : PlaybackCookieProvider {
    override fun cookieFor(url: String): String? {
        return runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
    }
}

fun VideoVariant.offlinePlayback(preferredQuality: PreferredQuality): ResolvedPlayback? =
    forOfflineQuality(preferredQuality).selectedOfflinePlayback()

fun VideoVariant.selectedOfflinePlayback(): ResolvedPlayback? {
    val file = primaryOfflineFile() ?: return null
    if (!file.playbackUrl.startsWith("file:") && !file.playbackUrl.startsWith("content:")) return null
    return ResolvedPlayback(this, ResolvedVideoStream(url = file.playbackUrl, mimeType = file.mimeType, headers = emptyMap()))
}

data class DownloadProgressInfo(
    val fraction: Float,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val bytesPerSecond: Long = 0L,
    val qualityTitle: String = "",
    val voiceTitle: String = "",
)

val VideoVariant.downloadEpisodeSlotKey: String
    get() = matchingEpisodeKey

fun VideoVariant.downloadedEpisodeCountForVoice(variants: List<VideoVariant>): Int {
    val voiceKey = downloadPlanVoiceKey
    return variants
        .asSequence()
        .filter { it.downloadPlanVoiceKey == voiceKey && it.isOfflineAvailable }
        .map { it.episodeDownloadSlotKey() }
        .distinct()
        .count()
}

private fun VideoVariant.episodeDownloadSlotKey(): String = matchingEpisodeKey
