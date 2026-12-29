package me.yummydroid.app

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.yummydroid.app.data.OfflineVideoFile

interface ExportFolder<T : Any> {
    val tree: T?
    val name: String
    fun hasAccess(uri: T): Boolean
    suspend fun select(uri: T?)
}

val Long?.downloadOwnerKey: String
    get() = if (this == null) "guest" else "profile_$this"

enum class ExportProblem { Source, Unsupported, Destination, Picker, Incomplete }

class ExportFailure(val problem: ExportProblem, cause: Throwable? = null) : IOException(cause)

fun exportDocumentName(title: String, episode: String): String {
    fun clean(value: String) = value.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]+"""), " ")
        .replace(Regex("""\s+"""), " ").trim(' ', '.')
    val parts = listOf(clean(title).take(64), clean(episode).take(48))
        .map { it.trimEnd(Char::isHighSurrogate) }.filter(String::isNotBlank)
    // Leave room for providers that append a numeric suffix to duplicate names.
    var stem = parts.joinToString(" - ").ifBlank { "YummyDroid" }
    while (stem.toByteArray().size > 232) stem = stem.dropLast(1)
    return stem.trimEnd { it.isHighSurrogate() || it == ' ' || it == '.' } + ".mp4"
}

val autoExportMutex = Mutex()

data class AutoExportName(val name: String, val suffix: String)

fun autoExportName(animeId: Long, title: String, episode: String, file: OfflineVideoFile): AutoExportName {
    // The local path identifies the episode, voice, provider and quality across retries. The
    // localized title can change between runs, and different titles can be truncated identically.
    val id = UUID.nameUUIDFromBytes("$animeId:${file.playbackUrl}".toByteArray()).toString().replace("-", "").take(12)
    val suffix = " [$id].mp4"
    val label = listOf(episode, file.voiceTitle, file.qualityTitle).filter(String::isNotBlank).joinToString(" • ")
    return AutoExportName(exportDocumentName(title, label).removeSuffix(".mp4") + suffix, suffix)
}

interface AutoExportDocuments<T> {
    fun contains(suffix: String): Boolean
    fun createTemporary(): T
    fun publish(temporary: T, name: String)
    fun delete(temporary: T): Boolean
}

suspend fun <T> AutoExportDocuments<T>.exportOnce(
    name: AutoExportName,
    isCurrent: () -> Boolean,
    write: suspend (T) -> Unit,
) = autoExportMutex.withLock {
    if (!isCurrent() || contains(name.suffix)) return@withLock
    val temporary = createTemporary()
    var published = false
    try {
        write(temporary)
        if (contains(name.suffix)) return@withLock
        // A provider can block while listing children. Recheck the owner after that call.
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return@withLock
        publish(temporary, name.name)
        published = true
    } finally {
        if (!published && !runCatching { delete(temporary) }.getOrDefault(false)) {
            currentCoroutineContext().ensureActive()
            throw ExportFailure(ExportProblem.Incomplete)
        }
    }
}
