package me.yummydroid.app.data

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking

internal fun withTemporaryContentCache(test: suspend (AnimeContentCacheStorage, File) -> Unit) = runBlocking {
    val directory = Files.createTempDirectory("anime-content-cache").toFile()
    val cache = AnimeContentCacheStorage(directory)
    try {
        test(cache, directory)
    } finally {
        // Queue deletion behind pending writes, including an earlier asynchronous refresh.
        cache.clearAsync().await()
        check(!directory.exists())
    }
}
