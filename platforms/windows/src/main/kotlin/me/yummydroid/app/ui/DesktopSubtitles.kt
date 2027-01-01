package me.yummydroid.app.ui

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.R
import me.yummydroid.app.data.*
import me.yummydroid.app.player.VideoInput
import me.yummydroid.app.player.VideoTrack
import okhttp3.OkHttpClient

/** Page captions use the public-media client, never the signed-in site's HTTP session. */
internal suspend fun ResolvedSubtitleTrack.loadDocument(
    client: OkHttpClient = desktopDownloadClient,
    session: PlaybackRuntimeSession? = null,
): SubtitleDocument {
    val body = loadRemoteSubtitle(client, session)
    require(body.fileExtension in setOf("vtt", "ass", "ssa", "srt"))
    return SubtitleDocument(body.text.encodeToByteArray(), body.fileExtension, body.mimeType)
}

private fun VideoTrack.identity() = SubtitleTrackIdentity(id.toString(), null, label)

private fun ResolvedSubtitleTrack.identity() = SubtitleTrackIdentity(uri, language, label, external = true)

/** null leaves VLC alone until its default is known or the requested document is attached. */
internal fun desktopSubtitleId(choice: SubtitleChoice?, embedded: List<VideoTrack>, documentId: Int?): Int? =
    when (choice) {
        null -> null
        SubtitleChoice.Off -> -1
        SubtitleChoice.File -> documentId
        is SubtitleTrackIdentity -> if (choice.external) documentId else {
            resolveSubtitleTrack(choice, embedded) { it.identity() }?.id ?: -1
        }
    }

@Composable
internal fun rememberDesktopSubtitleTools(
    video: VideoVariant, title: String, settings: AppSettings, controls: PlayerRemote?, input: VideoInput?, offline: Boolean,
    captions: List<ResolvedSubtitleTrack>,
    session: SubtitleToolsSession<SubtitleDocument>,
    popup: ShelfPopupAnchor?,
): (() -> Unit)? {
    val sources = remember(session) { mutableMapOf<String, SubtitleDocument>() }
    val engine = controls?.engine as? WindowsVlcEngine ?: return null
    if (input == null) return null
    val snapshot = key(engine) { engine.state.collectAsState() }
    val tracks by remember(engine) { derivedStateOf { snapshot.value.subtitleTracks } }
    val active by remember(engine) { derivedStateOf { snapshot.value.subtitleId } }
    val attachments = remember(session, engine) { DesktopSubtitleAttachments(engine, sources) }
    val choice = session.choice
    val restore = when {
        choice == SubtitleChoice.File -> session.file?.subtitle
        choice is SubtitleTrackIdentity && choice.external -> sources[choice.key]
        else -> null
    }
    LaunchedEffect(session, engine, session.delayMs) { engine.setSubtitleDelay(session.delayMs) }
    LaunchedEffect(session, engine, restore, session.busy) {
        if (restore != null) attachments.restore(session, choice, restore)
    }
    val embedded = tracks.filterNot { it.id in attachments.ids.values }
    val desired = desktopSubtitleId(choice, embedded, restore?.let { attachments.ids[it] })
    LaunchedEffect(session, engine, desired, active, session.busy) {
        if (!session.busy && desired != null && active != desired) engine.setSubtitle(desired)
    }
    val subtitles = uiText(R.string.player_subtitles)
    val pickFile = uiText(R.string.subtitle_open_file)
    val rows = remember(session, engine, embedded, active, desired, captions, subtitles, choice) {
        attachments.rows(embedded, captions, active, desired, subtitles, choice)
    }
    return key(engine) {
        rememberPlayerSubtitles(
            session, video, title, settings.contentLanguage, offline, rows,
            popup = popup,
            off = active < 0, disable = { engine.setSubtitle(-1) },
            search = ::desktopOpenSubtitles,
            decode = { bytes, name -> decodeSubtitleDocument(bytes, name) },
            pick = { controls.pickSubtitleFile(pickFile) },
            applyFile = attachments::attach,
        )
    }
}

private class DesktopSubtitleAttachments(
    private val engine: WindowsVlcEngine,
    private val sources: MutableMap<String, SubtitleDocument>,
) {
    val ids = mutableStateMapOf<SubtitleDocument, Int>()

    suspend fun attach(file: SubtitleDocument) {
        ids[file] = engine.attachSubtitle(file.bytes, file.extension)
    }

    suspend fun restore(session: SubtitleToolsSession<SubtitleDocument>, choice: SubtitleChoice?, file: SubtitleDocument) {
        if (session.busy || file in ids) return
        try {
            if (engine.awaitSubtitleReady()) attach(file)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            session.reportRestoreFailure(choice)
        }
    }

    private fun SubtitleToolsSession<SubtitleDocument>.reportRestoreFailure(failed: SubtitleChoice?) {
        if (choice != failed || busy) return
        choice = SubtitleChoice.Off
        error = if (failed == SubtitleChoice.File) SubtitleFailure.File else SubtitleFailure.Track
    }

    fun rows(
        embedded: List<VideoTrack>, captions: List<ResolvedSubtitleTrack>, active: Int, desired: Int?,
        subtitles: String, choice: SubtitleChoice?,
    ): List<SubtitleRow> {
        val source = resolveSubtitleTrack(choice, captions) { it.identity() }
        return buildList {
            embedded.forEach { track ->
                add(SubtitleRow(track.label, null, track.id == active, identity = track.identity()) {
                    engine.setSubtitle(track.id)
                })
            }
            captions.forEachIndexed { index, track ->
                val label = track.label.ifBlank { track.language ?: "$subtitles ${index + 1}" }
                val selected = track === source && desired == active
                add(SubtitleRow(label, track.language, selected, requiresNetwork = true, identity = track.identity()) {
                    val file = sources[track.uri] ?: engine.loadSubtitle(track).also { sources[track.uri] = it }
                    attach(file)
                })
            }
        }
    }
}

internal suspend fun PlayerRemote.pickSubtitleFile(
    title: String,
    choose: DesktopFileChooser = ::chooseDesktopFile,
): SubtitleFile<SubtitleDocument>? {
    val playing = intentPlaying
    if (playing) setPlaying(false)
    val file = try {
        choose(title, "*.srt;*.vtt;*.ass;*.ssa", java.awt.FileDialog.LOAD)
    } finally {
        if (playing) setPlaying(true)
    } ?: return null
    return withContext(Dispatchers.IO) {
        require(file.isFile && file.length() in 1L..MAX_LOCAL_SUBTITLE_BYTES.toLong())
        val bytes = file.inputStream().use { it.readSubtitleBytes() }
        SubtitleFile(file.name, decodeSubtitleDocument(bytes, file.name))
    }
}
