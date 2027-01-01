package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Replay
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance
import me.yummydroid.app.R

internal class PlayerTool(
    val label: String,
    val icon: ImageVector,
    val value: String = label,
    val compactText: Boolean = false,
    val custom: (@Composable (Modifier) -> Unit)? = null,
    val menu: PlaybackMenu? = null,
    val invoke: () -> Unit,
)

internal data class PlayerBarLayout(
    val slot: Dp,
    val stepIcons: Boolean,
    val inline: Int,
    val overflow: Boolean,
    val transportStart: Dp,
)

/** Move the transport only as far as necessary to expose the available actions. */
internal fun playerBarLayout(width: Dp, count: Int, buttonSize: Dp = 48.dp): PlayerBarLayout {
    val steps = width >= 280.dp
    val slots = if (steps) 5 else 3
    val gap = 8.dp
    val slot = minOf(buttonSize, (width - gap).coerceAtLeast(0.dp) / (slots + 1))
    val free = (width - slot * slots).coerceAtLeast(0.dp)
    val capacity = if (slot > 0.dp) ((free - gap) / slot).toInt().coerceAtLeast(1) else 1
    val more = count > capacity
    val used = minOf(count, capacity)
    val centered = free / 2
    val start = if (used == 0) centered else minOf(centered, free - slot * used - gap)
    return PlayerBarLayout(slot, steps, if (more) capacity - 1 else count, more, start.coerceAtLeast(0.dp))
}

@Composable
internal fun PlaybackIcon(
    icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    repeatOnHold: Boolean = false,
    glyph: (@Composable (ImageVector) -> Unit)? = null,
    onClick: () -> Unit,
) {
    var hasFocus by remember { mutableStateOf(false) }
    val focused = hasFocus && showsKeyboardFocus()
    val input = if (repeatOnHold && enabled && LocalWindowInfo.current.isWindowFocused) {
        remember { MutableInteractionSource() }
    } else null
    val click = rememberPlaybackClick(input, onClick)
    ActionHint(label) {
        IconButton(
            onClick = click,
            enabled = enabled, interactionSource = input,
            modifier = modifier.navigationFocusTarget(enabled = enabled).onFocusChanged { hasFocus = it.isFocused },
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = if (focused) MaterialTheme.colorScheme.primary else Color.Transparent,
                contentColor = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White,
                disabledContentColor = Color.White.copy(alpha = .35f),
            ),
        ) {
            if (glyph == null) Icon(icon, label, Modifier.size(26.dp))
            else Box(Modifier.clearAndSetSemantics { contentDescription = label }) { glyph(icon) }
        }
    }
}

@Composable
private fun rememberPlaybackClick(input: MutableInteractionSource?, onClick: () -> Unit): () -> Unit {
    var repeated by remember(input) { mutableStateOf(false) }
    if (input != null) {
        val click by rememberUpdatedState(onClick)
        val timeout = LocalViewConfiguration.current.longPressTimeoutMillis
        LaunchedEffect(input, timeout) {
            // IconButton emits the same press cycle for touch, mouse, Enter and the remote.
            input.interactions.filterIsInstance<PressInteraction>().collectLatest { event ->
                // Release stops the loop, but its normal click still needs to be suppressed.
                if (event is PressInteraction.Release) return@collectLatest
                repeated = false
                if (event is PressInteraction.Press) {
                    delay(timeout)
                    repeated = true
                    while (repeated) {
                        click()
                        delay(200)
                    }
                }
            }
        }
    }
    return { if (repeated) repeated = false else onClick() }
}

@Composable
internal fun SeekButton(seconds: Int, enabled: Boolean, modifier: Modifier, controls: PlayerRemote) {
    PlaybackIcon(
        Icons.Default.Replay, uiText(R.string.player_seek_seconds, seconds), modifier = modifier, enabled = enabled,
        repeatOnHold = true,
        glyph = {
            Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                Icon(it, null,
                    Modifier.fillMaxSize().scale(if (seconds > 0) -1f else 1f, 1f))
                val size = with(LocalDensity.current) { 10.dp.toSp() }
                Text(kotlin.math.abs(seconds).toString(), Modifier.offset(y = 1.dp),
                    fontWeight = FontWeight.Bold, fontSize = size, lineHeight = size, maxLines = 1)
            }
        },
    ) { controls.seekBy(seconds * 1_000L) }
}

@Composable
internal fun InlineTool(tool: PlayerTool, size: Dp, modifier: Modifier) {
    val button = modifier.size(size).semantics {
        if (tool.value != tool.label) stateDescription = tool.value
    }
    when {
        tool.custom != null -> ActionHint(tool.label) { tool.custom.invoke(button) }
        tool.compactText -> {
            var hasFocus by remember { mutableStateOf(false) }
            val focused = hasFocus && showsKeyboardFocus()
            ActionHint(tool.label) {
                IconButton(
                    onClick = tool.invoke,
                    modifier = button.navigationFocusTarget().onFocusChanged { hasFocus = it.isFocused }
                        .semantics { contentDescription = tool.label },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = if (focused) MaterialTheme.colorScheme.primary else Color.Transparent,
                        contentColor = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White,
                    ),
                ) {
                    Text(tool.value, fontWeight = FontWeight.Bold, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        else -> PlaybackIcon(tool.icon, tool.label, modifier = button, onClick = tool.invoke)
    }
}

@Composable
internal fun PlayerMore(tools: List<PlayerTool>, size: Dp, expanded: Boolean, show: (Boolean) -> Unit, modifier: Modifier) {
    val opener = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    val anchor = if (LocalClientInput.current.mouse) remember { ShelfPopupAnchor() } else null
    val label = uiText(R.string.player_more)
    val dismiss: () -> Unit = {
        show(false)
        opener.requestFocusSafely()
    }
    Box {
        PlaybackIcon(Icons.Default.MoreHoriz, label,
            modifier = modifier.size(size).focusRequester(opener).popupAnchor(anchor)) { show(true) }
        val entries: @Composable ColumnScope.() -> Unit = {
            tools.forEachIndexed { index, tool ->
                key(tool.label) {
                    PlayerMoreEntry(tool, if (index == 0) first else null, dismiss)
                }
            }
            LaunchedEffect(Unit) { withFrameNanos { }; first.requestFocusSafely() }
        }
        if (anchor == null) {
            DropdownMenu(
                modifier = Modifier.observeNavigationInput(),
                expanded = expanded, onDismissRequest = dismiss,
                shape = RoundedCornerShape(16.dp), containerColor = MaterialTheme.colorScheme.surface,
                content = entries,
            )
        } else if (expanded) {
            CompositionLocalProvider(LocalShelfPopupAnchor provides anchor) {
                ShelfDialog(label, dismiss, Modifier.navigationVerticalScroll(rememberScrollState()),
                    maxPanelWidth = 224.dp, content = entries)
            }
        }
    }
}

@Composable
private fun PlayerMoreEntry(tool: PlayerTool, first: FocusRequester?, dismiss: () -> Unit) {
    var hasFocus by remember { mutableStateOf(false) }
    val focused = hasFocus && showsKeyboardFocus()
    val row = Modifier.padding(horizontal = 6.dp)
        .then(if (first != null) Modifier.focusRequester(first) else Modifier)
        .onFocusChanged { hasFocus = it.hasFocus }
        .background(if (focused) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(12.dp))
    val text = if (tool.compactText) "${tool.label} · ${tool.value}" else tool.label
    DropdownMenuItem(
        text = { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface) },
        trailingIcon = tool.custom?.let { render -> { render(Modifier.size(48.dp)) } },
        onClick = {
            // A native action needs its attached button to present the system dialog.
            if (tool.custom == null) dismiss()
            tool.invoke()
        },
        modifier = row.semantics { contentDescription = tool.label },
    )
}
