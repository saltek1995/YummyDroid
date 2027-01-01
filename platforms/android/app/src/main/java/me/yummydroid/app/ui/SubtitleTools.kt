package me.yummydroid.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.text.Subtitle
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CompletableDeferred
import me.yummydroid.app.BuildConfig
import me.yummydroid.app.data.OpenSubtitlesClient
import me.yummydroid.app.data.VideoVariant

@OptIn(UnstableApi::class)
@Composable
internal fun rememberSubtitleToolsSession(video: VideoVariant, player: ExoPlayer): SubtitleToolsSession<Subtitle> {
    val session = rememberEpisodeSubtitles<Subtitle>(video)
    DisposableEffect(session, player) {
        val renderers = player.subtitleRenderers()
        onDispose { renderers.forEach { it.delayMs = 0 } }
    }
    LaunchedEffect(session, player, session.delayMs) {
        player.subtitleRenderers().forEach { it.delayMs = session.delayMs }
    }
    return session
}

internal class AndroidSubtitleMenu(val open: () -> Unit, val anchor: ShelfPopupAnchor?)

@OptIn(UnstableApi::class)
@Composable
internal fun rememberSubtitleTools(
    binding: PlayerControllerBinding,
    view: PlayerView?,
    offline: Boolean = false,
): AndroidSubtitleMenu? {
    val player = binding.player as? ExoPlayer ?: return null
    if (binding.isRemotePlayback) return null
    val session = rememberSubtitleToolsSession(binding.currentVideo, player)
    val latest by rememberUpdatedState(binding)
    val context = LocalContext.current
    var picker by remember { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    val launcher = rememberLauncherForActivityResult(remember { OpenSubtitleDocument() }) { uri ->
        picker?.complete(uri)
    }
    fun select(option: SubtitleOption?) {
        val current = latest.player
        if (option == null) current.disableSubtitles() else current.selectSubtitle(option)
        latest.onSelectedSubtitleKeyChange(option?.subtitleOptionIdentity() ?: SUBTITLE_OFF_KEY)
    }
    val file = session.file
    if (session.fileSelected && file != null && view != null) {
        LocalSubtitleOverlay(player, view, file, binding.settings.subtitleAppearance, session.delayMs)
    }
    val anchor = remember(session) { ShelfPopupAnchor() }.takeIf { session.open }
    val open = rememberPlayerSubtitles(
        session, binding.currentVideo, binding.animeTitle, binding.settings.contentLanguage, offline,
        tracks = binding.subtitleOptions.map { option ->
            SubtitleRow(option.label, option.language, option.matchesSelectedSubtitleKey(binding.selectedSubtitleKey)) {
                select(option)
            }
        },
        off = binding.selectedSubtitleKey == SUBTITLE_OFF_KEY,
        disable = { select(null) },
        search = { OpenSubtitlesClient(context, BuildConfig.VERSION_NAME) },
        decode = ::parseLocalSubtitle,
        pick = {
            val result = CompletableDeferred<Uri?>()
            picker = result
            val resume = player.playWhenReady
            try {
                // Some document providers classify SRT and ASS files as binary data.
                launcher.launch(arrayOf("*/*"))
                latest.onExternalOpened()
                val uri = result.await()
                if (resume) latest.onRequestPlay()
                uri?.let { context.contentResolver.readSubtitleDocument(it) }
            } finally {
                if (picker === result) picker = null
            }
        },
        applyFile = { select(null) },
        loading = binding.subtitlesLoading,
        retry = binding.retrySubtitles,
        popup = anchor,
    )
    return AndroidSubtitleMenu(open, anchor)
}
