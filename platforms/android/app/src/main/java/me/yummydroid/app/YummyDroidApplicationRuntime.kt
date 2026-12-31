package me.yummydroid.app

import android.app.Application
import android.app.ActivityManager
import android.content.Context
import coil.ImageLoader
import coil.Coil
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import me.yummydroid.app.data.OfflineAnimeStorage
import me.yummydroid.app.data.OfflineDownloadQueue
import me.yummydroid.app.data.imageHttpClient
import me.yummydroid.app.data.totalSizeBytes

// Keep headroom for decoded frames and UI allocations on small TV and phone heaps.
internal data class MediaMemoryBudget(val imageFraction: Double, val videoTargetBytes: Int?)

internal fun mediaMemoryBudget(lowRam: Boolean, heapMb: Int): MediaMemoryBudget {
    if (!lowRam && heapMb > 128) return MediaMemoryBudget(0.32, null)
    val videoMb = (heapMb / 4).coerceIn(8, 48)
    return MediaMemoryBudget(0.15, videoMb * 1024 * 1024)
}

internal fun Context.mediaMemoryBudget(): MediaMemoryBudget {
    val manager = getSystemService(ActivityManager::class.java)
    return mediaMemoryBudget(manager?.isLowRamDevice == true, manager?.memoryClass ?: 128)
}

// YummyDroidApplicationRuntime
class YummyDroidApplication : Application(), ImageLoaderFactory, OfflineDownloadQueue {
    override fun unfinishedVideoIds(animeId: Long): Set<Long>? =
        DownloadQueueStorage.unfinishedVideoIds(this, animeId)

    internal val socialDrafts by lazy {
        me.yummydroid.app.ui.SocialDrafts(me.yummydroid.app.data.SocialDraftStorage(this))
    }

    override fun onCreate() {
        super.onCreate()
        SubscriptionNotificationScheduler.configureFromStoredStateAsync(
            context = this,
            runImmediately = false,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .dispatcher(Dispatchers.IO.limitedParallelism(2))
            .okHttpClient { imageHttpClient() }
            .components { add(ImageRetryInterceptor()) }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(this@YummyDroidApplication.mediaMemoryBudget().imageFraction)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve(IMAGE_CACHE_DIR_NAME))
                    .maxSizeBytes(IMAGE_CACHE_MAX_BYTES)
                    .build()
            }
            .crossfade(false)
            .build()
    }

    private companion object {
        const val IMAGE_CACHE_DIR_NAME = "image_cache"
        const val IMAGE_CACHE_MAX_BYTES = 256L * 1024L * 1024L
    }
}

// YummyDroidCacheMaintenance
internal fun calculateAppContentCacheSize(application: Application): Long {
    val roots = listOfNotNull(
        application.cacheDir,
        application.externalCacheDir,
        File(application.filesDir, "source_quality_cache.json"),
    )
        .distinctBy { file -> file.safeCanonicalPath() }
    return roots.sumOf { root -> root.totalSizeBytes() } +
        OfflineAnimeStorage.contentPayloadSizeBytes(application)
}

@OptIn(coil.annotation.ExperimentalCoilApi::class)
internal fun Application.clearRuntimeCacheDirectories() {
    val imageLoader = Coil.imageLoader(this)
    imageLoader.memoryCache?.clear()
    imageLoader.diskCache?.clear()
    me.yummydroid.app.data.clearSubtitleCache(cacheDir)
    // Coil owns its journal and active editors; deleting that directory behind it corrupts the cache.
    cacheDir.deleteChildrenRecursively(except = listOfNotNull(imageLoader.diskCache?.directory?.toFile(), File(cacheDir, "subtitle_streams")))
    externalCacheDir?.deleteChildrenRecursively()
}

private fun File.deleteChildrenRecursively(except: List<File> = emptyList()) {
    if (!exists()) {
        mkdirs()
        return
    }
    listFiles()
        .orEmpty()
        .filterNot { child -> child in except }
        .forEach { child -> child.deleteRecursively() }
    mkdirs()
}

private fun File.safeCanonicalPath(): String {
    return runCatching { canonicalPath }.getOrDefault(absolutePath)
}
