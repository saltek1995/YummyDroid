package me.yummydroid.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.yummydroid.app.MIN_WATCHED_TIME_PERCENT
import me.yummydroid.app.R
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.WATCHED_THRESHOLD_PERCENT_RANGE
import me.yummydroid.app.data.WatchedPolicy.RemainingTime
import me.yummydroid.app.formatPlaybackTime
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun WatchedPolicySettings(settings: AppSettings, onSettingsChange: (AppSettings) -> Unit) {
    SettingsSwitchRow(
        title = uiText(R.string.episode_watched_by_time),
        checked = settings.watchedByRemainingTime,
        onCheckedChange = { onSettingsChange(settings.copy(watchedByRemainingTime = it)) },
    )
    if (!settings.watchedByRemainingTime) {
        SettingsSliderRow(
            title = uiText(R.string.episode_watched_threshold),
            value = settings.watchedThresholdPercent,
            valueRange = WATCHED_THRESHOLD_PERCENT_RANGE,
            valueText = { "$it%" },
            onValueChange = { onSettingsChange(settings.copy(watchedThresholdPercent = it)) },
        )
        return
    }

    Text(
        text = uiText(R.string.episode_watched_time_hint, MIN_WATCHED_TIME_PERCENT),
        modifier = Modifier.padding(horizontal = YummySpacing.md),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val time = settings.watchedRemainingTime
    fun update(value: RemainingTime) = onSettingsChange(settings.copy(watchedRemainingTime = value))
    RemainingTimeSlider(uiText(R.string.episode_watched_short), time.shortSeconds, RemainingTime.SHORT_RANGE) {
        update(time.copy(shortSeconds = it))
    }
    RemainingTimeSlider(uiText(R.string.episode_watched_regular), time.regularSeconds, RemainingTime.REGULAR_RANGE) {
        update(time.copy(regularSeconds = it))
    }
    RemainingTimeSlider(uiText(R.string.episode_watched_feature), time.featureSeconds, RemainingTime.FEATURE_RANGE) {
        update(time.copy(featureSeconds = it))
    }
}

@Composable
private fun RemainingTimeSlider(title: String, seconds: Int, range: IntRange, onChange: (Int) -> Unit) {
    SettingsSliderRow(
        title = title,
        value = seconds,
        valueRange = range,
        valueStep = RemainingTime.STEP_SECONDS,
        valueText = { formatPlaybackTime(it * 1_000L) },
        onValueChange = onChange,
    )
}
