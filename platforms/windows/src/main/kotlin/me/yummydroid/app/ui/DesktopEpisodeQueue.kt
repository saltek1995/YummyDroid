package me.yummydroid.app.ui

import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.selectForPreferredQuality
import me.yummydroid.app.data.withoutLocalPlayback
import me.yummydroid.app.ui.DesktopDownloads.Recording

internal typealias DesktopEpisodeQueue = ClientEpisodeQueue<VideoVariant>
internal data class DesktopRecordingQueue(
    val recordings: List<Recording>,
    val startIndex: Int,
    val alternatives: List<Recording> = emptyList(),
    val preferredQuality: PreferredQuality = PreferredQuality.Auto,
    val unavailable: List<VideoVariant> = emptyList(),
) {
    // Keep the selected file at startIndex while exposing other choices to the shared player.
    val catalog = recordings + alternatives
    val files by lazy {
        catalog.associateBy { file ->
            file.offlineVideo() ?: VideoVariant(0, 0, "Offline", dubbing = "",
                episode = "", url = "", index = 1, durationSeconds = null, views = 0,
                localPlaybackUrl = file.playbackUri() ?: throw IOException("Файл загрузки недоступен."))
        }
    }
}

internal fun desktopRecordingQueue(
    current: Recording, available: List<Recording>, quality: PreferredQuality = PreferredQuality.Auto,
    screenHeightPx: Int? = null, explicitFile: Boolean = true,
): DesktopRecordingQueue {
    if (current.ticket == null || current !in available) return DesktopRecordingQueue(listOf(current), 0)
    val directory = current.file.absoluteFile.parentFile
    val recordings = available.filter {
        it.ticket?.video?.animeId == current.episode.animeId && it.file.absoluteFile.parentFile == directory
    }
    // Keep unusable positions in the ordering, but never offer an unchecked file as an alternative.
    val checked = recordings.associateWith { file -> file.checkedRecordingPath()?.let { file.offlineVideo() } }
    // A copy may have disappeared since the download list was loaded. Only a title launch can
    // use a surviving quality of that exact episode in its place.
    val selected = if (explicitFile) current else recordings
        .filter { it.episode == current.episode && checked[it] != null }
        .selectForPreferredQuality(quality, height = { it.ticket?.quality?.height }, screenHeightPx = screenHeightPx)
        ?: current
    val queue = clientEpisodeQueue(
        selected, recordings, EpisodeQueuePolicy.UniqueRecording, quality = quality, screenHeightPx = screenHeightPx,
        video = { checked[it] ?: it.episode }, playable = { checked[it] != null },
    )
    val primary = queue.episodes.toSet()
    val alternatives = checked.keys.filter { it !in primary && checked[it] != null }
    val unavailable = checked.mapNotNull { (file, video) -> if (video == null) file.episode.withoutLocalPlayback() else null }
    return DesktopRecordingQueue(queue.episodes, queue.startIndex, alternatives, quality, unavailable)
}

private val Recording.episode: VideoVariant get() = checkNotNull(ticket).video

// Validate the queue's structure separately from file availability. A neighbor can disappear
// after the directory scan without making the selected episode unplayable.
internal fun DesktopRecordingQueue.isConsistent(): Boolean {
    if (startIndex !in recordings.indices) return false
    if (catalog.size == 1) return true
    val first = recordings.firstOrNull() ?: return false
    val directory = first.file.absoluteFile.parentFile
    val paths = hashSetOf<java.io.File>()
    for (recording in catalog) {
        val video = recording.ticket?.video ?: return false
        if (video.animeId != first.ticket?.video?.animeId || !recording.matchesTicket(video)) return false
        val path = recording.file.absoluteFile
        if (path.parentFile != directory || !paths.add(path)) return false
    }
    return recordings.isConsistentFixedQueue(Recording::episode)
}

private fun Recording.matchesTicket(video: VideoVariant) =
    video.id > 0 && video.animeId > 0 && file.name == ticket?.mediaName

internal fun Recording.checkedRecordingPath(): String? {
    if (!desktopRecordingName.matches(file.name) || bytes <= 0) return null
    val video = ticket?.video
    if (video != null && !matchesTicket(video)) return null
    return try {
        verifyRecordingFile(file.toPath().toAbsolutePath())
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

private fun Path.hasLocalRecordingDirectory(): Boolean {
    if (toString().startsWith("\\\\") || this != normalize()) return false
    // NOFOLLOW_LINKS only covers the last component. Check each directory before descending.
    var directory = root ?: return false
    for (part in parent ?: return false) {
        directory = directory.resolve(part)
        val folder = Files.readAttributes(directory, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!folder.isDirectory || folder.isOther || folder.isSymbolicLink) return false
    }
    return true
}

private fun Recording.verifyRecordingFile(path: Path): String? {
    if (!path.hasLocalRecordingDirectory()) return null
    val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    return if (attributes.isRegularFile && !attributes.isOther && !attributes.isSymbolicLink &&
        attributes.size() == bytes && attributes.lastModifiedTime().toMillis() == modified
    ) path.toString() else null
}
