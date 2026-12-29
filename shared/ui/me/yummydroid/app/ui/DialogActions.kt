package me.yummydroid.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.components.rememberControlFocus
import me.yummydroid.app.ui.theme.YummyColors
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.disabledActionText

@Composable
internal fun confirmationWidth(minimum: Dp, vararg labels: String): Dp {
    val measure = rememberTextMeasurer()
    val style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
    return with(LocalDensity.current) {
        val commands = labels.sumOf { label ->
            val text = measure.measure(label, style, softWrap = false, maxLines = 1).size.width
            maxOf(YummySizes.actionSize.roundToPx(), text + YummySpacing.md.roundToPx() * 2)
        }
        val gaps = YummySpacing.sm.roundToPx() * (labels.size - 1).coerceAtLeast(0)
        maxOf(minimum, (commands + gaps + YummySpacing.lg.roundToPx() * 2).toDp())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DialogActionRow(
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        content = content,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DialogActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    loading: Boolean = false,
    compact: Boolean = false,
    badgeText: String? = null,
) {
    ShelfActionSurface(
        modifier = modifier.defaultMinSize(minWidth = YummySizes.actionSize, minHeight = YummySizes.actionSize),
        primary = primary,
        enabled = enabled,
        loading = loading,
        onClick = onClick,
    ) { availability, focusVisible ->
        DialogActionButtonContent(
            text = text,
            loading = loading,
            compact = compact,
            buttonEnabled = availability.actionable,
            lightBackground = focusVisible || primary && enabled,
            badgeText = badgeText,
        )
    }
}

@Composable
internal fun CenteredListAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    // Grids measure full-span items at the exact width of the row. Keep that
    // constraint on the container, not the action's hit target or focus ring.
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        DialogActionButton(text, onClick, modifier, enabled = enabled, loading = loading)
    }
}

@Composable
internal fun DialogActionIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    ActionHint(label) {
        ShelfActionSurface(
            modifier = modifier.size(YummySizes.actionSize).semantics {
                role = Role.Button
                contentDescription = label
                if (!enabled) disabled()
            },
            primary = primary,
            enabled = enabled,
            loading = false,
            onClick = onClick,
        ) { _, _ ->
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(26.dp))
            }
        }
    }
}

@Composable
internal fun ShelfActionSurface(
    modifier: Modifier,
    primary: Boolean,
    enabled: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
    content: @Composable (DialogActionAvailability, Boolean) -> Unit,
) {
    val shape = YummyRadii.actionShape
    val availability = resolveDialogActionAvailability(enabled = enabled, loading = loading)
    val interaction = rememberDialogActionInteraction(
        focusable = availability.focusable,
        actionable = availability.actionable,
        shape = shape,
        onClick = onClick,
    )
    val colors = MaterialTheme.colorScheme
    val focused = interaction.focusVisible
    // A selected vote or filter must remain distinguishable while it owns keyboard focus.
    val base = when {
        primary && enabled -> colors.primary
        focused -> colors.onSurface
        else -> colors.secondaryContainer
    }
    val foreground = if (focused || primary && enabled) colors.onPrimary else colors.onSurface
    Surface(
        modifier = modifier.then(interaction.modifier),
        shape = shape,
        color = lerp(base, foreground, interaction.highlight),
        contentColor = when {
            focused || primary && enabled -> colors.onPrimary
            enabled -> colors.onSurface
            else -> disabledActionText(0.45f)
        },
        border = if (focused) BorderStroke(3.dp, if (primary && enabled) colors.onSurface else colors.primary) else null,
    ) {
        content(availability, focused)
    }
}

private data class DialogActionInteraction(
    val modifier: Modifier,
    val focusVisible: Boolean,
    val highlight: Float,
)

internal data class DialogActionAvailability(
    val focusable: Boolean,
    val actionable: Boolean,
)

internal fun resolveDialogActionAvailability(
    enabled: Boolean,
    loading: Boolean,
): DialogActionAvailability = DialogActionAvailability(
    focusable = enabled,
    actionable = enabled && !loading,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun rememberDialogActionInteraction(
    focusable: Boolean,
    actionable: Boolean,
    shape: Shape,
    onClick: () -> Unit,
): DialogActionInteraction {
    val focus = rememberControlFocus(focusable, includeChildren = true)
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val pressed by interactionSource.collectIsPressedAsState()
    val interactionModifier = when {
        focusable -> focus.modifier
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = { if (actionable) onClick() },
            )
            .semantics {
                if (!actionable) disabled()
            }
        else -> Modifier.clip(shape).semantics(mergeDescendants = true) {
            role = Role.Button
            disabled()
        }
    }
    val highlight = when {
        !actionable -> 0f
        pressed -> if (isLightAppearance()) 0.14f else 0.18f
        hovered -> 0.09f
        else -> 0f
    }
    return DialogActionInteraction(interactionModifier, focus.visible, highlight)
}

@Composable
private fun DialogActionButtonContent(
    text: String,
    loading: Boolean,
    compact: Boolean,
    buttonEnabled: Boolean,
    lightBackground: Boolean,
    badgeText: String?,
) {
    val contentPadding = if (compact) {
        PaddingValues(horizontal = 6.dp, vertical = YummySpacing.xs)
    } else {
        PaddingValues(horizontal = YummySpacing.md, vertical = YummySpacing.sm)
    }
    Box(
        modifier = Modifier.defaultMinSize(minHeight = YummySizes.dialogButtonHeight),
        contentAlignment = Alignment.Center,
    ) {
        // Retain the label's width and semantics while the spinner replaces it.
        Box(Modifier.padding(contentPadding).drawWithContent { if (!loading) drawContent() }) {
            DialogActionLabel(text = text, compact = compact)
        }
        if (loading) {
            val colors = MaterialTheme.colorScheme
            LoadingIndicator(color = if (lightBackground) colors.onPrimary else colors.primary)
        }
        if (buttonEnabled && badgeText != null) DialogActionBadge(badgeText)
    }
}

@Composable
private fun DialogActionLabel(text: String, compact: Boolean) {
    Text(
        text = text,
        style = if (compact) {
            MaterialTheme.typography.labelLarge
        } else {
            MaterialTheme.typography.titleSmall
        },
        fontWeight = FontWeight.SemiBold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun BoxScope.DialogActionBadge(text: String) {
    Surface(
        color = if (isLightAppearance()) MaterialTheme.colorScheme.secondary else YummyColors.offline,
        contentColor = MaterialTheme.colorScheme.onSecondary,
        shape = RoundedCornerShape(50),
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = 2.dp, end = 2.dp)
            .widthIn(min = 16.dp)
            .height(16.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 3.dp),
        )
    }
}
