package me.yummydroid.app.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.yummydroid.app.R

@Composable
internal fun ClearDataDialog(
    title: String,
    onClearAppContentCache: () -> Unit,
    onDismiss: () -> Unit,
) {
    ShelfDialog(
        maxPanelWidth = 440.dp,
        scrollBody = true,
        onDismissRequest = onDismiss,
        paneTitle = title,
        text = {
            Text(uiText(R.string.ui_downloaded_episodes_cached_anime_cards_and_local_playback_progress_wil))
        },
        confirmButton = {
            DialogActionRow {
                DialogActionButton(text = uiText(R.string.ui_cancel), onClick = onDismiss)
                DialogActionButton(
                    text = uiText(R.string.preview_delete_data),
                    primary = false,
                    onClick = {
                        onDismiss()
                        onClearAppContentCache()
                    },
                )
            }
        },
    )
}

@Composable
internal fun ClearHistoryDialog(title: String, onClear: () -> Unit, onDismiss: () -> Unit) {
    ShelfDialog(title, onDismiss) {
        Text(uiText(R.string.settings_confirm_clear_history))
        DialogActionRow {
            DialogActionButton(uiText(R.string.ui_cancel), onDismiss, modifier = Modifier.navigationEntryFocus(true))
            DialogActionButton(uiText(R.string.ui_clear), { onClear(); onDismiss() }, primary = true)
        }
    }
}

@Composable
internal fun HistorySettings(title: String, site: SettingsMenu.SiteHistory, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun save(action: suspend () -> Unit) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                saving = false
            }
        }
    }
    ShelfDialog(title, { if (!saving) onDismiss() }, modifier = Modifier.verticalScroll(rememberScrollState()),
        maxPanelWidth = 520.dp) {
        SettingsSwitchRow(uiText(R.string.settings_receive_history), site.receive, !saving,
            uiText(R.string.settings_receive_history_hint)) { next ->
            save { site.changeReceive(next) }
        }
        SettingsSwitchRow(uiText(R.string.settings_send_progress), site.send, site.receive && !saving,
            if (site.receive) uiText(R.string.settings_send_progress_hint)
            else uiText(R.string.settings_enable_history_first)) { next ->
            save { site.changeSend(next) }
        }
        if (failed) ProfileError(uiText(R.string.settings_save_failed))
        DialogActionRow { DialogActionButton(uiText(R.string.ui_done), onDismiss, primary = true, enabled = !saving) }
    }
}

@Composable
internal fun ImageCacheSettings(title: String, cache: SettingsMenu.ImageCache, onDismiss: () -> Unit) {
    var size by remember { mutableStateOf<Result<String>?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var cleared by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        size = try {
            Result.success(cache.size())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    fun clear() {
        if (clearing) return
        clearing = true
        failed = false
        scope.launch {
            try {
                cache.clear()
                cleared = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                clearing = false
            }
        }
    }
    ShelfDialog(title, { if (!clearing) onDismiss() }, modifier = Modifier.verticalScroll(rememberScrollState()),
        maxPanelWidth = 480.dp) {
        if (cleared) {
            Text(uiText(R.string.settings_cache_cleared))
            DialogActionRow { DialogActionButton(uiText(R.string.ui_done), onDismiss, primary = true) }
        } else {
            val current = size
            Text(
                when {
                    current == null -> uiText(R.string.settings_cache_computing)
                    current.isFailure -> uiText(R.string.settings_cache_size_failed)
                    else -> uiText(R.string.settings_cache_size, current.getOrThrow())
                },
            )
            SettingsHint(uiText(R.string.settings_cache_clear_hint))
            if (failed) ProfileError(uiText(R.string.settings_cache_clear_failed))
            DialogActionRow {
                DialogActionButton(uiText(R.string.ui_cancel), onDismiss, enabled = !clearing, modifier = Modifier.navigationEntryFocus(true))
                DialogActionButton(uiText(R.string.ui_clear_cache), ::clear, primary = true, loading = clearing, enabled = size != null)
            }
        }
    }
}
