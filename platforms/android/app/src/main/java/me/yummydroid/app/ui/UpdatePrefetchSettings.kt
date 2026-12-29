package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.updatePrefetchPreference

@Composable
internal fun rememberUpdatePrefetch(): SettingsToggle {
    val context = LocalContext.current
    val preference = remember(context) { context.updatePrefetchPreference() }
    var checked by remember(preference) { mutableStateOf(preference.enabled) }
    return SettingsToggle(checked) {
        preference.enabled = it
        checked = preference.enabled
    }
}
