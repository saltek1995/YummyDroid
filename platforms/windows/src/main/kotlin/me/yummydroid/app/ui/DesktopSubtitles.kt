package me.yummydroid.app.ui

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import me.yummydroid.app.player.VideoPhase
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
    val attached = remember(session, engine) { mutableStateMapOf<SubtitleDocument, Int>() }
    suspend fun attach(file: SubtitleDocument) {
        attached[file] = engine.attachSubtitle(file.bytes, file.extension)
    }
    val choice = session.choice
    val restore = when {
        choice == SubtitleChoice.File -> session.file?.subtitle
        choice is SubtitleTrackIdentity && choice.external -> sources[choice.key]
        else -> null
    }
    LaunchedEffect(session, engine, session.delayMs) { engine.setSubtitleDelay(session.delayMs) }
    LaunchedEffect(session, engine, restore, session.busy) {
        if (restore != null && !session.busy && restore !in attached) {
            try {
                val ready = engine.state.first { it.phase != VideoPhase.Opening && it.phase != VideoPhase.Buffering }
                if (ready.phase == VideoPhase.Playing || ready.phase == VideoPhase.Paused) attach(restore)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (session.choice == choice && !session.busy) {
                    session.choice = SubtitleChoice.Off
                    session.error = if (choice == SubtitleChoice.File) SubtitleFailure.File else SubtitleFailure.Track
                }
            }
        }
    }
    val embedded = tracks.filterNot { it.id in attached.values }
    val desired = desktopSubtitleId(choice, embedded, restore?.let { attached[it] })
    LaunchedEffect(session, engine, desired, active, session.busy) {
        if (!session.busy && desired != null && active != desired) engine.setSubtitle(desired)
    }
    val subtitles = uiText(R.string.player_subtitles)
    val pickFile = uiText(R.string.subtitle_open_file)
    val rows = remember(session, engine, embedded, active, desired, captions, subtitles, choice) {
        val source = resolveSubtitleTrack(choice, captions) { it.identity() }
        buildList {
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
    return key(engine) {
        rememberPlayerSubtitles(
            session, video, title, settings.contentLanguage, offline, rows,
            popup = popup,
            off = active < 0, disable = { engine.setSubtitle(-1) },
            search = ::desktopOpenSubtitles,
            decode = { bytes, name -> decodeSubtitleDocument(bytes, name) },
            pick = {
                val playing = controls.intentPlaying
                if (playing) controls.setPlaying(false)
                val file = try {
                    chooseDesktopFile(pickFile, "*.srt;*.vtt;*.ass;*.ssa")
                } finally {
                    if (playing) controls.setPlaying(true)
                }
                file?.let {
                    withContext(Dispatchers.IO) {
                        require(it.isFile && it.length() in 1L..MAX_LOCAL_SUBTITLE_BYTES.toLong())
                        SubtitleFile(it.name, decodeSubtitleDocument(it.inputStream().use { stream -> stream.readSubtitleBytes() }, it.name))
                    }
                }
            },
            applyFile = { attach(it) },
        )
    }
}
