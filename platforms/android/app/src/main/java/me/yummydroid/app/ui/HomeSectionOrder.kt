package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import me.yummydroid.app.data.AppSettings

@Composable
internal fun HomeSectionOrderDialog(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    val binding = settings.clientSettings(onSettingsChange).home
    binding.homeEditor().dialog(binding.homeTitle(), onDismiss)
}

@Composable
internal fun DetailsSectionOrderDialog(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    val binding = settings.clientSettings(onSettingsChange).details
    binding.detailsEditor().dialog(binding.detailsTitle(), onDismiss)
}
