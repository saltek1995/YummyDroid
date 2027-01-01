package me.yummydroid.app.data

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient

fun DownloadSourceCooldowns(context: Context): DownloadSourceCooldowns =
    DownloadSourceCooldowns(context.applicationContext.getSharedPreferences("download_source_cooldowns", Context.MODE_PRIVATE))

internal fun DownloadSourceCooldowns(
    prefs: SharedPreferences,
    nowMs: () -> Long = System::currentTimeMillis,
): DownloadSourceCooldowns = DownloadSourceCooldowns(
    read = { key -> prefs.getLong(key, 0L) },
    write = { key, deadline -> prefs.edit { putLong(key, deadline) } },
    nowMs = nowMs,
)

internal suspend fun <T> YummyAnimeRepository.withDownloadSource(video: VideoVariant, action: suspend () -> T): T =
    downloadSourceCooldowns.withDownloadSource(video, action)

// OfflineAnimeFiles
internal fun OfflineAnimeEntry.withExistingOfflineFiles(
    filesBySlot: Map<String, List<OfflineVideoFile>>,
): OfflineAnimeEntry {
    val updatedVideos = videos.map { video ->
        video.withExistingOfflineFiles(filesBySlot[video.downloadRecordSlotKey()].orEmpty())
    }
    return copy(videos = updatedVideos)
}

internal fun VideoVariant.withMergedOfflineFiles(
    files: List<OfflineVideoFile>,
    previewFallback: String,
): VideoVariant {
    val mergedFiles = files.validOfflineFiles()
    val primaryFile = mergedFiles.firstOrNull()
    return if (primaryFile != null) {
        copy(
            localPlaybackUrl = primaryFile.playbackUrl,
            localMimeType = primaryFile.mimeType,
            localBytes = primaryFile.bytes,
            localFiles = mergedFiles,
            previewUrl = previewUrl.ifBlank { previewFallback },
        )
    } else {
        withoutLocalPlayback()
    }
}

internal fun VideoVariant.mergeStoredPlayback(storedVideo: VideoVariant?): VideoVariant {
    if (storedVideo == null) return this
    return copy(
        localPlaybackUrl = storedVideo.localPlaybackUrl,
        localMimeType = storedVideo.localMimeType,
        localBytes = storedVideo.localBytes,
        localFiles = storedVideo.offlineFiles,
    )
}

internal fun VideoVariant.withDownloadedFile(
    sourceVideo: VideoVariant,
    offlineFile: OfflineVideoFile,
): VideoVariant {
    val videoWithPlaybackMetadata = copy(skipSegments = skipSegments.ifEmpty { sourceVideo.skipSegments })
    val mergedFiles = (offlineFiles + offlineFile)
        .uniquePlayableOfflineFilesByQuality()
    val primaryFile = mergedFiles.firstOrNull() ?: offlineFile
    return videoWithPlaybackMetadata.copy(
        localPlaybackUrl = primaryFile.playbackUrl,
        localMimeType = primaryFile.mimeType,
        localBytes = primaryFile.bytes,
        localFiles = mergedFiles,
        previewUrl = videoWithPlaybackMetadata.previewUrl.ifBlank { sourceVideo.previewUrl },
    )
}

private fun VideoVariant.withExistingOfflineFiles(files: List<OfflineVideoFile>): VideoVariant {
    if (files.isNotEmpty()) return withPrimaryOfflineFile(files)
    return if (isOfflineAvailable) withoutLocalPlayback() else this
}

private fun VideoVariant.withPrimaryOfflineFile(files: List<OfflineVideoFile>): VideoVariant {
    if (files.isEmpty()) return withoutLocalPlayback()
    val sortedFiles = files.sortedOfflineFiles()
    val primaryFile = files.maxWith(
        compareBy<OfflineVideoFile> { it.qualityHeight() }.thenBy { it.bytes },
    )
    return copy(
        localPlaybackUrl = primaryFile.playbackUrl,
        localMimeType = primaryFile.mimeType,
        localBytes = primaryFile.bytes,
        localFiles = sortedFiles,
    )
}



private fun List<OfflineVideoFile>.validOfflineFiles(): List<OfflineVideoFile> {
    return mapNotNull { offlineFile ->
        val file = offlineFile.playbackUrl.toOfflineLocalFile()
        if (file?.isCompletedOfflineDownloadFile() == true) {
            offlineFile.copy(bytes = file.downloadPackageSizeBytes())
        } else {
            null
        }
    }
        .uniquePlayableOfflineFilesByQuality()
}

// OfflineAnimeStorageRuntime
fun interface OfflineDownloadQueue {
    /** All viewers share the media directory. Null means ownership could not be established. */
    fun unfinishedVideoIds(animeId: Long): Set<Long>?
}

class OfflineAnimeStorage internal constructor(
    private val rootDir: File,
    queue: OfflineDownloadQueue? = null,
) {
    constructor(context: Context) : this(
        resolveOfflineContentRoot(context.applicationContext).apply { mkdirs() },
        context.applicationContext as? OfflineDownloadQueue,
    )

    private val indexFile = File(rootDir, OFFLINE_ANIME_INDEX_FILE_NAME)
    private val downloadRegistry = OfflineDownloadRegistry(rootDir, queue)
    val changes: StateFlow<Long> = OfflineStorageAccess.changes(rootDir)

    fun readAll(): List<OfflineAnimeEntry> = synchronized(OfflineStorageAccess) {
        return downloadRegistry.inventoryEntries(readIndex().values)
            .sortedBy { it.anime.title.lowercase() }
    }

    fun readAnimeIds(): Set<Long> = synchronized(OfflineStorageAccess) {
        return readAll().mapTo(mutableSetOf()) { it.anime.id }
    }

    fun read(animeId: Long, cleanup: Boolean = true): OfflineAnimeEntry? = synchronized(OfflineStorageAccess) {
        val filesBySlot = downloadRegistry.completedFilesBySlot(animeId, cleanup)
        if (filesBySlot.isEmpty()) return@synchronized null
        return readIndex()[animeId]
            ?.withExistingOfflineFiles(filesBySlot)
            ?.takeIf { it.videos.any(VideoVariant::isOfflineAvailable) }
    }

    fun saveAnime(details: AnimeDetails, videos: List<VideoVariant>) = synchronized(OfflineStorageAccess) {
        // Online card metadata already has its own cache. Do not scan/rewrite the entire
        // offline catalog for every visited title that has no registered downloads.
        val filesBySlot = downloadRegistry.completedFilesBySlot(details.id)
        if (filesBySlot.isEmpty()) return@synchronized
        saveAnime(details, videos, readIndex(), filesBySlot)
    }

    private fun saveAnime(
        details: AnimeDetails,
        videos: List<VideoVariant>,
        index: Map<Long, OfflineAnimeEntry>,
        filesBySlot: Map<String, List<OfflineVideoFile>> = downloadRegistry.completedFilesBySlot(details.id),
    ) {
        // A retry can supply only the candidates for one episode. Preserve other registered slots.
        val refreshedSlots = videos.mapTo(hashSetOf()) { it.downloadRecordSlotKey() }
        val retained = index[details.id]?.videos.orEmpty().filter { stored ->
            val slot = stored.downloadRecordSlotKey()
            stored.animeId == details.id && slot !in refreshedSlots && slot in filesBySlot
        }
        val mergedVideos = (videos + retained).distinctBy { it.id }.map { video ->
            video.withMergedOfflineFiles(
                files = filesBySlot[video.downloadRecordSlotKey()].orEmpty(),
                previewFallback = video.previewUrl,
            )
        }
        val entry = OfflineAnimeEntry(
            anime = details.toAnimeSummary(),
            details = details,
            videos = mergedVideos,
            updatedAtMs = System.currentTimeMillis(),
        )
        writeIndex(index + (details.id to entry))
    }

    fun markVideoDownloaded(
        details: AnimeDetails,
        videos: List<VideoVariant>,
        video: VideoVariant,
        file: File,
        mimeType: String?,
    ): OfflineVideoFile = synchronized(OfflineStorageAccess) {
        if (!file.isCompletedOfflineDownloadFile()) {
            throw IOException("Episode file was not fully downloaded")
        }
        val finalFile = file.withDetectedQualityName()
        val offlineFile = OfflineVideoFile(
            playbackUrl = Uri.fromFile(finalFile).toString(),
            mimeType = mimeType ?: finalFile.name.offlineMimeType(),
            bytes = finalFile.downloadPackageSizeBytes(),
            qualityTitle = finalFile.downloadQualityTitle(),
            voiceTitle = video.downloadVoiceTitleForStorage(),
            player = video.player,
            createdAtMs = System.currentTimeMillis(),
        )
        downloadRegistry.upsert(video, offlineFile)

        val index = readIndex()
        val storedVideo = index[details.id]?.videos?.firstOrNull { it.id == video.id }
        val existingVideo = videos.firstOrNull { it.id == video.id }
            ?.mergeStoredPlayback(storedVideo)
            ?: storedVideo
            ?: video
        val localVideo = existingVideo.withDownloadedFile(video, offlineFile)
        val updated = if (videos.any { it.id == video.id }) {
            videos.map { if (it.id == video.id) localVideo else it }
        } else videos + localVideo
        saveAnime(details, updated, index)
        OfflineStorageAccess.contentChanged(rootDir)
        offlineFile
    }

    internal suspend fun <T> withDownload(animeId: Long, action: suspend () -> T): T {
        return OfflineStorageAccess.withDownload(File(rootDir, animeId.toString()), action)
    }

    fun targetFile(
        video: VideoVariant,
        extension: String = "mp4",
        qualityTitle: String = "auto",
    ): File {
        return video.offlineTargetFile(rootDir, extension, qualityTitle)
    }

    fun deleteVideo(animeId: Long, videoId: Long, playbackUrl: String? = null) = changeDownloads {
        val index = readIndex().toMutableMap()
        val entry = index[animeId]
        val saved = entry?.videos?.firstOrNull { it.id == videoId }
        downloadRegistry.remove(animeId, videoId, playbackUrl, saved)
        if (entry == null) return@changeDownloads
        val updated = entry.withExistingOfflineFiles(downloadRegistry.completedFilesBySlot(animeId))
        if (updated.videos.none { it.isOfflineAvailable }) {
            index.remove(animeId)
            val directory = File(rootDir, animeId.toString())
            // Removing the last completed episode does not cancel paused siblings.
            if (!OfflineStorageAccess.isDownloading(directory)) directory.delete()
        } else {
            index[animeId] = updated.copy(updatedAtMs = System.currentTimeMillis())
        }
        writeIndex(index)
    }

    fun deleteAnime(animeId: Long) = changeDownloads {
        val index = readIndex().toMutableMap()
        val saved = index.remove(animeId)?.savedTitle?.files.orEmpty()
        saved.map { it.playbackUrl }.localPackages().forEach(File::deleteOfflineDownloadPackage)
        val directory = rootDir.resolve(animeId.toString())
        directory.clearOfflineContent(OFFLINE_ANIME_DOWNLOAD_INDEX_FILE_NAME)
        directory.resolve(OFFLINE_ANIME_DOWNLOAD_INDEX_FILE_NAME).deleteDownloadFile()
        directory.deleteDownloadFile()
        writeIndex(index)
    }

    fun clearOfflineCache() = changeDownloads {
        rootDir.clearOfflineContent(OFFLINE_ANIME_INDEX_FILE_NAME)
        writeIndex(emptyMap())
    }

    private inline fun changeDownloads(change: () -> Unit) = synchronized(OfflineStorageAccess) {
        try {
            change()
        } finally {
            // Some files may already be gone even if a later deletion failed.
            OfflineStorageAccess.contentChanged(rootDir)
        }
    }

    private fun readIndex(): Map<Long, OfflineAnimeEntry> {
        return indexFile.readJsonOrNull<Map<Long, OfflineAnimeEntry>>().orEmpty()
            .mapValues { (_, entry) -> entry.withoutAccountPersonalization() }
    }

    private fun writeIndex(index: Map<Long, OfflineAnimeEntry>) {
        indexFile.writeJson(index.mapValues { (_, entry) -> entry.withoutAccountPersonalization() })
    }

    companion object {
        fun contentRoot(context: Context): File {
            return resolveOfflineContentRoot(context.applicationContext)
        }

        fun contentPayloadSizeBytes(context: Context): Long {
            return contentRoot(context).offlinePayloadSizeBytes(OFFLINE_ANIME_INDEX_FILE_NAME)
        }
    }
}

// OfflineDownloadFiles
internal const val OFFLINE_ANIME_INDEX_FILE_NAME = "index.json"
internal const val OFFLINE_ANIME_DOWNLOAD_INDEX_FILE_NAME = "downloads_index.json"
internal const val OFFLINE_DOWNLOAD_STATUS_COMPLETED = "completed"

private const val RU_VOICE_PREFIX_LABEL = "\u041e\u0437\u0432\u0443\u0447\u043a\u0430"
private const val RU_SUBTITLES_PREFIX_LABEL = "\u0421\u0443\u0431\u0442\u0438\u0442\u0440\u044b"
private const val RU_PLAYER_PREFIX_LABEL = "\u041f\u043b\u0435\u0435\u0440"

internal fun resolveOfflineContentRoot(context: Context): File {
    val publicRoot = File(Environment.getExternalStorageDirectory(), "YummyDroid")
    val publicAvailable = runCatching {
        publicRoot.mkdirs()
        publicRoot.exists() && publicRoot.canWrite()
    }.getOrDefault(false)
    if (publicAvailable) return publicRoot

    return File(
        context.getExternalFilesDir(null) ?: context.filesDir,
        "YummyDroid",
    )
}

internal fun VideoVariant.offlineTargetFile(
    rootDir: File,
    extension: String,
    qualityTitle: String,
): File {
    val episodeDir = File(
        File(File(rootDir, animeId.toString()), downloadVoiceFolderName()),
        episodeFolderName(),
    )
    episodeDir.mkdirs()
    val safeExtension = extension.trim().trimStart('.').ifBlank { "mp4" }
    val safeQuality = qualityTitle.safeOfflinePathPart(maxLength = 32).ifBlank { "auto" }
    return File(episodeDir, "${id}_${safeQuality}.$safeExtension")
}

internal fun VideoVariant.downloadRecordSlotKey(): String {
    return listOf(storageEpisodeKey(), storageVoiceKey()).joinToString("|")
}

internal fun VideoVariant.downloadVoiceTitleForStorage(): String {
    return dubbing.cleanStorageLabel(RU_VOICE_PREFIX_LABEL)
        .ifBlank { player.cleanStorageLabel(RU_PLAYER_PREFIX_LABEL) }
        .ifBlank { "Voice" }
}

private fun Iterable<String>.localPackages() = mapNotNullTo(linkedSetOf(), String::toOfflineLocalFile)

private fun File.deleteDownloadFile() {
    if (!delete() && !Files.notExists(toPath(), NOFOLLOW_LINKS)) throw IOException("Cannot remove downloaded file")
}

private fun File.deleteOfflineDownloadPackage() {
    if (extension.equals("m3u8", ignoreCase = true)) {
        File(parentFile, nameWithoutExtension + "_segments").deleteCacheEntry()
    }
    deleteDownloadFile()
}

internal fun File.isCompletedOfflineDownloadFile(sizeBytes: Long = length()): Boolean {
    return isFile && isCompletedVideoFile(sizeBytes)
}

internal fun File.downloadPackageSizeBytes(): Long {
    return length().coerceAtLeast(0L)
}

internal fun File.downloadQualityTitle(): String {
    return nameWithoutExtension
        .substringAfter('_', "")
        .replace('_', ' ')
        .takeIf { it.isNotBlank() }
        ?: "Auto"
}

internal fun File.withDetectedQualityName(): File {
    val detectedQuality = detectVideoQualityTitle() ?: return this
    if (downloadQualityTitle().equals(detectedQuality, ignoreCase = true)) return this
    val prefix = nameWithoutExtension.substringBefore('_', nameWithoutExtension)
    val target = File(parentFile, "${prefix}_${detectedQuality.safeOfflinePathPart(32)}.$extension")
    if (target.absolutePath == absolutePath) return this
    target.delete()
    return if (renameTo(target)) target else this
}

internal fun String.offlineMimeType(): String? = mimeTypeFromFileName()

internal fun File.clearOfflineContent(indexFileName: String) {
    clearCacheChildren(setOf(resolve(indexFileName)))
}

internal fun File.offlinePayloadSizeBytes(indexFileName: String): Long {
    return listFiles().orEmpty()
        .filterNot { it.name == indexFileName }
        .sumOf { it.totalSizeBytes() }
}

internal fun VideoVariant.storageVoiceKey(): String {
    return dubbing.cleanStorageLabel(RU_VOICE_PREFIX_LABEL)
        .cleanStorageLabel(RU_SUBTITLES_PREFIX_LABEL)
        .cleanStorageLabel(RU_PLAYER_PREFIX_LABEL)
        .ifBlank { player.cleanStorageLabel(RU_PLAYER_PREFIX_LABEL) }
        .normalizedStorageVoiceIdentity()
}

private fun String.normalizedStorageVoiceIdentity(): String {
    return lowercase()
        .replace('\u0451', '\u0435')
        .replace(StorageVoiceIdentitySeparatorPattern, "")
        .trim()
}

private val StorageVoiceIdentitySeparatorPattern = Regex("""[\s./|\u2022:_-]+""")

private fun String.cleanStorageLabel(prefix: String): String {
    return trim().removePrefix(prefix).trim()
}

private fun VideoVariant.downloadVoiceFolderName(): String {
    val voice = dubbing.cleanOfflinePathPrefix(RU_VOICE_PREFIX_LABEL)
        .cleanOfflinePathPrefix(RU_SUBTITLES_PREFIX_LABEL)
        .ifBlank { player.cleanOfflinePathPrefix(RU_PLAYER_PREFIX_LABEL) }
    return voice.safeOfflinePathPart(maxLength = 80).ifBlank { "voice" }
}

private fun VideoVariant.episodeFolderName(): String {
    val rawName = episode.trim().takeIf { it.isNotBlank() }
        ?: index.takeIf { it > 0 }?.toString()
        ?: "video_$id"
    return rawName.safeOfflinePathPart(maxLength = 40).ifBlank { "episode" }
}

private fun String.cleanOfflinePathPrefix(prefix: String): String {
    return trim().removePrefix(prefix).trim()
}

private fun String.safeOfflinePathPart(maxLength: Int): String {
    return trim()
        .replace(OfflinePathForbiddenCharsPattern, "_")
        .replace(OfflinePathWhitespacePattern, " ")
        .trim('.', ' ')
        .take(maxLength)
}

private val OfflinePathForbiddenCharsPattern = Regex("""[\\/:*?"<>|]+""")
private val OfflinePathWhitespacePattern = Regex("""\s+""")

private fun File.detectVideoQualityTitle(): String? {
    if (!exists() || !isFile) return null
    return runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
                ?.let { "${it}p" }
        } finally {
            retriever.release()
        }
    }.getOrNull()
}

// OfflineDownloadRegistry
private const val STALE_PARTIAL_DOWNLOAD_MS = 6L * 60L * 60L * 1000L

@Serializable
private data class OfflineAnimeDownloadIndex(
    val version: Int = 1,
    val records: List<OfflineDownloadRecord> = emptyList(),
)

@Serializable
private data class OfflineDownloadRecord(
    val videoId: Long,
    val episodeKey: String,
    val voiceKey: String,
    val voiceTitle: String,
    val player: String,
    val playbackUrl: String,
    val mimeType: String? = null,
    val bytes: Long = 0L,
    val qualityTitle: String = "",
    val qualityHeight: Int = 0,
    val status: String = OFFLINE_DOWNLOAD_STATUS_COMPLETED,
    val createdAtMs: Long = 0L,
) {
    val slotKey: String
        get() = listOf(episodeKey, voiceKey).joinToString("|")

    fun toOfflineFile(): OfflineVideoFile {
        return OfflineVideoFile(
            playbackUrl = playbackUrl,
            mimeType = mimeType,
            bytes = bytes,
            qualityTitle = qualityTitle,
            voiceTitle = voiceTitle,
            player = player,
            createdAtMs = createdAtMs,
        )
    }
}

// One process-wide owner for offline indexes and in-flight artifact registration.
internal object OfflineStorageAccess {
    private val writers = mutableMapOf<File, Int>()
    private val revisions = mutableMapOf<File, MutableStateFlow<Long>>()

    @Synchronized
    fun changes(rootDir: File): StateFlow<Long> = revision(rootDir).asStateFlow()

    @Synchronized
    fun contentChanged(rootDir: File) {
        val revision = revision(rootDir)
        revision.value += 1L
    }

    private fun revision(rootDir: File): MutableStateFlow<Long> =
        revisions.getOrPut(rootDir.canonicalFile) { MutableStateFlow(0L) }

    suspend fun <T> withDownload(directory: File, action: suspend () -> T): T {
        val key = directory.canonicalFile
        synchronized(this) { writers[key] = writers.getOrDefault(key, 0) + 1 }
        try {
            return action()
        } finally {
            synchronized(this) {
                val remaining = writers.getValue(key) - 1
                if (remaining == 0) writers.remove(key) else writers[key] = remaining
            }
        }
    }

    @Synchronized
    fun isDownloading(directory: File): Boolean = directory.canonicalFile in writers
}

internal class OfflineDownloadRegistry(
    private val rootDir: File,
    private val queue: OfflineDownloadQueue? = null,
) {
    // Validate each title's own index in one inventory read. Only per-title access walks episode folders.
    fun inventoryEntries(entries: Collection<OfflineAnimeEntry>): List<OfflineAnimeEntry> =
        synchronized(OfflineStorageAccess) {
            entries.mapNotNull { entry ->
                val completed = completedRecords(entry.anime.id)
                if (completed.isEmpty()) return@mapNotNull null
                entry.withExistingOfflineFiles(completed.filesBySlot())
                    .takeIf { it.videos.any(VideoVariant::isOfflineAvailable) }
            }
        }

    fun completedFilesBySlot(
        animeId: Long,
        cleanup: Boolean = true,
    ): Map<String, List<OfflineVideoFile>> = synchronized(OfflineStorageAccess) {
        val completed = completedRecords(animeId)
        if (cleanup) cleanupFiles(animeId, completed)
        return completed.filesBySlot()
    }

    private fun List<OfflineDownloadRecord>.filesBySlot() =
        groupBy(OfflineDownloadRecord::slotKey, OfflineDownloadRecord::toOfflineFile)

    fun upsert(video: VideoVariant, offlineFile: OfflineVideoFile) = synchronized(OfflineStorageAccess) {
        val index = readIndex(video.animeId)
        val record = offlineFile.toDownloadRecord(video)
        val (removed, retained) = index.records.partition { existing ->
            existing.playbackUrl == record.playbackUrl ||
                (
                    existing.slotKey == record.slotKey &&
                        existing.qualityHeight == record.qualityHeight &&
                        existing.player.equals(record.player, ignoreCase = true)
                )
        }
        writeIndex(
            video.animeId,
            index.copy(records = (retained + record).distinctBy { it.playbackUrl }),
        )
        // The replacement is already committed. A locked obsolete file must not fail the new download.
        if (removed.isEmpty()) return@synchronized
        val obsolete = removed.map { it.playbackUrl }.localPackages()
        obsolete.removeAll((retained + record).map { it.playbackUrl }.localPackages())
        for (file in obsolete) {
            try {
                file.deleteOfflineDownloadPackage()
            } catch (_: IOException) {
                // Leave the old package for explicit cache cleanup.
            }
        }
    }

    private fun OfflineDownloadRecord.matchesSelection(id: Long, slot: String?, target: File?): Boolean {
        if (target == null) return videoId == id
        return (videoId == id || slotKey == slot) && playbackUrl.toOfflineLocalFile() == target
    }

    fun remove(
        animeId: Long,
        videoId: Long,
        playbackUrl: String?,
        saved: VideoVariant? = null,
    ) = synchronized(OfflineStorageAccess) {
        val index = readIndex(animeId)
        val target = playbackUrl?.takeIf { it.isNotBlank() }?.let { it.toOfflineLocalFile() ?: return@synchronized }
        val slot = saved?.downloadRecordSlotKey()
        val (removed, retained) = index.records.partition { it.matchesSelection(videoId, slot, target) }
        // Title metadata can outlive a missing registry. Only use recorded paths, never the caller's URI.
        val files = saved?.offlineFiles.orEmpty().map { it.playbackUrl }.localPackages()
        if (target != null) files.retainAll(setOf(target))
        files.addAll(removed.map { it.playbackUrl }.localPackages())
        files.removeAll(retained.map { it.playbackUrl }.localPackages())
        files.forEach(File::deleteOfflineDownloadPackage)
        if (removed.isEmpty()) return@synchronized
        if (retained.isEmpty()) indexFile(animeId).deleteDownloadFile()
        else writeIndex(animeId, index.copy(records = retained))
    }

    private fun completedRecords(animeId: Long): List<OfflineDownloadRecord> {
        val index = readIndex(animeId)
        var changed = false
        val records = index.records.mapNotNull { record ->
            record.validated().also { validated ->
                if (validated != record) changed = true
            }
        }.distinctBy { it.playbackUrl }
        if (changed || records.size != index.records.size) {
            writeIndex(animeId, index.copy(records = records))
        }
        return records
    }

    private fun OfflineDownloadRecord.validated(): OfflineDownloadRecord? {
        val file = playbackUrl.toOfflineLocalFile() ?: return null
        val actualBytes = file.downloadPackageSizeBytes()
        if (status != OFFLINE_DOWNLOAD_STATUS_COMPLETED || !file.isCompletedOfflineDownloadFile(actualBytes) ||
            actualBytes < bytes
        ) return null
        return if (bytes == actualBytes) this else copy(bytes = actualBytes)
    }

    private fun OfflineVideoFile.toDownloadRecord(video: VideoVariant): OfflineDownloadRecord {
        val safeBytes = playbackUrl.toOfflineLocalFile()?.downloadPackageSizeBytes()
            ?: bytes.coerceAtLeast(0L)
        return OfflineDownloadRecord(
            videoId = video.id,
            episodeKey = video.storageEpisodeKey(),
            voiceKey = video.storageVoiceKey(),
            voiceTitle = voiceTitle.ifBlank { video.downloadVoiceTitleForStorage() },
            player = player.ifBlank { video.player },
            playbackUrl = playbackUrl,
            mimeType = mimeType,
            bytes = safeBytes,
            qualityTitle = qualityTitle,
            qualityHeight = qualityHeight(),
            createdAtMs = createdAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
        )
    }

    private fun readIndex(animeId: Long): OfflineAnimeDownloadIndex {
        return indexFile(animeId).readJsonOrNull<OfflineAnimeDownloadIndex>()
            ?: OfflineAnimeDownloadIndex()
    }

    private fun writeIndex(animeId: Long, index: OfflineAnimeDownloadIndex) {
        val file = indexFile(animeId)
        file.parentFile?.mkdirs()
        file.writeJson(index)
    }

    private fun indexFile(animeId: Long): File {
        return File(File(rootDir, animeId.toString()), OFFLINE_ANIME_DOWNLOAD_INDEX_FILE_NAME)
    }

    private fun cleanupFiles(animeId: Long, records: List<OfflineDownloadRecord>) {
        val animeDir = File(rootDir, animeId.toString())
        if (!animeDir.exists() || OfflineStorageAccess.isDownloading(animeDir)) return
        val keepPaths = records.mapNotNullTo(mutableSetOf()) { record ->
            record.playbackUrl.toOfflineLocalFile()?.absolutePath
        }
        val cutoff = System.currentTimeMillis() - STALE_PARTIAL_DOWNLOAD_MS
        val unfinished = lazy(LazyThreadSafetyMode.NONE) { queue?.unfinishedVideoIds(animeId) }
        animeDir.walkBottomUp().forEach { file ->
            when {
                file == animeDir -> Unit
                file.isDirectory -> if (file.listFiles().isNullOrEmpty()) file.delete()
                file.absolutePath in keepPaths -> Unit
                file.isAbandonedPartial(cutoff, unfinished) -> file.delete()
                // Missing registry metadata is not proof that completed media can be deleted.
                else -> Unit
            }
        }
    }

    private fun File.partialDownloadFile(): File? = when {
        extension.equals("part", ignoreCase = true) -> this
        extension.equals("state", ignoreCase = true) || name.endsWith(".part.identity") ->
            File(parentFile, nameWithoutExtension)
        else -> null
    }

    private fun File.isAbandonedPartial(cutoff: Long, unfinished: Lazy<Set<Long>?>): Boolean {
        val part = partialDownloadFile() ?: return false
        if (lastModified() > cutoff) return false
        if (!part.name.endsWith(".part") || !part.isFile || part.length() == 0L) return true

        // A track and its checkpoint form one unit, even if only one timestamp changed.
        // This covers legacy single-track names, both HLS/DASH tracks and direct transfers.
        val checkpoints = part.downloadCheckpoints()
        if (checkpoints.isEmpty()) return true
        if (part.lastModified() > cutoff || checkpoints.any { it.lastModified() > cutoff }) return false
        val owned = unfinished.value ?: return false
        val videoId = part.name.substringBefore('_').toLongOrNull() ?: return true
        return videoId !in owned
    }

    private fun File.downloadCheckpoints(): List<File> =
        listOf(hlsStateFile(), File(parentFile, "$name.identity")).filter { it.isFile && it.length() > 0L }
}

// RepositoryOfflineData
internal suspend fun YummyAnimeRepository.repositoryOfflineAnime(): List<OfflineAnimeEntry> =
    withContext(Dispatchers.IO) {
        val entries = offlineStorage?.readAll().orEmpty()
        entries.zip(overlayOfflineSubscriptionGroups(entries.map(OfflineAnimeEntry::videos))) { entry, videos ->
            entry.copy(videos = videos)
        }
    }

internal suspend fun YummyAnimeRepository.repositoryDeleteOfflineVideo(
    animeId: Long,
    videoId: Long,
    playbackUrl: String?,
) = withContext(Dispatchers.IO) {
    offlineStorage?.deleteVideo(animeId, videoId, playbackUrl)
}

internal suspend fun YummyAnimeRepository.repositoryDeleteOfflineAnime(
    animeId: Long,
) = withContext(Dispatchers.IO) {
    offlineStorage?.deleteAnime(animeId)
}

internal suspend fun YummyAnimeRepository.repositoryClearAppContentCache(
    playbackProgressStorage: PlaybackProgressStorage,
) = withContext(Dispatchers.IO) {
    offlineStorage?.clearOfflineCache()
    playbackProgressStorage.clear()
    val textRemoval = contentCache?.clearAsync()
    val qualityRemoval = sourceQualityCache?.clearAsync()
    textRemoval?.await()
    qualityRemoval?.await()
}

internal suspend fun YummyAnimeRepository.repositoryDownloadVideo(
    details: AnimeDetails,
    videos: List<VideoVariant>,
    video: VideoVariant,
    preferredQuality: PreferredQuality,
    onProgress: (VideoVariant, DownloadProgressInfo) -> Unit,
    isCancelled: () -> Boolean,
    deletePartialOnCancel: () -> Boolean,
): VideoVariant = withContext(Dispatchers.IO) {
    val storage = offlineStorage ?: error("Offline storage is unavailable")
    check(!isCancelled()) { "Download cancelled" }
    val request = OfflineDownloadRequest(
        details = details,
        videos = videos,
        preferredQuality = preferredQuality,
        onProgress = onProgress,
        isCancelled = isCancelled,
        deletePartialOnCancel = deletePartialOnCancel,
    )
    val playbacks = repositoryResolveDownloadPlaybacks(
        requested = video,
        videos = videos,
        preferredQuality = preferredQuality,
    )
    storage.withDownload(details.id) {
        val (playback, target) = transferDownloadPlaybacks(
            playbacks = playbacks,
            isCancelled = isCancelled,
            waitingFor = { downloadSourceCooldowns?.waitingFor(videos.downloadCandidatesFor(video)) },
        ) { candidate ->
            candidate to withDownloadSource(candidate.video) {
                downloadOfflinePlaybackFile(storage, candidate, request)
            }
        }
        storage.registerDownloadedPlayback(playback, target, request)
    }
}

private data class OfflineDownloadRequest(
    val details: AnimeDetails,
    val videos: List<VideoVariant>,
    val preferredQuality: PreferredQuality,
    val onProgress: (VideoVariant, DownloadProgressInfo) -> Unit,
    val isCancelled: () -> Boolean,
    val deletePartialOnCancel: () -> Boolean,
)

private suspend fun YummyAnimeRepository.downloadOfflinePlaybackFile(
    storage: OfflineAnimeStorage,
    playback: ResolvedPlayback,
    request: OfflineDownloadRequest,
): File {
    val reportProgress: (DownloadProgressInfo) -> Unit = { progress ->
        request.onProgress(playback.video, progress)
    }
    val stream = playback.stream
    return downloadClient.withDownloadSession(stream) {
        OfflineVideoTransfer(
            client = this,
            storage = storage,
            video = playback.video,
            stream = stream,
            preferredQuality = request.preferredQuality,
            onProgress = reportProgress,
            isCancelled = request.isCancelled,
            deletePartialOnCancel = request.deletePartialOnCancel,
            bandwidthLimiter = downloadBandwidthLimiter,
        ).download()
    }
}

/** One selected video and the controls that must survive every stage of its transfer. */
internal class OfflineVideoTransfer(
    val client: OkHttpClient,
    val storage: OfflineAnimeStorage,
    val video: VideoVariant,
    val stream: ResolvedVideoStream,
    val preferredQuality: PreferredQuality,
    val onProgress: (DownloadProgressInfo) -> Unit,
    val isCancelled: () -> Boolean,
    val deletePartialOnCancel: () -> Boolean,
    val bandwidthLimiter: DownloadBandwidthLimiter,
    val remux: suspend (File, File?, File, Int, Long?, () -> Boolean) -> Unit = ::remuxDash,
) {
    val voiceTitle = video.downloadVoiceTitle()

    suspend fun download(): File = when {
        stream.isHlsStream() -> downloadHlsAsSingleVideoFile()
        stream.isDashStream() -> downloadDashVideo()
        else -> downloadDirectVideo()
    }

    fun reuseCompleted(target: File, quality: String): File {
        target.deleteDownloadParts()
        onProgress(target.completedDownloadProgress(quality, voiceTitle))
        return target
    }
}

private fun OfflineAnimeStorage.registerDownloadedPlayback(
    playback: ResolvedPlayback,
    target: File,
    request: OfflineDownloadRequest,
): VideoVariant {
    if (request.isCancelled()) {
        if (request.deletePartialOnCancel()) target.delete()
        throw IllegalStateException("Download cancelled")
    }
    val registered = markVideoDownloaded(
        details = request.details,
        videos = request.videos,
        video = playback.video,
        file = target,
        mimeType = target.name.mimeTypeFromFileName() ?: playback.stream.mimeType,
    )
    val downloaded = read(request.details.id)
        ?.videos
        ?.firstOrNull { stored ->
            stored.matchesDownloadedPlayback(playback.video, registered, request.preferredQuality)
        }
        ?: throw IOException("Downloaded file was not confirmed by the offline index")
    request.reportCompletedDownload(playback.video, registered)
    // The catalog sorts by quality. A completion callback needs the file this request saved,
    // even when an older copy of the same episode has higher quality.
    return downloaded.withOfflineFile(registered)
}

private fun OfflineDownloadRequest.reportCompletedDownload(video: VideoVariant, registered: OfflineVideoFile) {
    onProgress(
        video,
        DownloadProgressInfo(
            fraction = 1f,
            downloadedBytes = registered.bytes,
            totalBytes = registered.bytes,
            bytesPerSecond = 0L,
            qualityTitle = registered.qualityTitle,
            voiceTitle = video.downloadVoiceTitle(),
        ),
    )
}

private fun VideoVariant.matchesDownloadedPlayback(
    playbackVideo: VideoVariant,
    registered: OfflineVideoFile,
    preferredQuality: PreferredQuality,
): Boolean {
    if (downloadVoiceSlotKey != playbackVideo.downloadVoiceSlotKey) return false
    if (registered.bytes <= 0L || !registered.matchesPreferredQuality(preferredQuality)) return false
    return offlineFiles.any { file ->
        file.playbackUrl == registered.playbackUrl && file.bytes == registered.bytes &&
            file.matchesPreferredQuality(preferredQuality)
    }
}

internal fun VideoVariant.withoutOfflinePlayback(): VideoVariant = withoutLocalPlayback()
