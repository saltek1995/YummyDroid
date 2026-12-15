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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.data.OfflineAnimeStorage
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
class YummyDroidApplication : Application(), ImageLoaderFactory {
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

// StateOperationCoordination
internal class StateOperationLease internal constructor(
    private val isCurrentGeneration: () -> Boolean,
) {
    val isCurrent: Boolean
        get() = isCurrentGeneration()
}

internal class LatestStateOperationCoordinator(
    serializeExecution: Boolean = true,
) {
    private val executionMutex = if (serializeExecution) Mutex() else null

    @Volatile
    private var generation = 0L
    private var job: Job? = null

    @get:Synchronized
    val isActive: Boolean
        get() = job?.let { !it.isCancelled && !it.isCompleted } == true

    @Synchronized
    fun launchLatest(
        scope: CoroutineScope,
        block: suspend (StateOperationLease) -> Unit,
    ): Job {
        val operationGeneration = ++generation
        val lease = StateOperationLease { synchronized(this) { generation == operationGeneration } }
        val previous = job
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            if (executionMutex != null) executionMutex.withLock {
                if (lease.isCurrent) block(lease)
            } else {
                if (lease.isCurrent) block(lease)
            }
        }
        job = launched
        launched.invokeOnCompletion {
            synchronized(this) {
                if (job === launched) job = null
            }
        }
        // Cancellation can synchronously run completion callbacks on the main thread.
        // Publish the replacement first so the previous job cannot clear its slot.
        previous?.cancel()
        launched.start()
        return launched
    }

    @Synchronized
    fun cancel() {
        generation += 1L
        val previous = job
        job = null
        previous?.cancel()
    }
}

internal class SerialStateOperationCoordinator {
    private val executionMutex = Mutex()

    @Volatile
    private var generation = 0L
    private var tail: Job? = null
    private val jobs = mutableSetOf<Job>()

    @Synchronized
    fun launch(
        scope: CoroutineScope,
        block: suspend (StateOperationLease) -> Unit,
    ): Job {
        val operationGeneration = ++generation
        val lease = StateOperationLease { synchronized(this) { generation == operationGeneration } }
        val predecessor = tail
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            predecessor?.join()
            executionMutex.withLock { block(lease) }
        }
        jobs += launched
        tail = launched
        launched.invokeOnCompletion {
            synchronized(this) {
                jobs -= launched
                if (tail === launched) tail = null
            }
        }
        launched.start()
        return launched
    }

    @Synchronized
    fun cancel() {
        generation += 1L
        val pending = jobs.toList()
        jobs.clear()
        tail = null
        pending.forEach(Job::cancel)
    }
}

internal class KeyedLatestStateOperationCoordinator<K> {
    private val coordinators = mutableMapOf<K, LatestStateOperationCoordinator>()

    @Synchronized
    fun launchLatest(
        key: K,
        scope: CoroutineScope,
        block: suspend (StateOperationLease) -> Unit,
    ) {
        val coordinator = coordinators.getOrPut(key) { LatestStateOperationCoordinator() }
        val job = coordinator.launchLatest(scope, block)
        job.invokeOnCompletion {
            synchronized(this) {
                if (coordinators[key] === coordinator && !coordinator.isActive) {
                    coordinators.remove(key)
                }
            }
        }
    }

    @Synchronized
    fun cancel(key: K) {
        coordinators.remove(key)?.cancel()
    }

    @Synchronized
    fun cancelAll() {
        val pending = coordinators.values.toList()
        coordinators.clear()
        pending.forEach(LatestStateOperationCoordinator::cancel)
    }
}
