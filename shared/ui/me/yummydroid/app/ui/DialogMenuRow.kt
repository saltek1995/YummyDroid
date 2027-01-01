package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.disabledActionText
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

@Composable
internal fun DialogContentRow(
    modifier: Modifier,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = YummyRadii.actionShape
    Surface(
        modifier = modifier.fillMaxWidth().dpadClickable(shape, onClick),
        shape = shape,
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Row),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = YummySizes.actionSize).padding(YummySpacing.md),
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@Composable
internal fun DialogMenuRow(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    badge: String? = null,
    subtitle: String? = null,
    preferred: Boolean = false,
    enabled: Boolean = true,
    loading: Boolean = false,
    checked: Boolean = false,
    subtitleMaxLines: Int = 2,
    iconTint: Color? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val availability = resolveDialogActionAvailability(enabled, loading)
    val colors = dialogMenuColors(availability.actionable, iconTint)
    val tight = LocalCompactProfileMenu.current
    val target = modifier.dialogMenuButton(availability, preferred, onClick)
        .padding(horizontal = if (tight) YummySpacing.xs else YummySpacing.sm, vertical = YummySpacing.sm)
    if (LocalStackedProfileAction.current && badge == null && trailing == null) {
        StackedDialogMenuRow(target, colors, icon, label, subtitle, loading, checked)
        return
    }
    Row(
        modifier = target,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (tight) YummySpacing.xs else YummySpacing.md),
    ) {
        Icon(icon, null, Modifier.size(21.dp), tint = colors.icon)
        DialogMenuLabels(label, subtitle, subtitleMaxLines, colors, tight, badge != null)
        DialogMenuTrailing(loading, checked, trailing, badge)
    }
}

private data class DialogMenuColors(val label: Color, val secondary: Color, val icon: Color)

@Composable
private fun dialogMenuColors(actionable: Boolean, iconTint: Color?): DialogMenuColors {
    val colors = MaterialTheme.colorScheme
    val secondary = if (actionable) colors.onSurfaceVariant else disabledActionText(0.48f)
    val tint = iconTint?.let { if (actionable) it else it.copy(alpha = 0.48f) } ?: secondary
    return DialogMenuColors(if (actionable) colors.onSurface else secondary, secondary, tint)
}

private fun Modifier.dialogMenuButton(
    availability: DialogActionAvailability,
    preferred: Boolean,
    onClick: () -> Unit,
): Modifier = fillMaxWidth().heightIn(min = YummySizes.actionSize)
    .then(if (preferred && availability.focusable) Modifier.navigationEntryFocus(true) else Modifier)
    .dpadClickable(YummyRadii.actionShape, availability.focusable) {
        if (availability.actionable) onClick()
    }
    .semantics(mergeDescendants = true) {
        role = Role.Button
        if (!availability.actionable) disabled()
    }

@Composable
private fun StackedDialogMenuRow(
    modifier: Modifier,
    colors: DialogMenuColors,
    icon: ImageVector,
    label: String,
    subtitle: String?,
    loading: Boolean,
    checked: Boolean,
) {
    Column(
        modifier, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(YummySpacing.xs, Alignment.CenterVertically),
    ) {
        if (loading) LoadingIndicator(Modifier.size(20.dp))
        else Icon(if (checked) Icons.Default.Check else icon, null, Modifier.size(21.dp),
            tint = if (checked) MaterialTheme.colorScheme.primary else colors.icon)
        Text(label, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = colors.label)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall,
            color = colors.secondary, textAlign = TextAlign.Center)
    }
}

@Composable
private fun RowScope.DialogMenuLabels(
    label: String,
    subtitle: String?,
    subtitleMaxLines: Int,
    colors: DialogMenuColors,
    tight: Boolean,
    hasBadge: Boolean,
) {
    val singleLine = tight && hasBadge
    Column(Modifier.weight(1f)) {
        Text(
            label, style = MaterialTheme.typography.bodyMedium, color = colors.label,
            autoSize = if (singleLine) TextAutoSize.StepBased(12.sp, 14.sp) else null,
            maxLines = if (singleLine) 1 else Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(
                subtitle, style = MaterialTheme.typography.bodySmall, color = colors.secondary,
                maxLines = if (tight) Int.MAX_VALUE else subtitleMaxLines, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DialogMenuTrailing(loading: Boolean, checked: Boolean, trailing: (@Composable () -> Unit)?, badge: String?) {
    val colors = MaterialTheme.colorScheme
    when {
        loading -> LoadingIndicator(Modifier.size(20.dp))
        checked -> Icon(Icons.Default.Check, null, Modifier.size(21.dp), tint = colors.primary)
        trailing != null -> trailing()
        badge != null -> Text(
            text = badge,
            modifier = Modifier.widthIn(min = 18.dp).background(colors.error, CircleShape)
                .padding(horizontal = 4.dp, vertical = 1.dp),
            color = colors.onError, style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center, maxLines = 1,
        )
    }
}

@Composable
internal fun DialogMenuDivider() {
    HorizontalDivider(
        Modifier.padding(vertical = 10.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f),
    )
}
