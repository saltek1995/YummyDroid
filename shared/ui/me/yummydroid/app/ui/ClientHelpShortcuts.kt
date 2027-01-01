package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

private val ClientShortcutHeight = 36.dp

@Composable
internal fun ClientKeyboardGuide(
    scroll: LazyListState,
    seekSeconds: Int,
    overview: @Composable () -> Unit,
    footer: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { ClientShortcutHeight.toPx() }
    var reading by remember { mutableStateOf(false) }
    // Let the links use arrows for focus. Page keys go through the dialog's scroll binding.
    val navigation = Modifier.navigationEntryFocus(true).onFocusChanged { reading = it.isFocused }
        .onPreviewKeyEvent {
            if (!reading) return@onPreviewKeyEvent false
            val distance = it.guideScrollDistance(step) ?: return@onPreviewKeyEvent false
            if (distance > 0 && !scroll.canScrollForward) return@onPreviewKeyEvent false
            scope.launch { scroll.scrollBy(distance) }
            true
        }.focusable()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val sideBySide = maxWidth >= 640.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        ReadingScroll(scroll, navigation, article = false) {
            item { overview() }
            if (sideBySide) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                        NavigationControls(Modifier.weight(1f))
                        PlayerControls(Modifier.weight(1f), seekSeconds)
                    }
                }
            } else {
                item { NavigationControls(Modifier.fillMaxWidth()) }
                item { PlayerControls(Modifier.fillMaxWidth(), seekSeconds) }
            }
            item { footer() }
        }
    }
}

private fun KeyEvent.guideScrollDistance(step: Float): Float? {
    if (type != KeyEventType.KeyDown || isAltPressed || isCtrlPressed || isMetaPressed || isShiftPressed) return null
    return when (key) {
        Key.DirectionDown -> step
        Key.DirectionUp -> -step
        else -> null
    }
}

@Composable
private fun NavigationControls(modifier: Modifier) {
    Column(modifier) {
        ControlsHeading(Icons.Default.Keyboard, uiText(R.string.controls_navigation))
        Shortcut(uiText(R.string.controls_move_focus), "← ↑ ↓ →")
        Shortcut(uiText(R.string.controls_next), "Tab")
        Shortcut(uiText(R.string.controls_previous), "Shift + Tab")
        Shortcut(uiText(R.string.controls_select), "Enter")
        Shortcut(uiText(R.string.ui_back), "Esc", uiText(R.string.controls_secondary_click))
        Shortcut(uiText(R.string.ui_search), "Ctrl + F")
        Shortcut(uiText(R.string.ui_refresh), "F5")
        Shortcut(uiText(R.string.controls_episode_pages), "PgUp", "PgDn")
    }
}

@Composable
private fun PlayerControls(modifier: Modifier, seekSeconds: Int) {
    Column(modifier) {
        ControlsHeading(Icons.Default.PlayCircleOutline, uiText(R.string.ui_settings_player))
        Shortcut(uiText(R.string.controls_pause_resume), uiText(R.string.controls_space), "K")
        Shortcut(uiText(R.string.controls_seek, seekSeconds), "←", "→")
        Shortcut(uiText(R.string.controls_volume), "↓", "↑")
        Shortcut(uiText(R.string.controls_mute), "M")
        Shortcut(uiText(R.string.controls_change_episode), "PgUp", "PgDn")
        Shortcut(uiText(R.string.settings_playback_speed), "S")
        Shortcut(uiText(R.string.ui_subtitles), "C")
        Shortcut(uiText(R.string.controls_fullscreen), "F", "F11")
    }
}

@Composable
private fun ControlsHeading(icon: ImageVector, title: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.padding(vertical = YummySpacing.sm).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = colors.primary)
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.primary)
    }
    HorizontalDivider(Modifier.padding(bottom = YummySpacing.xs), color = colors.onSurface.copy(alpha = 0.1f))
}

@Composable
private fun Shortcut(action: String, key: String, other: String? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ClientShortcutHeight).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(action, Modifier.weight(1f).padding(end = YummySpacing.sm), style = MaterialTheme.typography.bodyMedium)
        Keycap(key)
        if (other != null) {
            Text("/", Modifier.padding(horizontal = YummySpacing.xs), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Keycap(other)
        }
    }
}

@Composable
private fun Keycap(key: String) {
    val ink = MaterialTheme.colorScheme.onSurface
    Box(
        Modifier.defaultMinSize(minWidth = 28.dp, minHeight = 24.dp)
            .background(ink.copy(alpha = 0.06f), YummyRadii.smallShape)
            .border(1.dp, ink.copy(alpha = 0.12f), YummyRadii.smallShape)
            .padding(horizontal = YummySpacing.sm, vertical = YummySpacing.xxs),
        contentAlignment = Alignment.Center,
    ) {
        Text(key, style = MaterialTheme.typography.labelMedium, color = ink)
    }
}
