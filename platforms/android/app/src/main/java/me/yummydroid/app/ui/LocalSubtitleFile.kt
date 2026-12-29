package me.yummydroid.app.ui

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.Subtitle
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.SubtitleAppearance

internal class OpenSubtitleDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@OptIn(UnstableApi::class)
internal typealias LocalSubtitleFile = SubtitleFile<Subtitle>

@OptIn(UnstableApi::class)
internal suspend fun ContentResolver.readSubtitleDocument(uri: Uri): LocalSubtitleFile = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0)?.trim()?.take(160) else null
    }.orEmpty()
    val bytes = requireNotNull(openInputStream(uri)).use { it.readSubtitleBytes() }
    LocalSubtitleFile(name, parseLocalSubtitle(bytes, name))
}

@OptIn(UnstableApi::class)
internal fun parseLocalSubtitle(bytes: ByteArray, name: String): Subtitle {
    val document = decodeSubtitleDocument(bytes, name)
    val format = Format.Builder().setSampleMimeType(document.mimeType).build()
    val parser = DefaultSubtitleParserFactory().create(format)
    val subtitle = parser.parseToLegacySubtitle(document.bytes, 0, document.bytes.size)
    require((0 until subtitle.eventTimeCount).any { subtitle.getCues(subtitle.getEventTime(it)).isNotEmpty() })
    return subtitle
}

/** A separate layer keeps a document selection out of the media queue, Cast, and network requests. */
@Composable
@OptIn(UnstableApi::class)
internal fun LocalSubtitleOverlay(
    player: Player,
    view: PlayerView,
    file: LocalSubtitleFile,
    appearance: SubtitleAppearance,
    delayMs: Int,
) {
    val host = view.subtitleView ?: return
    val layer = remember(host) { SubtitleView(host.context) }
    DisposableEffect(host, layer) {
        host.addView(layer, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        onDispose { host.removeView(layer) }
    }
    SideEffect { layer.applySubtitleAppearance(appearance) }
    LaunchedEffect(layer, file, player, delayMs) {
        val subtitle = file.subtitle
        var previousIndex: Int? = null
        while (isActive) {
            val position = subtitlePositionUs(player.currentPosition * 1_000L, delayMs)
            val nextIndex = subtitle.getNextEventTimeIndex(position)
            if (previousIndex != nextIndex) {
                layer.setCues(subtitle.getCues(position))
                previousIndex = nextIndex
            }
            val wait = if (player.isPlaying && nextIndex >= 0) {
                val untilNext = subtitle.getEventTime(nextIndex) - position
                (untilNext / (1_000f * player.playbackParameters.speed)).toLong().coerceIn(16L, 100L)
            } else 100L
            delay(wait)
        }
    }
}
