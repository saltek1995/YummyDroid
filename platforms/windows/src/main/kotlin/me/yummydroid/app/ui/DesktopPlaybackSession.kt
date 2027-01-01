package me.yummydroid.app.ui

import androidx.compose.runtime.*
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.ContentContext
import me.yummydroid.app.data.*
import me.yummydroid.app.offlinePlaybackCandidates
import me.yummydroid.app.player.resolvedPlaybackDurationMs
import me.yummydroid.app.titleAccess
import me.yummydroid.app.ui.DesktopDownloads.Recording

/** Bridges the lifetime of an inline player to the shelf's cancellable history transaction. */
internal class DesktopPlayback(
    private val resolve: (suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream)? = null,
    private val options: () -> DesktopPlayerOptions = { DesktopPlayerOptions() },
) : DesktopVideoPlayer {
    override var session by mutableStateOf<DesktopPlaybackSession?>(null)
        private set
    override var completedVideoId: Long? = null
        private set

    private suspend fun present(next: DesktopPlaybackSession) {
        check(session == null)
        completedVideoId = null
        session = next
        try {
            completedVideoId = next.finished.await()
        } finally {
            next.finished.cancel()
            session = null
        }
    }

    override suspend fun playEpisodes(
        title: String, playback: DesktopEpisodePlayback, resumeMs: Long,
        onProgress: (VideoVariant, Long, Long) -> Unit,
    ) = present(DesktopPlaybackSession(
        title, playback.queue.episodes, playback.queue.startIndex, resumeMs, options().normalized(), onProgress,
        downloads = playback.files, resolve = resolve,
    ))

    override suspend fun playRecordings(
        queue: DesktopRecordingQueue, resumeMs: Long, onProgress: (Recording, Long, Long) -> Unit,
    ) {
        val settings = options().normalized()
        // The constructor revalidates the selected file after the queue scan.
        val next = withContext(Dispatchers.IO) {
            DesktopPlaybackSession(queue, resumeMs, settings, onProgress)
        }
        // A viewer change cancels the caller while the filesystem may still be busy.
        currentCoroutineContext().ensureActive()
        present(next)
    }
}

internal class DesktopPlaybackSession(
    val title: String,
    val videos: List<VideoVariant>,
    startIndex: Int,
    resumeMs: Long,
    val options: DesktopPlayerOptions,
    private val onProgress: (VideoVariant, Long, Long) -> Unit,
    val initialQuality: PreferredQuality? = null,
    private val downloads: Map<VideoVariant, Recording> = emptyMap(),
    val offline: Boolean = false,
    private val unavailable: List<VideoVariant> = emptyList(),
    val resolve: (suspend (VideoVariant, PreferredQuality) -> ResolvedVideoStream)? = null,
) {
    constructor(
        queue: DesktopRecordingQueue, resumeMs: Long,
        options: DesktopPlayerOptions = DesktopPlayerOptions(),
        onProgress: (Recording, Long, Long) -> Unit = { _, _, _ -> },
    ) : this(
        queue.recordings.getOrNull(queue.startIndex)?.displayTitle.orEmpty(),
        queue.files.keys.toList(),
        queue.startIndex, resumeMs, options,
        { video, time, duration -> queue.files[video]?.let { onProgress(it, time, duration) } },
        initialQuality = queue.preferredQuality, downloads = queue.files, offline = true, unavailable = queue.unavailable,
    ) {
        if (!queue.isConsistent()) throw IOException("Некорректный список загрузок.")
        localPath(initial)
    }

    val initial = videos.getOrNull(startIndex) ?: throw IOException("Серия недоступна.")
    val finished = CompletableDeferred<Long?>()
    private val positions = mutableMapOf(initial to resumeMs.coerceAtLeast(0))

    init {
        if (videos.any { it.animeId != initial.animeId }) throw IOException("Недоступная серия.")
    }

    fun access(context: ContentContext) = context.titleAccess(initial.animeId, offlineContent = offline)

    fun localVariant(video: VideoVariant, quality: PreferredQuality, screenHeightPx: Int?): VideoVariant? =
        if (video.isOfflineAvailable) video else video.offlinePlaybackCandidates(
            videos, quality, screenHeightPx = screenHeightPx,
        ).firstOrNull()

    fun localPath(video: VideoVariant): String? {
        if (!offline && !video.isOfflineAvailable) return null
        val recording = downloads[video]
        return recording?.checkedRecordingPath()
            ?: throw IOException("Файл загрузки недоступен. Обновите список.")
    }

    fun resume(video: VideoVariant): Long = positions[video] ?: 0

    fun adjacent(
        video: VideoVariant, offlineOnly: Boolean = offline, quality: PreferredQuality = PreferredQuality.Auto,
        screenHeightPx: Int? = null,
    ): Pair<VideoVariant?, VideoVariant?> {
        val pair = findAdjacentPlayerVideos(video, videos, video.groupKey, unavailable)
        if (!offlineOnly || video.isOfflineAvailable) return pair
        // The current network stream can still be playing from its buffer.
        return pair.first?.let { localVariant(it, quality, screenHeightPx) } to
            pair.second?.let { localVariant(it, quality, screenHeightPx) }
    }

    fun record(video: VideoVariant, time: Long, duration: Long) {
        if (!finished.isActive || time < 0 || duration < 0) return
        // A zero duration means the engine has not reported the length yet.
        if (duration > 0 && time > duration) return
        if (video !in videos) return
        // A catalog estimate shorter than the observed position must not mark the episode finished.
        val length = resolvedPlaybackDurationMs(duration, 0L, video.durationSeconds)?.takeIf { it >= time } ?: 0L
        positions[video] = if (time == length) 0 else time
        onProgress(video, time, length)
    }
}
