package me.yummydroid.app.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.yummydroid.app.data.ImageRetryPolicy
import me.yummydroid.app.data.MAX_IMAGE_BYTES
import me.yummydroid.app.data.imageHttpClient
import me.yummydroid.app.data.isAvifImage
import me.yummydroid.app.data.withCancellableResponse
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.SamplingMode

internal const val desktopImageMaxEdge = 4096
private const val maxImagePixels = 12_000_000L
private const val diskLimit = 128L * 1024 * 1024

private val desktopImageSource by lazy {
    DesktopImageSource(desktopPlatform.imageCacheDirectory).also { source ->
        Runtime.getRuntime().addShutdownHook(Thread { source.close() })
    }
}

internal suspend fun fetchDesktopImage(url: String, targetWidthPx: Int?, allowNetwork: Boolean): ImageBitmap? =
    withContext(Dispatchers.IO) { desktopImageSource.fetch(url, targetWidthPx, allowNetwork) }

internal suspend fun desktopImageDiskBytes(): Long =
    withContext(Dispatchers.IO) { desktopImageSource.diskBytes() }

internal suspend fun clearDesktopImageDisk() {
    withContext(Dispatchers.IO) { desktopImageSource.clearDisk() }
}

internal class DesktopImageSource(
    directory: File? = null,
    builder: OkHttpClient.Builder? = null,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : Closeable {
    private val disk = directory?.let { openImageCache(it) }
    private val client = if (builder == null) imageHttpClient(disk?.cache) else imageHttpClient(disk?.cache, builder)

    fun diskBytes(): Long = runCatching { disk?.cache?.size() ?: 0L }.getOrDefault(0L)

    fun clearDisk() {
        disk?.cache?.evictAll()
    }

    override fun close() {
        disk?.close()
    }

    suspend fun fetch(url: String, targetWidthPx: Int?, allowNetwork: Boolean = true): ImageBitmap? = try {
        withTimeoutOrNull(20_000L) {
            val bytes = download(url, allowNetwork) ?: return@withTimeoutOrNull null
            currentCoroutineContext().ensureActive()
            decodeDesktopImage(bytes, targetWidthPx)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private suspend fun download(url: String, allowNetwork: Boolean): ByteArray? {
        val link = url.toHttpUrlOrNull() ?: return null
        val request = Request.Builder().url(link).apply {
            if (!allowNetwork) cacheControl(CacheControl.FORCE_CACHE)
        }.build()
        // OkHttp reports a cache-only miss as 504. Waiting and retrying cannot recover it.
        return fetchBytes(request, if (allowNetwork) ImageRetryPolicy(pause) else null)
    }

    private suspend fun fetchBytes(request: Request, retry: ImageRetryPolicy?): ByteArray? {
        while (true) {
            var failure: Response? = null
            val bytes = try {
                client.withCancellableResponse(request) { response ->
                    if (response.code != 200) {
                        failure = response
                        return@withCancellableResponse null
                    }
                    response.body.byteStream().readNBytes(MAX_IMAGE_BYTES + 1)
                        .takeIf { it.size in 1..MAX_IMAGE_BYTES }
                }
            } catch (error: IOException) {
                if (retry?.retry(error) == true) continue
                return null
            }
            // The response body has been closed before we suspend for a retry.
            if (failure == null || retry?.retry(response = failure) != true) return bytes
        }
    }
}

internal fun validDesktopImageSize(w: Int, h: Int): Boolean =
    w in 1..desktopImageMaxEdge && h in 1..desktopImageMaxEdge && w.toLong() * h <= maxImagePixels

private fun targetSize(w: Int, h: Int, targetWidthPx: Int?): Pair<Int, Int> {
    val width = targetWidthPx?.takeIf { it in 1 until w } ?: w
    return width to (h * width.toDouble() / w).roundToInt().coerceAtLeast(1)
}

private fun decodeDesktopImage(bytes: ByteArray, targetWidthPx: Int?): ImageBitmap? =
    Bitmap().use { source ->
        val (width, height) = if (bytes.isAvifImage()) {
            if (!source.decodeWindowsAvif(bytes)) return null
            targetSize(source.width, source.height, targetWidthPx)
        } else {
            Data.makeFromBytes(bytes).use { data ->
                Codec.makeFromData(data).use { codec ->
                    if (!validDesktopImageSize(codec.width, codec.height)) return null
                    targetSize(codec.width, codec.height, targetWidthPx).also { (w, h) ->
                        codec.decodeInto(source, w, h)
                    }
                }
            }
        }
        if (width == source.width && height == source.height) return source.toDesktopImage()
        Bitmap().use { resized ->
            check(resized.allocN32Pixels(width, height))
            checkNotNull(source.peekPixels()).use { from ->
                checkNotNull(resized.peekPixels()).use { to ->
                    check(from.scalePixels(to, SamplingMode.MITCHELL))
                }
            }
            resized.toDesktopImage()
        }
    }

private fun Codec.decodeInto(bitmap: Bitmap, targetWidth: Int, targetHeight: Int) {
    // JPEG supports native eighths, and WebP can usually decode directly at the display size.
    // Animated frames and other formats may require a temporary original-size buffer.
    val (w, h) = when (encodedImageFormat) {
        EncodedImageFormat.JPEG -> {
            val eighths = (targetWidth * 8 + width - 1) / width
            (width * eighths + 7) / 8 to (height * eighths + 7) / 8
        }
        EncodedImageFormat.WEBP -> targetWidth to targetHeight
        else -> width to height
    }
    check(bitmap.allocN32Pixels(w, h))
    try {
        readPixels(bitmap)
    } catch (failure: IllegalArgumentException) {
        if (w == width && h == height) throw failure
        check(bitmap.allocN32Pixels(width, height))
        readPixels(bitmap)
    }
}

// Compose owns this handle to the immutable pixels. All scratch bitmaps, codecs and data close here.
private fun Bitmap.toDesktopImage() = setImmutable().makeClone().asComposeImageBitmap()

private class ImageDiskCache(val cache: Cache, val channel: FileChannel) : Closeable {
    override fun close() {
        channel.use { cache.close() }
    }
}

private fun openImageCache(directory: File): ImageDiskCache? {
    // OkHttp requires exclusive access. Keep the lock outside its journal directory so even
    // cache recovery cannot remove it. A second window/process can continue without disk caching.
    var channel: FileChannel? = null
    var cache: Cache? = null
    return try {
        Files.createDirectories(directory.toPath())
        channel = FileChannel.open(directory.resolve("images.lock").toPath(), CREATE, WRITE)
        checkNotNull(channel.tryLock())
        cache = Cache(directory.resolve("http"), diskLimit)
        cache.initialize()
        ImageDiskCache(cache, channel)
    } catch (_: Exception) {
        runCatching { cache?.close() }
        runCatching { channel?.close() }
        null
    }
}
