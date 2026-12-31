package me.yummydroid.app.ui

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class DesktopImageKey(val url: String, val targetWidthPx: Int?)

internal const val desktopPosterMaxWidth = 1024

// Keep avatars and list thumbnails small, and reuse each decode across adjacent window sizes.
internal fun desktopImageKey(url: String, posterWidthPx: Int?) = DesktopImageKey(url, when {
    posterWidthPx == null -> null
    posterWidthPx <= 64 -> 64
    posterWidthPx <= 96 -> 96
    posterWidthPx <= 128 -> 128
    posterWidthPx <= 192 -> 192
    posterWidthPx <= 256 -> 256
    posterWidthPx <= 384 -> 384
    posterWidthPx <= 512 -> 512
    posterWidthPx <= 768 -> 768
    else -> desktopPosterMaxWidth
})

internal class DesktopImageCache(
    // At 2x scaling, allow over 100 covers decoded at 512 x 768.
    posterBytes: Long = 160L * 1024 * 1024,
    posterEntries: Int = 256,
    artworkBytes: Long = 32L * 1024 * 1024,
    artworkEntries: Int = 64,
    parallelism: Int = 5,
    private val fetch: suspend (String, Int?, Boolean) -> ImageBitmap?,
) {
    // Opening a gallery must not displace the catalog behind it.
    private val posters = BitmapLru(posterBytes, posterEntries)
    private val artwork = BitmapLru(artworkBytes, artworkEntries)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(parallelism)
    // Share decoded pixels across network changes, but never keep an online fetch alive for an offline card.
    private data class Load(val key: DesktopImageKey, val allowNetwork: Boolean)
    private val pending = mutableMapOf<Load, Request>()

    private fun pool(key: DesktopImageKey) = if (key.targetWidthPx == null) artwork else posters

    fun peek(key: DesktopImageKey): ImageBitmap? = synchronized(pending) { pool(key)[key] }

    fun memoryBytes(): Long = synchronized(pending) { posters.bytes + artwork.bytes }

    fun clear() = synchronized(pending) {
        posters.clear()
        artwork.clear()
        // Let existing views finish loading without undoing a manual clear.
        pending.values.forEach { it.cacheable = false }
    }

    suspend fun load(key: DesktopImageKey, allowNetwork: Boolean = true): ImageBitmap? {
        val load = Load(key, allowNetwork)
        val request = synchronized(pending) {
            pool(key)[key]?.let { return it }
            pending.getOrPut(load) { Request(load) }.also { it.subscribers++ }
        }
        try {
            return request.result.await()
        } finally {
            // Only the last departing card can cancel a shared or queued fetch.
            val abandoned = synchronized(pending) {
                --request.subscribers == 0 && pending.remove(load, request)
            }
            if (abandoned) request.result.cancel()
        }
    }

    private inner class Request(load: Load) {
        var subscribers = 0
        var cacheable = true

        // Start on await, outside the cache lock. A detached request may finish
        // after another card has already started a new request for the same key.
        val result = scope.async(start = CoroutineStart.LAZY) {
            val key = load.key
            val image = slots.withPermit { fetch(key.url, key.targetWidthPx, load.allowNetwork) }
            synchronized(pending) {
                if (pending.remove(load, this@Request) && cacheable && image != null) pool(key).put(key, image)
            }
            image
        }
    }
}

private class BitmapLru(private val byteLimit: Long, private val entryLimit: Int) {
    private val images = LinkedHashMap<DesktopImageKey, ImageBitmap>(64, 0.75f, true)
    var bytes = 0L
        private set

    // The desktop decoder returns 32-bit pixels.
    private val ImageBitmap.decodedBytes get() = width.toLong() * height * 4

    operator fun get(key: DesktopImageKey) = images[key]

    fun clear() {
        images.clear()
        bytes = 0L
    }

    fun put(key: DesktopImageKey, image: ImageBitmap) {
        if (image.decodedBytes > byteLimit) return
        images.put(key, image)?.let { bytes -= it.decodedBytes }
        bytes += image.decodedBytes
        val oldest = images.entries.iterator()
        while (bytes > byteLimit || images.size > entryLimit) {
            bytes -= oldest.next().value.decodedBytes
            oldest.remove()
        }
    }
}
