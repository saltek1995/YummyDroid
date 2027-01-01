package me.yummydroid.app.ui

import androidx.compose.runtime.*
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.OpenSubtitles
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.toPlayableSubtitleBody

internal const val SUBTITLE_DELAY_STEP_MS = 100
internal val subtitleDelayRangeMs = -10_000..10_000

internal const val MAX_LOCAL_SUBTITLE_BYTES = 2 * 1024 * 1024

internal fun InputStream.readSubtitleBytes(): ByteArray {
    val buffer = ByteArray(MAX_LOCAL_SUBTITLE_BYTES + 1)
    var count = 0
    while (count < buffer.size) {
        val read = read(buffer, count, buffer.size - count)
        if (read < 0) break
        require(read > 0)
        count += read
    }
    require(count in 1..MAX_LOCAL_SUBTITLE_BYTES)
    return buffer.copyOf(count)
}

internal class SubtitleDocument(val bytes: ByteArray, val extension: String, val mimeType: String)

internal fun decodeSubtitleDocument(bytes: ByteArray, name: String, mime: String? = null): SubtitleDocument {
    require(bytes.size in 1..MAX_LOCAL_SUBTITLE_BYTES)
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    require('\u0000' !in text)
    val body = requireNotNull(text.toPlayableSubtitleBody(mime, name))
    require(body.fileExtension in setOf("vtt", "ass", "ssa", "srt"))
    return SubtitleDocument(body.text.encodeToByteArray(), body.fileExtension, body.mimeType)
}

internal class SubtitleFile<T : Any>(val label: String, val subtitle: T)

/** A null choice leaves the initial selection to the player. Engine events never change an explicit choice. */
internal sealed interface SubtitleChoice {
    data object Off : SubtitleChoice
    data object File : SubtitleChoice
}

internal data class SubtitleTrackIdentity(
    val key: String,
    val language: String?,
    val label: String,
    val external: Boolean = false,
) : SubtitleChoice

private fun String?.subtitleLanguage() = this?.trim()?.lowercase()?.takeUnless { it.isEmpty() || it == "und" }

/** Transport IDs can be reassigned to a different track when the quality or decoder changes. */
internal fun <T> resolveSubtitleTrack(
    choice: SubtitleChoice?,
    tracks: List<T>,
    identity: (T) -> SubtitleTrackIdentity,
): T? {
    if (choice !is SubtitleTrackIdentity) return null
    val language = choice.language.subtitleLanguage()
    val candidates = tracks.filter {
        val track = identity(it)
        track.external == choice.external && track.language.subtitleLanguage() == language
    }
    val matching = candidates.filter { identity(it).label.trim().equals(choice.label.trim(), ignoreCase = true) }
    return matching.firstOrNull { identity(it).key == choice.key }
        ?: matching.singleOrNull()?.takeIf { choice.label.isNotBlank() }
        ?: candidates.singleOrNull()?.takeIf { language != null }
}

internal class SubtitleRow(
    val label: String,
    val language: String?,
    val selected: Boolean,
    val requiresNetwork: Boolean = false,
    val identity: SubtitleTrackIdentity = SubtitleTrackIdentity(label, language, label),
    val select: suspend () -> Unit,
)

internal enum class SubtitleFailure { File, Track }

/** File and timing are scoped to one episode, independent of the decoder or quality. */
internal class SubtitleToolsSession<T : Any> {
    var open by mutableStateOf(false)
    var delayMs by mutableIntStateOf(0)
        private set
    var file by mutableStateOf<SubtitleFile<T>?>(null)
    var choice by mutableStateOf<SubtitleChoice?>(null)
    var fileSelected: Boolean
        get() = choice == SubtitleChoice.File
        set(value) {
            if (value) choice = SubtitleChoice.File else if (fileSelected) choice = SubtitleChoice.Off
        }
    var onlineFileId by mutableStateOf<Int?>(null)
    var downloadsLeft by mutableStateOf<Int?>(null)
    var error by mutableStateOf<SubtitleFailure?>(null)
    var busy by mutableStateOf(false)
    fun changeDelay(value: Int) { delayMs = value.coerceIn(subtitleDelayRangeMs) }
}

@Composable
internal fun <T> rememberSubtitleEpisode(video: VideoVariant, create: () -> T): T =
    remember(video.animeId, video.matchingEpisodeKey, calculation = create)

@Composable
internal fun <T : Any> rememberEpisodeSubtitles(video: VideoVariant): SubtitleToolsSession<T> =
    rememberSubtitleEpisode(video) { SubtitleToolsSession() }

private suspend fun SubtitleToolsSession<*>.selectTrack(row: SubtitleRow?, disable: () -> Unit) {
    if (row == null) disable() else row.select()
    choice = row?.identity ?: SubtitleChoice.Off
    open = false
}

@Composable
internal fun <T : Any> rememberPlayerSubtitles(
    session: SubtitleToolsSession<T>,
    video: VideoVariant,
    title: String,
    language: ContentLanguage,
    offline: Boolean,
    tracks: List<SubtitleRow>,
    off: Boolean,
    disable: () -> Unit,
    search: () -> OpenSubtitles,
    decode: (ByteArray, String) -> T,
    pick: suspend () -> SubtitleFile<T>?,
    applyFile: suspend (T) -> Unit,
    loading: Boolean = false,
    retry: (() -> Unit)? = null,
    popup: ShelfPopupAnchor? = null,
): () -> Unit = key(session) {
    var searching by remember(offline) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Dropping the network scope cancels a page track request without cancelling a local import.
    val networkScope = if (offline) null else rememberCoroutineScope()
    val apply by rememberUpdatedState(applyFile)
    fun request(failure: SubtitleFailure, requiresNetwork: Boolean = false, action: suspend () -> Unit) {
        if (session.busy) return
        val owner = (if (requiresNetwork) networkScope else scope) ?: return
        session.error = null
        session.busy = true
        owner.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                session.error = failure
            } finally {
                session.busy = false
            }
        }
    }
    suspend fun activate(file: SubtitleFile<T>, id: Int?, remaining: Int?) {
        apply(file.subtitle)
        session.error = null
        session.file = file
        session.fileSelected = true
        session.onlineFileId = id
        session.downloadsLeft = remaining
        session.open = false
        searching = false
    }
    CompositionLocalProvider(LocalShelfPopupAnchor provides popup) {
        if (session.open && searching && !offline) {
            OpenSubtitlesDialog(
                service = remember { search() },
                initialTitle = title, initialEpisode = video.episode, initialLanguage = language.apiCode,
                loadedId = session.onlineFileId, decode = decode,
                onSelect = { id, downloaded, remaining ->
                    activate(downloaded ?: checkNotNull(session.file), id, remaining ?: session.downloadsLeft)
                },
                onBack = { searching = false },
            )
        } else if (session.open) {
            SubtitleToolsDialog(
                options = if (offline) tracks.filterNot { it.requiresNetwork } else tracks,
                off = off, fileName = session.file?.label, fileSelected = session.fileSelected,
                delayMs = session.delayMs, onDelay = session::changeDelay,
                loading = loading, importing = session.busy, failure = session.error,
                onSelect = { row -> request(SubtitleFailure.Track, row?.requiresNetwork == true) {
                    session.selectTrack(row, disable)
                } },
                onSelectFile = { request(SubtitleFailure.File) { activate(checkNotNull(session.file), session.onlineFileId, session.downloadsLeft) } },
                onlineFile = session.onlineFileId != null, downloadsLeft = session.downloadsLeft,
                onOpenSearch = if (offline) null else ({ searching = true }),
                onOpenDocument = { request(SubtitleFailure.File) { pick()?.let { activate(it, null, null) } } },
                retry = retry.takeUnless { offline },
                onDismiss = {
                    searching = false
                    session.error = null
                    session.open = false
                },
            )
        }
    }
    return@key { session.open = true }
}
