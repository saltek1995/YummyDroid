package me.yummydroid.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import me.yummydroid.app.ui.showsKeyboardFocus
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.LocalClientInput
import me.yummydroid.app.ui.isLightAppearance
import me.yummydroid.app.ui.theme.YummyColors

internal class ControlFocus(val modifier: Modifier, val visible: Boolean)

// A row can opt in to reveal its label along with the focused action.
// Only the active control requests relocation, even after reordering.
internal val LocalFocusRow = compositionLocalOf<BringIntoViewRequester?> { null }

@Composable
internal fun rememberControlFocus(enabled: Boolean, includeChildren: Boolean = false): ControlFocus {
    val device = LocalClientInput.current
    val row = LocalFocusRow.current
    val relocation = row ?: remember { BringIntoViewRequester() }
    var focused by remember(enabled) { mutableStateOf(false) }
    val visible = enabled && focused && showsKeyboardFocus()
    if (visible) key(relocation) {
        device.relocateFocus {
            withFrameNanos { }
            relocation.bringIntoView()
        }
    }
    val modifier = device.bindTouchFocus(Modifier, enabled)
        .then(if (row == null) Modifier.bringIntoViewRequester(relocation) else Modifier)
        .onFocusChanged { focused = if (includeChildren) it.hasFocus else it.isFocused }
    return ControlFocus(modifier, visible)
}

internal fun Modifier.focusRing(
    shape: Shape, enabled: Boolean = true, color: Color? = null,
): Modifier = composed {
    val focus = rememberControlFocus(enabled)
    val visible = focus.visible
    val ring = this.then(focus.modifier)
        .clip(shape)
        .then(if (visible) Modifier.border(2.dp, color ?: MaterialTheme.colorScheme.primary, shape) else Modifier)
    if (isLightAppearance()) return@composed ring
    val progress = remember { Animatable(0f) }
    LaunchedEffect(visible) {
        if (visible || progress.value != 0f) {
            progress.animateTo(if (visible) 1f else 0f, tween(90, easing = FastOutSlowInEasing))
        }
    }
    ring.drawWithContent {
        drawContent()
        if (progress.value > 0f) drawRect(YummyColors.focusOverlay.copy(alpha = 0.22f * progress.value))
    }
}

internal fun Modifier.dpadClickable(shape: Shape, onClick: () -> Unit): Modifier =
    dpadClickable(shape, true, onClick)

internal fun Modifier.dpadClickable(shape: Shape, enabled: Boolean, onClick: () -> Unit): Modifier =
    if (enabled) focusRing(shape).clickable(onClick = onClick) else clip(shape)
