package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeDetails
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.matchingDisplayVoiceTitle

internal class TitleHistoryActions(
    val anime: AnimeDetails,
    val setWatched: (List<VideoVariant>, Boolean) -> Unit,
)

@Composable
internal fun ClientEpisodeActions(
    host: TitleHistoryActions,
    video: VideoVariant,
    presentation: VideoPickerPresentation,
    onDismiss: () -> Unit,
) {
    val anime = host.anime
    val setWatched = host.setWatched
    val displayed = presentation.displayVideos
    val selectedVoice = presentation.selectedVoiceKey
    val options = remember(video, displayed, selectedVoice) {
        episodeMarkTargets(video, displayed, selectedVoice)
    }
    if (options.isEmpty()) return
    var scope by remember(options) { mutableStateOf(EpisodeMarkScope.Current) }
    var pendingWatch by remember(options) { mutableStateOf<Boolean?>(null) }
    val voice = video.subscriptionVoiceTitle.ifBlank { video.matchingDisplayVoiceTitle }
    val episode = uiText(R.string.ux_history_position, video.shortEpisodeNumberLabel(), voice)
    ShelfDialog(
        maxPanelWidth = 460.dp,
        scrollBody = true,
        paneTitle = episode,
        onDismissRequest = onDismiss,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(episode, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (options.size > 1) {
                    Text(uiText(R.string.episode_mark_scope), style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        options.forEach { (option, videos) ->
                            DialogActionButton(
                                text = option.label(videos.size),
                                onClick = { scope = option },
                                modifier = Modifier.semantics { selected = scope == option },
                                primary = scope == option,
                                compact = true,
                            )
                        }
                    }
                }
                DialogActionButton(
                    uiText(R.string.episode_mark_watched), { pendingWatch = true },
                    Modifier.fillMaxWidth().navigationEntryFocus(true),
                )
                DialogActionButton(
                    uiText(R.string.episode_mark_unwatched), { pendingWatch = false }, Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = null,
    )
    pendingWatch?.let { watched ->
        val videos = options.getValue(scope)
        val action = uiText(if (watched) R.string.episode_mark_watched else R.string.episode_mark_unwatched)
        val target = if (scope == EpisodeMarkScope.Current) episode else "$episode\n${scope.label(videos.size)}"
        val message = uiText(if (watched) R.string.episode_mark_confirm else R.string.episode_reset_confirm)
        ConfirmActionDialog(
            action, "${anime.title}\n$target\n$message", action, { pendingWatch = null },
        ) {
            onDismiss()
            setWatched(videos, watched)
        }
    }
}

@Composable
private fun EpisodeMarkScope.label(size: Int): String = when (this) {
    EpisodeMarkScope.Current -> uiText(R.string.episode_mark_current)
    EpisodeMarkScope.Earlier -> uiText(R.string.episode_mark_earlier, size)
    EpisodeMarkScope.ThroughCurrent -> uiText(R.string.episode_mark_through, size)
    EpisodeMarkScope.All -> uiText(R.string.episode_mark_all, size)
}
