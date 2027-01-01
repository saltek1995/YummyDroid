package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun SettingsButtonRow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) = DialogActionGroup(modifier, keepLastPair = true, content = content)

@Composable
internal fun SettingsActionRow(
    title: String,
    value: String,
    onClick: () -> Unit,
    isPicker: Boolean = false,
) {
    val shape = YummyRadii.actionShape
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(shape),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
    ) {
        Row(
            modifier = Modifier.heightIn(min = YummySizes.actionSize).padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        ) {
            SettingsRowText(title, value, isPicker, Modifier.weight(1f))
            Icon(
                imageVector = if (isPicker) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

// Measure the translated strings at the user’s actual font scale. Descriptions
// belong under the title, even when the window has room for a second column.
@Composable
private fun SettingsRowText(title: String, value: String, isPicker: Boolean, modifier: Modifier) {
    Layout(
        modifier = modifier,
        content = {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (value.isNotBlank()) {
                Text(
                    value,
                    modifier = if (isPicker) Modifier else Modifier.fillMaxWidth(),
                    style = if (isPicker) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    ) { children, constraints ->
        measureSettingsText(children, constraints.maxWidth, isPicker)
    }
}

private fun MeasureScope.measureSettingsText(children: List<Measurable>, width: Int, isPicker: Boolean): MeasureResult {
    val available = Constraints(maxWidth = width)
    val label = children.first().measure(available)
    val detail = children.getOrNull(1)?.measure(available)
        ?: return layout(width, label.height) { label.placeRelative(0, 0) }
    val inline = isPicker && label.width + YummySpacing.lg.roundToPx() + detail.width <= width
    if (inline) {
        val height = maxOf(label.height, detail.height)
        return layout(width, height) {
            label.placeRelative(0, (height - label.height) / 2)
            detail.placeRelative(width - detail.width, (height - detail.height) / 2)
        }
    }
    val offset = label.height + YummySpacing.xxs.roundToPx()
    return layout(width, offset + detail.height) {
        label.placeRelative(0, 0)
        detail.placeRelative(0, offset)
    }
}

@Composable
internal fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) = SettingsSwitchRow(title, checked, true, null, onCheckedChange)

@Composable
internal fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    description: String?,
    onCheckedChange: (Boolean) -> Unit,
) {
    val shape = YummyRadii.actionShape
    Surface(
        enabled = enabled,
        onClick = { onCheckedChange(!checked) },
        modifier = Modifier.semantics(mergeDescendants = true) {
            role = Role.Switch
            toggleableState = ToggleableState(checked)
        }
            .fillMaxWidth()
            .focusRing(shape),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
    ) {
        Row(
            modifier = Modifier.heightIn(min = YummySizes.actionSize).padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                if (description != null) {
                    Text(description, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Switch(
                enabled = enabled,
                checked = checked,
                onCheckedChange = null,
            )
        }
    }
}

internal fun <T> selectSettingsPickerOption(
    option: T,
    onSelected: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    onSelected(option)
    onDismiss()
}

@Composable
internal fun <T> SettingsPickerDialog(
    title: String,
    options: List<T>,
    selected: T,
    optionTitle: @Composable (T) -> String,
    onSelected: (T) -> Unit,
    onDismiss: () -> Unit,
    optionIcon: (@Composable (T) -> Unit)? = null,
    compact: Boolean = false,
    dismissOnSelection: Boolean = true,
    optionEnabled: (T) -> Boolean = { true },
    header: @Composable () -> Unit = {},
) {
    val rowHeight = if (compact && isTelevisionWindow()) 40.dp else YummySizes.tabHeight
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex)
    val style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
    val layout = pickerLayout(
        maximum = if (compact) 288.dp else 400.dp,
        count = options.size,
        scroll = listState,
        rowInsetsAndIcons = settingsPickerRowInsets(compact, hasIcon = optionIcon != null),
        labelStyle = style,
        selectedIndex = selectedIndex,
    ) { PickerText(optionTitle(options[it])) }
    ShelfDialog(
        maxPanelWidth = layout.panelWidth,
        onDismissRequest = onDismiss,
        paneTitle = title,
        text = {
            Column {
                header()
                ClientList(
                    scroll = listState,
                    indicateOverflow = true,
                    modifier = Modifier
                        // A sideways drag over an option cancels the press without selecting it.
                        .pointerInput(Unit) { detectHorizontalDragGestures { change, _ -> change.consume() } }
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    spacing = if (compact) 2.dp else YummySpacing.xs,
                ) {
                    itemsIndexed(options, key = { _, option -> option.toString() }) { index, option ->
                        SettingsPickerOption(
                            option = option,
                            isSelected = option == selected,
                            enabled = optionEnabled(option),
                            rowHeight = rowHeight,
                            style = style,
                            icon = optionIcon,
                            label = { layout.measured[index]?.label ?: optionTitle(option) },
                        ) {
                            if (dismissOnSelection) selectSettingsPickerOption(option, onSelected, onDismiss)
                            else onSelected(option)
                        }
                    }
                }
            }
        },
        confirmButton = null,
    )
}

private fun settingsPickerRowInsets(compact: Boolean, hasIcon: Boolean): Dp {
    val padding = YummySpacing.xs * 2
    if (!hasIcon) return padding + 24.dp + YummySpacing.sm
    // The compact status icon and the appearance swatch both have a trailing selection mark.
    val icon = if (compact) 20.dp else 44.dp
    return padding + icon + 18.dp + YummySpacing.sm * 2
}

@Composable
private fun <T> SettingsPickerOption(
    option: T,
    isSelected: Boolean,
    enabled: Boolean,
    rowHeight: Dp,
    style: TextStyle,
    icon: (@Composable (T) -> Unit)?,
    label: @Composable () -> String,
    onClick: () -> Unit,
) {
    val shape = YummyRadii.actionShape
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = rowHeight)
            .semantics {
                role = Role.RadioButton
                this.selected = isSelected
                if (!enabled) disabled()
            }
            .navigationEntryFocus(enabled && isSelected, option)
            .then(
                if (isSelected) Modifier.background(
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), shape,
                ) else Modifier,
            )
            .dpadClickable(shape, enabled, onClick = onClick)
            .padding(horizontal = YummySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        if (icon == null) {
            RadioButton(selected = isSelected, onClick = null)
        } else {
            icon(option)
        }
        Text(
            text = label(),
            style = style,
            modifier = Modifier.weight(1f),
        )
        if (icon != null && isSelected) {
            Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        }
    }
}
