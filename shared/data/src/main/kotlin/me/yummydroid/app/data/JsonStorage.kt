package me.yummydroid.app.data

import java.io.File
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

val AppJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

inline fun <reified T> String.decodeAppJsonOrNull(): T? {
    return runCatching { AppJson.decodeFromString<T>(this) }.getOrNull()
}

inline fun <reified T> T.encodeAppJson(): String {
    return AppJson.encodeToString(this)
}

inline fun <reified T> File.readJsonOrNull(): T? {
    if (!exists()) return null
    return runCatching {
        synchronized(StorageFilePublicationLock) { readText() }.decodeAppJsonOrNull<T>()
    }.getOrNull()
}

@PublishedApi
internal val StorageFilePublicationLock = Any()

inline fun <T> withStorageFilePublicationLock(block: () -> T): T = synchronized(StorageFilePublicationLock, block)

inline fun <reified T> File.writeJson(value: T) {
    writeTextAtomically(value.encodeAppJson())
}

fun File.writeTextAtomically(text: String) {
    val target = absoluteFile
    target.parentFile?.mkdirs()
    val temporary = File.createTempFile(".${target.name}.", ".tmp", target.parentFile)
    try {
        temporary.writeText(text)
        target.replaceAtomicallyWith(temporary)
    } catch (failure: Throwable) {
        runCatching { Files.deleteIfExists(temporary.toPath()) }.onFailure(failure::addSuppressed)
        throw failure
    }
}

fun File.replaceAtomicallyWith(temporary: File) {
    if (File.separatorChar == '\\') retryWindowsRename { publish(temporary) }
    else publish(temporary)
}

private fun File.publish(temporary: File) = synchronized(StorageFilePublicationLock) {
    try {
        Files.move(temporary.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(temporary.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    Unit
}

// Windows may briefly deny replacement while a file handle is closing. Only retry
// the rename of already staged bytes, outside the global publication lock.
fun retryWindowsRename(rename: () -> Unit) {
    var delayMs = 5L
    while (true) {
        try {
            rename()
            return
        } catch (failure: AccessDeniedException) {
            if (delayMs > 40L) throw failure
            try {
                Thread.sleep(delayMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw failure
            }
            delayMs *= 2
        }
    }
}
