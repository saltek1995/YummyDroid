package me.yummydroid.app.data

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val SUBTITLE_CACHE_DIR = "subtitle_streams"

fun clearSubtitleCache(cacheDir: File) = SubtitleCacheAccess.clear {
    File(cacheDir, SUBTITLE_CACHE_DIR).clearCacheChildren()
}

// SubtitleCacheFiles
internal fun File.subtitleTextOrNull(): String? = withStorageFilePublicationLock {
    if (!isFile || length() <= 0L) return@withStorageFilePublicationLock null
    runCatching { readText(Charsets.UTF_8) }.getOrNull()
}

internal fun File.writeVerifiedSubtitleCacheFile(text: String, mimeType: String): Boolean {
    val directory = parentFile ?: return false
    val bytes = text.toByteArray(Charsets.UTF_8)
    val tempFile = File(directory, "$name.${System.nanoTime()}.tmp")

    return try {
        // Validate once using the final extension, before replacing the previous cache.
        if (!bytes.toString(Charsets.UTF_8).hasSubtitleCues(mimeType, name)) return false
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return false
        tempFile.writeSynced(bytes)
        check(tempFile.matchesSubtitleBytes(bytes))
        withStorageFilePublicationLock {
            replaceAtomicallyWith(tempFile)
            matchesSubtitleBytes(bytes)
        }
    } catch (failure: Throwable) {
        runCatching { tempFile.delete() }
        failure.throwIfCancellation()
        false
    }
}

private fun File.writeSynced(bytes: ByteArray) {
    FileOutputStream(this).use { output ->
        output.write(bytes)
        output.fd.sync()
    }
}

private fun File.matchesSubtitleBytes(bytes: ByteArray): Boolean =
    isFile && length() == bytes.size.toLong() && readBytes().contentEquals(bytes)

internal fun File.hasSubtitleCues(mimeType: String? = null): Boolean {
    return subtitleTextOrNull()?.hasSubtitleCues(mimeType = mimeType, uri = name) == true
}

// SubtitleTrackMaterializer
internal class SubtitleTrackMaterializer(
    context: Context?,
    private val client: OkHttpClient,
    private val currentTimeMs: () -> Long = System::currentTimeMillis,
    private val cacheDir: File? = context?.applicationContext?.cacheDir,
    private val cacheFileUri: (File) -> String = { Uri.fromFile(it).toString() },
) : CapturedSubtitleCache {
    override suspend fun prepareTracks(
        tracks: List<ResolvedSubtitleTrack>,
        headers: Map<String, String>,
        defer: Boolean,
    ): List<ResolvedSubtitleTrack> = if (defer) deferPlainVttTracks(tracks, headers) else validateTracks(tracks, headers)

    suspend fun deferPlainVttTracks(
        tracks: List<ResolvedSubtitleTrack>,
        headers: Map<String, String>,
    ): List<ResolvedSubtitleTrack> {
        val policy = currentCoroutineContext()[HttpRequestPolicy] as? PlaybackResolveRequestPolicy
            ?: return validateTracks(tracks, headers)
        val cacheGeneration = SubtitleCacheAccess.generation()
        val optionalLoads = Mutex()
        return tracks.mapNotNull { track ->
            if (track.mimeType.equals("text/vtt", ignoreCase = true) &&
                track.uri.toHttpUrlOrNull()?.isHttps == true && !track.isHlsSubtitlePlaylist()) {
                val original = track.copy(headers = track.headers.ifEmpty { headers }.toMap(), deferredLoad = null)
                track.copy(deferredLoad = track.deferredLoad ?: DeferredPlaybackSubtitle { session ->
                    optionalLoads.withLock {
                        withContext(policy) {
                            withOptionalPlaybackSubtitles<String?>(null) {
                                val loaded = if (session != null) {
                                    val body = original.loadRemoteSubtitle(client, session)
                                    materializeBody(original, body.text, cacheGeneration)
                                } else materializeDirectTrack(original, original.headers, cacheGeneration, usePreparation = false)
                                loaded?.takeIf { it.mimeType == "text/vtt" }
                                    ?.uri?.takeIf { it.startsWith("file:", ignoreCase = true) }
                            }
                        }
                    }
                })
            } else validateTracks(listOf(track), headers, cacheGeneration).singleOrNull()
        }.normalizedSubtitleTracks()
    }

    override suspend fun validateTracks(
        tracks: List<ResolvedSubtitleTrack>,
        headers: Map<String, String>,
        cacheGeneration: Long,
    ): List<ResolvedSubtitleTrack> {
        val preparation = kotlinx.coroutines.currentCoroutineContext()[SubtitlePreparation]
        return tracks.mapNotNull { track ->
            withOptionalPlaybackSubtitles<ResolvedSubtitleTrack?>(
                null,
                networkRequired = !track.uri.startsWith("file:", true) && !track.uri.startsWith("content:", true) &&
                    preparation?.contains(track.uri, track.headers.ifEmpty { headers }) != true,
            ) {
                track.validatedTrack(headers, preparation?.cacheGeneration ?: cacheGeneration)
            }
        }
            .normalizedSubtitleTracks()
    }

    override fun materializeCapturedBody(
        url: String,
        contentType: String?,
        body: String,
        cacheGeneration: Long,
    ): ResolvedSubtitleTrack? {
        val mimeType = contentType.subtitleMimeTypeFromContentType() ?: url.subtitleMimeTypeFromUrl()
        return materializeBody(
            track = ResolvedSubtitleTrack(
                uri = url,
                label = url.subtitleLabelFromUrl(),
                mimeType = mimeType,
            ),
            body = body,
            cacheGeneration = cacheGeneration,
        )
    }

    private suspend fun ResolvedSubtitleTrack.validatedTrack(
        fallbackHeaders: Map<String, String>,
        cacheGeneration: Long,
    ): ResolvedSubtitleTrack? {
        val subtitleHeaders = headers.ifEmpty { fallbackHeaders }
        return try {
            if (!isHlsSubtitlePlaylist()) {
                materializeDirectTrack(this, subtitleHeaders, cacheGeneration)
            } else {
                materializeHlsPlaylist(this, subtitleHeaders, cacheGeneration)
            }
        } catch (failure: Throwable) {
            failure.throwIfCancellation()
            if (failure is DownloadSourceCoolingDown || failure is SourceHttpRestricted) throw failure
            null
        }
    }

    private suspend fun materializeDirectTrack(
        track: ResolvedSubtitleTrack,
        headers: Map<String, String>,
        cacheGeneration: Long,
        usePreparation: Boolean = true,
    ): ResolvedSubtitleTrack? {
        val body = when {
            track.uri.startsWith("file:", ignoreCase = true) -> {
                val path = runCatching { track.uri.toUri().path }.getOrNull() ?: return null
                File(path).subtitleTextOrNull() ?: return null
            }
            track.uri.startsWith("content:", ignoreCase = true) -> return track
            else -> getText(track.uri, headers, usePreparation)
        }
        return materializeBody(track, body, cacheGeneration)
    }

    private fun materializeBody(
        track: ResolvedSubtitleTrack,
        body: String,
        cacheGeneration: Long,
    ): ResolvedSubtitleTrack? {
        if (body.looksLikeStandaloneHlsWebVttSegment()) return null
        val playable = body.toPlayableSubtitleBody(mimeType = track.mimeType, uri = track.uri) ?: return null
        val outputFile = cacheDir?.let { subtitleCacheFile(it, track.uri, playable.fileExtension) }
        // A freshly fetched/captured body is authoritative, even when its URL is unchanged.
        return cachePlayableTrack(track, playable, outputFile, cacheGeneration)
    }

    private suspend fun materializeHlsPlaylist(
        track: ResolvedSubtitleTrack,
        headers: Map<String, String>,
        cacheGeneration: Long,
    ): ResolvedSubtitleTrack? {
        val outputFile = cacheDir?.let { subtitleCacheFile(it, track.uri, "vtt") }
        readCachedTrack(track, outputFile, "text/vtt", cacheGeneration)?.let { return it }

        val playable = track.copy(headers = headers).loadRemoteSubtitle(client)
        return cachePlayableTrack(track, playable, outputFile, cacheGeneration)
    }

    private fun readCachedTrack(
        track: ResolvedSubtitleTrack,
        file: File?,
        mimeType: String,
        cacheGeneration: Long,
    ): ResolvedSubtitleTrack? = SubtitleCacheAccess.publish(cacheGeneration) {
        if (file?.isFreshSubtitleCacheFile() != true) return@publish null
        if (file.hasSubtitleCues(mimeType)) track.withSubtitleCacheFile(file, mimeType) else {
            file.delete()
            null
        }
    }

    private fun cachePlayableTrack(
        track: ResolvedSubtitleTrack,
        playable: PlayableSubtitleBody,
        outputFile: File?,
        cacheGeneration: Long,
    ): ResolvedSubtitleTrack? {
        if (outputFile == null) return track.copy(mimeType = playable.mimeType)
        return SubtitleCacheAccess.publish(cacheGeneration) {
            cleanupOldSubtitleFiles(outputFile.parentFile)
            if (outputFile.writeVerifiedSubtitleCacheFile(playable.text, playable.mimeType)) {
                track.withSubtitleCacheFile(outputFile, playable.mimeType)
            } else null
        }
    }

    private suspend fun getText(url: String, headers: Map<String, String>, usePreparation: Boolean = true): String {
        kotlinx.coroutines.currentCoroutineContext()[SubtitlePreparation]?.takeIf { usePreparation }?.let { preparation ->
            val response = preparation.response(url, headers)
            if (response == null || !response.isSuccessful || response.body.isEmpty()) {
                throw IOException("Optional subtitle is unavailable")
            }
            return response.bodyString()
        }
        return client.awaitRequiredResponseBody(url, headers) { code -> "Player returned HTTP $code" }
    }

    private fun subtitleCacheFile(cacheDir: File, sourceUri: String, extension: String): File {
        val safeExtension = extension
            .trim()
            .trimStart('.')
            .lowercase()
            .takeIf { it.isNotBlank() }
            ?: "vtt"
        return File(
            File(cacheDir, SUBTITLE_CACHE_DIR),
            "$SUBTITLE_CACHE_FILE_PREFIX${sourceUri.sha256Hex()}.$safeExtension",
        )
    }

    private fun File.isFreshSubtitleCacheFile(): Boolean {
        if (!isFile || length() <= WEBVTT_HEADER_MIN_BYTES) return false
        return currentTimeMs() - lastModified() <= SUBTITLE_CACHE_TTL_MS
    }

    // Access under the same publication lock as the cache files. Reads still check each file's TTL.
    private var lastCleanupMs: Long? = null

    private fun cleanupOldSubtitleFiles(directory: File?) {
        val now = currentTimeMs()
        val last = lastCleanupMs
        if (last != null && now - last in 0L until CLEANUP_INTERVAL_MS) return
        val entries = directory?.listFiles { _, name -> name.startsWith(SUBTITLE_CACHE_FILE_PREFIX) } ?: return
        lastCleanupMs = now
        for (file in entries) {
            if (now - file.lastModified() > SUBTITLE_CACHE_TTL_MS && file.isFile) file.delete()
        }
    }

    private fun ResolvedSubtitleTrack.withSubtitleCacheFile(
        file: File,
        mimeType: String,
    ): ResolvedSubtitleTrack {
        return copy(
            uri = cacheFileUri(file),
            label = label.ifBlank {
                file.nameWithoutExtension
                    .takeUnless { it.startsWith(SUBTITLE_CACHE_FILE_PREFIX) }
                    .orEmpty()
            },
            mimeType = mimeType,
            headers = emptyMap(),
        )
    }

    private companion object {
        const val CLEANUP_INTERVAL_MS = 10L * 60L * 1000L
        const val SUBTITLE_CACHE_FILE_PREFIX = "subtitle_"
        const val SUBTITLE_CACHE_TTL_MS = 6L * 60L * 60L * 1000L
        const val WEBVTT_HEADER_MIN_BYTES = 8L
    }
}
