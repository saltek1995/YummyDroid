package me.yummydroid.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.zIndex
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlin.math.ceil
import me.yummydroid.app.data.Anime

internal data class AnimeCardInput(
    val modifier: Modifier,
    val focused: Boolean,
    val expanded: Boolean,
)

internal fun animeCardExpanded(dpadFocused: Boolean, touchHeld: Boolean): Boolean = dpadFocused || touchHeld

@Composable
internal fun rememberAnimeCardInput(enabled: Boolean, onClick: () -> Unit): AnimeCardInput {
    val device = LocalClientInput.current
    val mode = LocalInputModeManager.current.inputMode
    val interaction = if (device.mouse) remember { MutableInteractionSource() } else null
    val hovered = interaction?.collectIsHoveredAsState()?.value == true
    var focused by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    val highlighted = enabled && focused && device.showsFocus(mode)
    val expanded = animeCardExpanded(highlighted, enabled && (hovered || held))
    val hold = Modifier.observeCardHold(device, enabled) { held = it }
    return AnimeCardInput(
        modifier = Modifier.navigationFocusTarget(enabled)
            .then(if (expanded) Modifier.zIndex(8f) else Modifier)
            .onFocusChanged { focused = it.hasFocus }
            .then(hold)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, enabled = enabled, onClick = onClick),
        focused = highlighted,
        expanded = expanded,
    )
}

private fun Modifier.observeCardHold(device: ClientInput, enabled: Boolean, onHeld: (Boolean) -> Unit): Modifier {
    if (!enabled || !device.touchHold) return this
    return pointerInput(Unit) {
        try {
            awaitEachGesture {
                val down = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.pressed }
                    ?: return@awaitEachGesture
                onHeld(true)
                while (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.id == down.id && it.pressed }) {
                    // Observe the press without consuming the surrounding pager or grid gesture.
                }
                onHeld(false)
            }
        } finally {
            onHeld(false)
        }
    }.then(device.bindTouchFocus(Modifier, false))
}

@Composable
internal fun AnimeCard(
    anime: Anime,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    metaText: String? = null,
    posterWidthPx: Int? = null,
    preparing: Boolean = false,
    topEndContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    val input = rememberAnimeCardInput(enabled, onClick)
    AdaptiveAnimeCard(
        anime = anime,
        meta = metaText,
        extra = topEndContent,
        focused = input.focused,
        expanded = input.expanded,
        // Fixed-height cells own their entire hit area. The poster still starts at the top.
        modifier = modifier.then(input.modifier).wrapContentHeight(Alignment.Top),
        posterWidthPx = posterWidthPx,
        preparing = preparing && !input.expanded,
    )
}

// Keep positional width and trailing-lambda calls compatible while their grids move to shared UI.
@Composable
internal fun AnimeCard(
    anime: Anime,
    widthPx: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    extra: (@Composable () -> Unit)? = null,
    metaText: String? = null,
    onClick: () -> Unit,
) = AnimeCard(
    anime = anime, onClick = onClick, modifier = modifier, metaText = metaText,
    posterWidthPx = widthPx, topEndContent = extra, enabled = enabled,
)

// The grid and its prefetcher share a decoded size. Small layout rounding differences
// should not create multiple cache entries for adjacent columns.
internal fun gridPosterWidthPx(itemHeightPx: Float): Int {
    val width = itemHeightPx * AnimeCardPosterAspectRatio
    return (ceil(width / 64f).toInt() * 64).coerceIn(64, 1152)
}
