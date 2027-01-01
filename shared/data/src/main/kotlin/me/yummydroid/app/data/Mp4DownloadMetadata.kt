package me.yummydroid.app.data

import java.nio.ByteBuffer
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response

/** A player page may supply a single progressive file with no quality label at all. */
suspend fun ResolvedVideoStream.withDownloadFileHeight(
    video: VideoVariant,
    client: OkHttpClient,
): ResolvedVideoStream {
    if (video.directDownloadUrl() != null || !needsMp4HeightProbe()) return this
    if (publicWebUri(url) == null || PlaybackUrlPolicy.isAdvertising(url, declaredMedia = true)) {
        throw InvalidDirectTransfer()
    }
    val height = Mp4DownloadMetadata(client, this).videoHeight()
    return copy(
        selectedVideoHeight = height,
        maxVideoHeight = height,
        availableQualities = listOf(SourceQuality(height)),
    )
}

private fun ResolvedVideoStream.needsMp4HeightProbe(): Boolean =
    sessionDescriptor == null && selectedVideoHeight == null && url.detectDownloadQualityHeight() == null &&
        !isHlsStream() && !isDashStream() && (mimeType.playbackMimeType() ?: url.mimeTypeFromUrl()) == "video/mp4"

private const val WINDOW_BYTES = 32 * 1024

/** Follow box boundaries only. In particular, skip mdat by its declared size even for a multi-GB file. */
private class Mp4DownloadMetadata(
    val client: OkHttpClient,
    val stream: ResolvedVideoStream,
) {
    private data class Box(val type: String, val data: Long, val end: Long)

    private data class Window(val start: Long, val bytes: ByteArray)

    private val windows = mutableListOf<Window>()
    private var resource: HttpUrl? = null
    private var length = 0L
    private var etag: String? = null
    private var remainingBoxes = 128

    suspend fun videoHeight(): Int {
        val first = load(0)
        checkMedia(hasMp4Header(first.bytes, length))
        val movie = children(Box("file", 0, length), stopAfter = "moov").lastOrNull()
            ?.takeIf { it.type == "moov" } ?: invalid()
        var video: Box? = null
        for (track in children(movie).filter { it.type == "trak" }) {
            val parts = children(track)
            val media = parts.singleOrNull { it.type == "mdia" } ?: invalid()
            val handler = children(media, stopAfter = "hdlr").singleOrNull { it.type == "hdlr" } ?: invalid()
            checkMedia(handler.end - handler.data >= 12)
            if (read(handler.data + 8, 4).int != 0x76696465) continue // vide
            checkMedia(video == null)
            video = parts.singleOrNull { it.type == "tkhd" } ?: invalid()
        }
        val header = video ?: invalid()
        checkMedia(header.end > header.data)
        val dimensionsOffset = when (read(header.data, 1).get().toInt()) {
            0 -> 76
            1 -> 88
            else -> invalid()
        }
        checkMedia(header.end - header.data >= dimensionsOffset + 8)
        val dimensions = read(header.data + dimensionsOffset, 8)
        val width = dimensions.int ushr 16
        val height = dimensions.int ushr 16
        checkMedia(width > 0 && height.validVideoQualityHeight() != null)
        return downloadFormatHeight(width, height)
    }

    private suspend fun children(parent: Box, stopAfter: String? = null): List<Box> {
        val boxes = mutableListOf<Box>()
        var pos = parent.data
        while (pos < parent.end) {
            checkMedia(remainingBoxes-- > 0 && parent.end - pos >= 8)
            val prefix = read(pos, 8)
            val size = prefix.int.toLong() and 0xffffffffL
            val type = ByteArray(4).also { prefix.get(it) }.decodeToString()
            val headerSize = if (size == 1L) 16 else 8
            checkMedia(parent.end - pos >= headerSize)
            val count = when (size) {
                0L -> parent.end - pos
                1L -> read(pos + 8, 8).long
                else -> size
            }
            checkMedia(count >= headerSize && count <= parent.end - pos)
            boxes += Box(type, pos + headerSize, pos + count)
            if (type == stopAfter) break
            pos += count
        }
        return boxes
    }

    private suspend fun read(offset: Long, count: Int): ByteBuffer {
        val window = windows.firstOrNull { offset >= it.start && offset - it.start <= it.bytes.size - count }
            ?: load(offset)
        checkMedia(window.bytes.size >= count)
        return ByteBuffer.wrap(window.bytes, (offset - window.start).toInt(), count)
    }

    private suspend fun load(offset: Long): Window {
        // Never join disjoint ranges of unverified or different versions of a resource.
        checkMedia(windows.size < 4 && (windows.isEmpty() || etag != null))
        val last = if (length == 0L) WINDOW_BYTES - 1L else offset + minOf(WINDOW_BYTES.toLong(), length - offset) - 1
        val requested = offset..last
        val request = stream.downloadRequest(stream.url, requested).newBuilder()
            .apply { etag?.let { header("If-Range", it) } }.build()
        return client.withCancellableResponse(request) { response ->
            validateResource(response)
            val bytes = if (response.code == 206) readRange(response, requested) else readPrefix(response, offset)
            Window(offset, bytes).also { windows += it }
        }
    }

    private fun validateResource(response: Response) {
        if (response.code != 206 && response.code != 200) throw downloadHttpFailure(response.code)
        response.validateDirectMediaType("mp4")
        checkMedia(response.header("Content-Encoding", "identity").equals("identity", true))
        val tag = response.headers("ETag").singleOrNull().resumableEtag()
        if (windows.isEmpty()) {
            etag = tag
            resource = response.request.url
        } else checkMedia(resource == response.request.url && etag == tag)
    }

    private fun readRange(response: Response, requested: LongRange): ByteArray {
        val rangeHeader = response.headers("Content-Range").singleOrNull() ?: invalid()
        val range = parseDownloadContentRange(rangeHeader)
        val total = rangeHeader.substringAfterLast('/').toLongOrNull() ?: invalid()
        checkMedia(range.first == requested.first && range.last <= requested.last && (length == 0L || length == total))
        length = total
        return response.body.source().readByteArray(range.last - requested.first + 1)
    }

    private fun readPrefix(response: Response, offset: Long): ByteArray {
        checkMedia(length == 0L && offset == 0L && response.header("Content-Range") == null)
        val prefix = response.peekBody(WINDOW_BYTES.toLong()).bytes()
        length = response.body.contentLength().takeIf { it >= 0L } ?: prefix.size.toLong()
        return prefix
    }

    private fun checkMedia(condition: Boolean) {
        if (!condition) invalid()
    }

    private fun invalid(): Nothing = throw InvalidDirectTransfer("Не удалось определить разрешение видео в MP4.")
}
