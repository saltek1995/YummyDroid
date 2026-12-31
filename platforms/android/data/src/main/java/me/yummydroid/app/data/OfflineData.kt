package me.yummydroid.app.data

import android.content.Context
import android.content.SharedPreferences
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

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

internal fun VideoVariant.deleteOfflineFile(playbackUrl: String?): VideoVariant {
    if (playbackUrl.isNullOrBlank()) {
        offlineFiles.forEach { it.playbackUrl.toOfflineLocalFile()?.deleteOfflineDownloadPackage() }
        localPlaybackUrl.toOfflineLocalFile()?.deleteOfflineDownloadPackage()
        return withoutLocalPlayback()
    }

    val remainingFiles = offlineFiles
        .filterNot { it.playbackUrl == playbackUrl }
        .uniquePlayableOfflineFiles()
    playbackUrl.toOfflineLocalFile()?.deleteOfflineDownloadPackage()
    return withPrimaryOfflineFile(remainingFiles)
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
        return readIndex().values
            .mapNotNull { entry ->
                // Validate registered files here and leave recursive cleanup to per-title access.
                val files = downloadRegistry.completedFilesBySlot(entry.anime.id, cleanup = false)
                if (files.isEmpty()) return@mapNotNull null
                entry.withExistingOfflineFiles(files).takeIf { it.videos.any(VideoVariant::isOfflineAvailable) }
            }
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

    fun deleteVideo(animeId: Long, videoId: Long, playbackUrl: String? = null): Unit = synchronized(OfflineStorageAccess) {
        downloadRegistry.remove(animeId, videoId, playbackUrl)
        val index = readIndex().toMutableMap()
        val entry = index[animeId]
            ?.let(::restoreExistingDownloads)
            ?: run {
                OfflineStorageAccess.contentChanged(rootDir)
                return
            }
        val updatedVideos = entry.videos.map { video ->
            when {
                playbackUrl != null && video.offlineFiles.any { it.playbackUrl == playbackUrl } -> {
                    video.deleteOfflineFile(playbackUrl)
                }
                video.id == videoId -> video.deleteOfflineFile(playbackUrl)
                else -> video
            }
        }
        if (updatedVideos.none { it.isOfflineAvailable }) {
            index.remove(animeId)
            val directory = File(rootDir, animeId.toString())
            // Removing the last completed episode does not cancel paused siblings.
            if (!OfflineStorageAccess.isDownloading(directory)) directory.delete()
        } else {
            index[animeId] = entry.copy(videos = updatedVideos, updatedAtMs = System.currentTimeMillis())
        }
        writeIndex(index)
        OfflineStorageAccess.contentChanged(rootDir)
    }

    fun deleteAnime(animeId: Long) = synchronized(OfflineStorageAccess) {
        val index = readIndex().toMutableMap()
        index.remove(animeId)?.downloadedVariants.orEmpty().forEach { video ->
            video.offlineFiles.forEach { it.playbackUrl.toOfflineLocalFile()?.deleteOfflineDownloadPackage() }
            video.localPlaybackUrl.toOfflineLocalFile()?.deleteOfflineDownloadPackage()
        }
        File(rootDir, animeId.toString()).deleteRecursively()
        writeIndex(index)
        OfflineStorageAccess.contentChanged(rootDir)
    }

    fun clearOfflineCache() = synchronized(OfflineStorageAccess) {
        rootDir.clearOfflineContent(OFFLINE_ANIME_INDEX_FILE_NAME)
        writeIndex(emptyMap())
        OfflineStorageAccess.contentChanged(rootDir)
    }

    private fun restoreExistingDownloads(entry: OfflineAnimeEntry): OfflineAnimeEntry {
        return entry.withExistingOfflineFiles(downloadRegistry.completedFilesBySlot(entry.anime.id))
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

internal fun File.deleteOfflineDownloadPackage() {
    if (extension.equals("m3u8", ignoreCase = true)) {
        File(parentFile, nameWithoutExtension + "_segments").deleteRecursively()
    }
    delete()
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
    listFiles().orEmpty()
        .filterNot { it.name == indexFileName }
        .forEach { it.deleteRecursively() }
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
    fun completedFilesBySlot(
        animeId: Long,
        cleanup: Boolean = true,
    ): Map<String, List<OfflineVideoFile>> = synchronized(OfflineStorageAccess) {
        val completed = completedRecords(animeId)
        if (cleanup) cleanupFiles(animeId, completed)
        return completed.groupBy { it.slotKey }
            .mapValues { (_, records) -> records.map { it.toOfflineFile() } }
    }

    fun upsert(video: VideoVariant, offlineFile: OfflineVideoFile) = synchronized(OfflineStorageAccess) {
        val index = readIndex(video.animeId)
        val record = offlineFile.toDownloadRecord(video)
        val removed = mutableListOf<OfflineDownloadRecord>()
        val retained = index.records.filterNot { existing ->
            val superseded = existing.playbackUrl == record.playbackUrl ||
                (
                    existing.slotKey == record.slotKey &&
                        existing.qualityHeight == record.qualityHeight &&
                        existing.player.equals(record.player, ignoreCase = true)
                )
            if (superseded) removed += existing
            superseded
        }
        writeIndex(
            video.animeId,
            index.copy(records = (retained + record).distinctBy { it.playbackUrl }),
        )
        // Replacement authorizes deletion only for records read from this index,
        // and only after the new record has been published successfully.
        removed.filter { it.playbackUrl != record.playbackUrl }
            .forEach { it.playbackUrl.toOfflineLocalFile()?.deleteOfflineDownloadPackage() }
    }

    fun remove(animeId: Long, videoId: Long, playbackUrl: String?): Unit = synchronized(OfflineStorageAccess) {
        val index = readIndex(animeId)
        if (index.records.isEmpty()) return
        val removed = mutableListOf<OfflineDownloadRecord>()
        val retained = index.records.filter { record ->
            val matches = playbackUrl
                ?.takeIf { it.isNotBlank() }
                ?.let { record.playbackUrl == it }
                ?: (record.videoId == videoId)
            if (matches) removed += record
            !matches
        }
        removed.forEach { it.playbackUrl.toOfflineLocalFile()?.deleteOfflineDownloadPackage() }
        if (retained.isEmpty()) indexFile(animeId).delete()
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

    private fun File.isAbandonedPartial(cutoff: Long, unfinished: Lazy<Set<Long>?>): Boolean {
        val part = when {
            extension.equals("part", ignoreCase = true) -> this
            extension.equals("state", ignoreCase = true) || name.endsWith(".part.identity") ->
                File(parentFile, nameWithoutExtension)
            else -> return false
        }
        if (lastModified() > cutoff) return false
        if (!part.name.endsWith(".part") || !part.isFile || part.length() == 0L) return true

        // A track and its checkpoint form one unit, even if only one timestamp changed.
        // This covers legacy single-track names, both HLS/DASH tracks and direct transfers.
        val checkpoints = listOf(part.hlsStateFile(), File(part.parentFile, "${part.name}.identity"))
            .filter { it.isFile && it.length() > 0L }
        if (checkpoints.isEmpty()) return true
        if (part.lastModified() > cutoff || checkpoints.any { it.lastModified() > cutoff }) return false
        val owned = unfinished.value ?: return false
        val videoId = part.name.substringBefore('_').toLongOrNull() ?: return true
        return videoId !in owned
    }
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
    contentCache?.clear()
    sourceQualityCache?.clear()
    contentCache?.awaitPersistence()
    sourceQualityCache?.awaitPersistence()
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
        when {
            stream.isHlsStream() -> downloadHlsAsSingleVideoFile(
                storage = storage,
                video = playback.video,
                stream = stream,
                preferredQuality = request.preferredQuality,
                onProgress = reportProgress,
                isCancelled = request.isCancelled,
                deletePartialOnCancel = request.deletePartialOnCancel,
                bandwidthLimiter = downloadBandwidthLimiter,
            )
            stream.isDashStream() -> downloadDashVideo(
                storage = storage,
                video = playback.video,
                stream = stream,
                preferredQuality = request.preferredQuality,
                onProgress = reportProgress,
                isCancelled = request.isCancelled,
                deletePartialOnCancel = request.deletePartialOnCancel,
                bandwidthLimiter = downloadBandwidthLimiter,
            )
            else -> downloadDirectVideo(
                storage = storage,
                video = playback.video,
                stream = stream,
                preferredQuality = request.preferredQuality,
                onProgress = reportProgress,
                isCancelled = request.isCancelled,
                deletePartialOnCancel = request.deletePartialOnCancel,
                bandwidthLimiter = downloadBandwidthLimiter,
            )
        }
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
            stored.matchesDownloadedPlayback(playback.video, request.preferredQuality) &&
                stored.offlineFiles.any { it.playbackUrl == registered.playbackUrl && it.bytes == registered.bytes }
        }
        ?: throw IOException("Downloaded file was not confirmed by the offline index")
    request.reportCompletedDownload(playback.video, target)
    // The catalog sorts by quality. A completion callback needs the file this request saved,
    // even when an older copy of the same episode has higher quality.
    return downloaded.withOfflineFile(registered)
}

private fun OfflineDownloadRequest.reportCompletedDownload(video: VideoVariant, target: File) {
    val downloadedBytes = target.length().coerceAtLeast(0L)
    onProgress(
        video,
        DownloadProgressInfo(
            fraction = 1f,
            downloadedBytes = downloadedBytes,
            totalBytes = downloadedBytes,
            bytesPerSecond = 0L,
            qualityTitle = target.downloadQualityTitle(),
            voiceTitle = video.downloadVoiceTitle(),
        ),
    )
}

private fun VideoVariant.matchesDownloadedPlayback(
    playbackVideo: VideoVariant,
    preferredQuality: PreferredQuality,
): Boolean {
    val matchesVoice = downloadVoiceSlotKey == playbackVideo.downloadVoiceSlotKey
    return matchesVoice && offlineFiles.any { file ->
        file.matchesPreferredQuality(preferredQuality) && file.bytes > 0L
    }
}

internal fun VideoVariant.withoutOfflinePlayback(): VideoVariant = withoutLocalPlayback()
