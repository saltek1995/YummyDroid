package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun ClearDataDialog(
    title: String,
    onClearAppContentCache: () -> Unit,
    onDismiss: () -> Unit,
) {
    ConfirmSettingsClear(
        title, uiText(R.string.ui_downloaded_episodes_cached_anime_cards_and_local_playback_progress_wil),
        action = uiText(R.string.preview_delete_data), primary = false, onDismiss = onDismiss,
    ) {
        onDismiss()
        onClearAppContentCache()
    }
}

@Composable
internal fun ClearHistoryDialog(title: String, onClear: () -> Unit, onDismiss: () -> Unit) {
    ConfirmSettingsClear(
        title, uiText(R.string.settings_confirm_clear_history),
        action = uiText(R.string.ui_clear), primary = true, onDismiss = onDismiss,
    ) {
        onClear()
        onDismiss()
    }
}

@Composable
private fun ConfirmSettingsClear(
    title: String, message: String, action: String, primary: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit,
) {
    val cancel = remember { FocusRequester() }
    ShelfDialog(
        maxPanelWidth = 440.dp,
        scrollBody = true,
        messageReturnFocus = cancel,
        onDismissRequest = onDismiss,
        paneTitle = title,
        text = { Text(message) },
        confirmButton = {
            DialogActionButton(uiText(R.string.ui_cancel), onDismiss, Modifier.focusRequester(cancel).navigationEntryFocus(true))
            DialogActionButton(action, onConfirm, primary = primary)
        },
    )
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
    ShelfDialog(
        maxPanelWidth = 520.dp,
        onDismissRequest = { if (!saving) onDismiss() },
        paneTitle = title,
        scrollBody = true,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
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
            }
        },
        confirmButton = {
            DialogActionButton(uiText(R.string.ui_done), onDismiss, primary = true, enabled = !saving)
        },
    )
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
    val close = remember { FocusRequester() }
    ShelfDialog(
        maxPanelWidth = 480.dp,
        onDismissRequest = { if (!clearing) onDismiss() },
        paneTitle = title,
        scrollBody = true,
        messageReturnFocus = close,
        text = {
            ImageCacheStatus(size, cleared, failed)
        },
        confirmButton = {
            DialogActionButton(
                uiText(if (cleared) R.string.ui_done else R.string.ui_cancel), onDismiss,
                Modifier.focusRequester(close).navigationEntryFocus(!clearing, key = cleared),
                primary = cleared, enabled = !clearing,
            )
            if (!cleared) DialogActionButton(
                uiText(R.string.ui_clear_cache), ::clear, primary = true, loading = clearing, enabled = size != null,
            )
        },
    )
}

@Composable
private fun ImageCacheStatus(size: Result<String>?, cleared: Boolean, failed: Boolean) {
    if (cleared) {
        Text(uiText(R.string.settings_cache_cleared))
    } else Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        Text(
            when {
                size == null -> uiText(R.string.settings_cache_computing)
                size.isFailure -> uiText(R.string.settings_cache_size_failed)
                else -> uiText(R.string.settings_cache_size, size.getOrThrow())
            },
        )
        SettingsHint(uiText(R.string.settings_cache_clear_hint))
        if (failed) ProfileError(uiText(R.string.settings_cache_clear_failed))
    }
}
