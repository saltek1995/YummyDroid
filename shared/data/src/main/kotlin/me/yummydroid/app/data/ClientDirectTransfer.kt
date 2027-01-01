package me.yummydroid.app.data

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private val digestPattern = Regex("[0-9a-f]{64}")

// If-Range goes back through OkHttp's ASCII-only request header builder.
internal fun String?.resumableEtag(): String? = strongDirectDownloadEtag()?.takeIf { tag ->
    tag.length <= 1024 && tag.all { it.code < 127 }
}

@Serializable
data class DirectTransferCheckpoint(
    val version: Int,
    val request: String,
    val resource: String,
    val etag: String,
    val total: Long,
    val bytes: Long,
) {
    fun isUsable(): Boolean =
        version == 1 && request.matches(digestPattern) && resource.matches(digestPattern) &&
            etag.resumableEtag() != null && bytes > 0 && (total == -1L || total >= bytes)
}

open class DownloadTransferFailure(message: String, val statusCode: Int?) : IOException(message)

class TransientDownloadFailure(message: String, code: Int? = null) : DownloadTransferFailure(message, code)

fun downloadHttpFailure(code: Int): IOException {
    val message = "Загрузка недоступна (HTTP $code)."
    return if (code == 408 || code in 500..599) TransientDownloadFailure(message, code)
    else DownloadTransferFailure(message, code)
}

/** An invalid response or prefix cannot be used for a later retry. Transport failures can. */
open class InvalidDirectTransfer(message: String = "Некорректный ответ при загрузке видео.") : IOException(message)

data class DirectTransferResult(val bytes: Long, val alreadyComplete: Boolean)

private const val HEADER_BYTES = 16

fun InputStream.directVideoHeader(): ByteArray = try {
    ByteArray(HEADER_BYTES).also { DataInputStream(this).readFully(it) }
} catch (_: EOFException) {
    byteArrayOf()
}

fun hasMp4Header(header: ByteArray, length: Long): Boolean {
    if (header.size < HEADER_BYTES) return false
    val boxSize = ByteBuffer.wrap(header).int
    if (boxSize < HEADER_BYTES || boxSize % 4 != 0) return false
    if (length >= 0 && boxSize >= length) return false
    if (header.decodeToString(4, 8) != "ftyp") return false
    return when (header.decodeToString(8, 12)) {
        "isom", "iso2", "iso3", "iso4", "iso5", "iso6", "mp41", "mp42", "avc1", "M4V ", "MSNV" -> true
        else -> false
    }
}

fun hasDirectVideoHeader(header: ByteArray, length: Long, extension: String): Boolean {
    if (header.size < HEADER_BYTES || length in 0L until HEADER_BYTES.toLong()) return false
    return when (extension.lowercase()) {
        "mp4", "m4s" -> hasMp4Header(header, length)
        "webm", "mkv" -> ByteBuffer.wrap(header).int == 0x1a45dfa3
        "ts" -> header[0] == 0x47.toByte() && (header[3].toInt() and 0x30) != 0 &&
            (length < 0 || length >= 188)
        else -> false
    }
}

internal fun Response.validateDirectMediaType(extension: String) {
    val types = headers("Content-Type")
    if (types.size > 1) throw InvalidDirectTransfer()
    val declared = types.singleOrNull()?.let { it.toMediaTypeOrNull() ?: throw InvalidDirectTransfer() }
    for (type in listOfNotNull(declared, body.contentType())) {
        val mime = "${type.type}/${type.subtype}"
        if (mime != "application/octet-stream" && !mime.matchesDirectMedia(extension)) throw InvalidDirectTransfer()
    }
}

private val segmentMimeTypes = setOf("video/mp4", "application/mp4", "video/iso.segment")

private fun String.matchesDirectMedia(extension: String): Boolean = when (extension.lowercase()) {
    "mp4" -> playbackMimeType() == "video/mp4" || this == "application/mp4"
    "m4s" -> this in segmentMimeTypes
    "webm" -> this == "video/webm"
    "mkv" -> playbackMimeType() == "video/x-matroska" || this == "video/matroska"
    "ts" -> this == "video/mp2t"
    else -> false
}

class ClientDirectTransfer(
    url: String,
    headers: Map<String, String> = emptyMap(),
    checkpoint: DirectTransferCheckpoint? = null,
    private val extension: String = "mp4",
) {
    private val source = Request.Builder().url(url).headers(headers.toOkHttpHeaders())
        .header("Accept-Encoding", "identity")
        .removeHeader("Range")
        .removeHeader("If-Range")
        .build()

    // Include all effective source headers without persisting credentials or signed URLs.
    private val requestId = buildString {
        append(source.url).append('\n')
        source.headers.names().sortedBy { it.lowercase() }.forEach { name ->
            append(name.lowercase()).append(':')
            source.headers.values(name).forEach { append(it.length).append(':').append(it) }
            append('\n')
        }
    }.sha256Hex()

    val saved = checkpoint?.takeIf {
        // Older URL-only checkpoints predate header-aware identities.
        it.isUsable() && (it.request == requestId || (headers.isEmpty() && it.request == url.sha256Hex()))
    }
    private val replacingSource = saved == null && checkpoint?.isUsable() == true

    internal val request: Request = saved?.let {
        source.newBuilder()
            .header("Range", "bytes=${it.bytes}-")
            .header("If-Range", it.etag)
            .build()
    } ?: source

    suspend fun download(
        client: OkHttpClient,
        discard: () -> Unit,
        partialSize: () -> Long,
        partialHeader: () -> ByteArray,
        writeBody: suspend (Response, DirectTransferPlan) -> Long,
    ): DirectTransferResult {
        var preservePrevious = replacingSource
        try {
            return client.withCancellableResponse(request) { response ->
                val plan = plan(response)
                if (!plan.alreadyComplete) {
                    validateResponsePrefix(response, plan)
                    if (plan.startingBytes == 0L) {
                        // Even a 200 response from a mirror can be an error page. Only replace
                        // the old checkpoint once the new media header has been verified.
                        currentCoroutineContext().ensureActive()
                        discard()
                        preservePrevious = false
                    }
                }
                if (partialSize() != plan.startingBytes) throw InvalidDirectTransfer()
                val size = if (plan.alreadyComplete) plan.startingBytes else writeBody(response, plan)
                validateCompletedFile(plan, size, partialSize, partialHeader)
                DirectTransferResult(size, plan.alreadyComplete)
            }
        } catch (failure: InvalidDirectTransfer) {
            if (!preservePrevious) discard()
            throw failure
        }
    }

    private fun validateResponsePrefix(response: Response, plan: DirectTransferPlan) {
        val prefix = response.peekBody(HEADER_BYTES.toLong()).bytes()
        if (plan.startingBytes == 0L) {
            if (!hasDirectVideoHeader(prefix, plan.totalBytes, extension)) throw InvalidDirectTransfer()
        } else {
            // A range starts inside the file, so it need not repeat the container signature.
            val text = prefix.decodeToString().trimStart().lowercase()
            if (text.startsWith("<html") || text.startsWith("<!doctype")) throw InvalidDirectTransfer()
        }
    }

    private fun validateCompletedFile(
        plan: DirectTransferPlan,
        size: Long,
        partialSize: () -> Long,
        partialHeader: () -> ByteArray,
    ) {
        if (!isCompletedVideoSize(size) || partialSize() != size) throw InvalidDirectTransfer()
        if (plan.totalBytes >= 0L && plan.totalBytes != size) throw InvalidDirectTransfer()
        if (!hasDirectVideoHeader(partialHeader(), size, extension)) throw InvalidDirectTransfer()
    }

    internal fun plan(response: Response): DirectTransferPlan = with(response) {
        val ranges = headers("Content-Range")
        val etag = headers("ETag").singleOrNull().resumableEtag()
        val resource = response.request.url.toString().sha256Hex()
        val resume = resumeCheckpoint(ranges, etag, resource)
        val prefix = resume?.bytes ?: 0L
        if (resume != null && code == 416) {
            if (!ranges.singleOrNull().equals("bytes */$prefix", ignoreCase = true) ||
                (resume.total >= 0L && resume.total != prefix)
            ) throw InvalidDirectTransfer()
            return DirectTransferPlan(prefix, prefix, resume, alreadyComplete = true)
        }
        validateDirectMediaType(extension)
        val length = checkedContentLength()
        val total = resume?.resumedSize(ranges.singleOrNull(), length) ?: length
        val next = etag?.let { DirectTransferCheckpoint(1, requestId, resource, it, total, prefix) }
        DirectTransferPlan(prefix, total, next)
    }

    private fun Response.resumeCheckpoint(ranges: List<String>, etag: String?, resource: String): DirectTransferCheckpoint? =
        when (code) {
            200 -> {
                if (ranges.isNotEmpty()) throw InvalidDirectTransfer()
                null
            }
            206, 416 -> saved?.takeIf { it.etag == etag && it.resource == resource } ?: throw InvalidDirectTransfer()
            else -> {
                if (saved != null && (code == 400 || code == 412)) throw InvalidDirectTransfer()
                throw downloadHttpFailure(code)
            }
        }

    private fun Response.checkedContentLength(): Long {
        val length = body.contentLength()
        val lengths = headers("Content-Length")
        if (headers("Content-Encoding").any { !it.equals("identity", ignoreCase = true) }) throw InvalidDirectTransfer()
        if (lengths.isEmpty()) return length
        if (length < 0L || lengths.singleOrNull()?.toLongOrNull() != length) throw InvalidDirectTransfer()
        return length
    }

    private fun DirectTransferCheckpoint.resumedSize(range: String?, length: Long): Long {
        if (range == null) throw InvalidDirectTransfer()
        val bounds = try {
            parseDownloadContentRange(range)
        } catch (_: IOException) {
            throw InvalidDirectTransfer()
        }
        val size = range.substringAfterLast('/').toLongOrNull() ?: throw InvalidDirectTransfer()
        if (bounds != (bytes until size)) throw InvalidDirectTransfer()
        if (total >= 0L && total != size) throw InvalidDirectTransfer()
        if (length >= 0L && length != size - bytes) throw InvalidDirectTransfer()
        return size
    }
}

class DirectTransferPlan internal constructor(
    val startingBytes: Long,
    val totalBytes: Long,
    val checkpoint: DirectTransferCheckpoint?,
    val alreadyComplete: Boolean = false,
) {
    suspend fun copyBody(
        input: InputStream,
        buffer: ByteArray = ByteArray(DEFAULT_BUFFER_SIZE),
        isCancelled: () -> Boolean = { false },
        write: suspend (ByteArray, Int) -> Unit,
        onProgress: (read: Int, written: Long) -> Unit,
    ): Long {
        require(buffer.isNotEmpty())
        var written = startingBytes
        while (true) {
            currentCoroutineContext().ensureActive()
            check(!isCancelled()) { "Download cancelled" }
            val count = input.read(buffer)
            if (count < 0) break
            if (totalBytes >= 0 && count > totalBytes - written) throw InvalidDirectTransfer()
            write(buffer, count)
            written += count
            onProgress(count, written)
        }
        if (totalBytes >= 0 && written != totalBytes) {
            if (startingBytes > 0) throw InvalidDirectTransfer()
            throw TransientDownloadFailure("Видео загружено не полностью.")
        }
        return written
    }
}
