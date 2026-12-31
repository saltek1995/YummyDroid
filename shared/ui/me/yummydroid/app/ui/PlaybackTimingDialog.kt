package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.PLAYBACK_DELAY_SECONDS_RANGE

@Composable
private fun delayLabel(seconds: Int, enabled: Boolean = true): String = when {
    !enabled -> uiText(R.string.ui_off)
    seconds == 0 -> uiText(R.string.playback_timing_immediately)
    else -> uiText(R.string.playback_timing_seconds, seconds)
}

@Composable
internal fun AppSettings.playbackTimingSummary(): String = uiText(
    R.string.playback_timing_summary,
    delayLabel(skipCountdownSeconds, skipOpeningsAndEndings),
    delayLabel(nextEpisodeDelaySeconds, autoplayNextEpisode),
)

@Composable
internal fun PlaybackTimingDialog(
    settings: AppSettings,
    onApply: (AppSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableStateOf(settings) }
    ShelfDialog(
        maxPanelWidth = 480.dp,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.playback_timing),
        text = {
            Column(Modifier.fillMaxWidth().dialogVerticalScroll(rememberScrollState())) {
                SettingsSwitchRow(
                    title = uiText(R.string.ui_skip_op_ed),
                    checked = draft.skipOpeningsAndEndings,
                    onCheckedChange = { draft = draft.copy(skipOpeningsAndEndings = it) },
                )
                if (draft.skipOpeningsAndEndings) {
                    PlaybackDelaySlider(uiText(R.string.playback_timing_skip), draft.skipCountdownSeconds) {
                        draft = draft.copy(skipCountdownSeconds = it)
                    }
                }
                SettingsSwitchRow(
                    title = uiText(R.string.ui_autoplay_next_episode),
                    checked = draft.autoplayNextEpisode,
                    onCheckedChange = { draft = draft.copy(autoplayNextEpisode = it) },
                )
                if (draft.autoplayNextEpisode) {
                    PlaybackDelaySlider(uiText(R.string.playback_timing_next), draft.nextEpisodeDelaySeconds) {
                        draft = draft.copy(nextEpisodeDelaySeconds = it)
                    }
                }
                SettingsSwitchRow(
                    title = uiText(R.string.playback_timing_markers),
                    checked = draft.showSkipTimelineMarkers,
                    onCheckedChange = { draft = draft.copy(showSkipTimelineMarkers = it) },
                )
            }
        },
        confirmButton = {
            val cancel = remember { FocusRequester() }
            var wrapped by remember { mutableStateOf(false) }
            DialogActionGroup {
                DialogActionButton(text = uiText(R.string.ui_reset), onClick = { draft = AppSettings() })
                DialogActionButton(text = uiText(R.string.ui_cancel), onClick = onDismiss, modifier = Modifier.focusRequester(cancel))
                // A centred primary under two equally wide buttons has no unique
                // neighbour above it. Up must return to Cancel, never to Reset.
                val apply = Modifier.onPlaced { wrapped = it.positionInParent().y >= it.size.height / 2f }
                    .navigationKeyPolicy { event ->
                        wrapped && event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp &&
                            event.unmodified() && cancel.requestFocusSafely()
                    }
                DialogActionButton(text = uiText(R.string.ui_apply), modifier = apply, primary = true, onClick = {
                    onApply(settings.copy(
                        skipOpeningsAndEndings = draft.skipOpeningsAndEndings,
                        skipCountdownSeconds = draft.skipCountdownSeconds,
                        autoplayNextEpisode = draft.autoplayNextEpisode,
                        nextEpisodeDelaySeconds = draft.nextEpisodeDelaySeconds,
                        showSkipTimelineMarkers = draft.showSkipTimelineMarkers,
                    ))
                })
            }
        },
    )
}

@Composable
private fun PlaybackDelaySlider(title: String, seconds: Int, onChange: (Int) -> Unit) {
    val label = delayLabel(seconds)
    SettingsSliderRow(
        title = title,
        value = seconds,
        valueRange = PLAYBACK_DELAY_SECONDS_RANGE,
        valueText = { label },
        onValueChange = onChange,
    )
}
