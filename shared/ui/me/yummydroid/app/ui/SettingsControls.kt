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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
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
) {
    Layout(content = content, modifier = modifier.fillMaxWidth()) { buttons, constraints ->
        val gap = YummySpacing.sm.roundToPx()
        val widths = IntArray(buttons.size) {
            buttons[it].maxIntrinsicWidth(Constraints.Infinity).coerceAtMost(constraints.maxWidth)
        }
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth
            else widths.sum() + gap * (buttons.size - 1).coerceAtLeast(0)
        // Pack from the end so Cancel and Apply stay together when Reset needs its own row.
        val rows = mutableListOf<IntRange>()
        var end = buttons.size
        while (end > 0) {
            var start = end - 1
            var free = width - widths[start]
            while (start > 0 && free >= gap + widths[start - 1]) {
                start--
                free -= gap + widths[start]
            }
            val row = start until end
            rows.add(row)
            // Reserve room for long translations, then divide the rest into equal columns.
            var count = end - start
            var available = width - gap * (count - 1)
            val equalShare = available / count
            // Equal columns always round in visual order, independent of the labels in each group.
            val allocation = if (row.all { widths[it] <= equalShare }) row else row.sortedByDescending { widths[it] }
            for (index in allocation) {
                widths[index] = maxOf(widths[index], available / count)
                available -= widths[index]
                count--
            }
            end = start
        }
        val items = buttons.mapIndexed { index, button -> button.measure(Constraints.fixedWidth(widths[index])) }
        val height = rows.sumOf { row -> row.maxOf { items[it].height } } + gap * (rows.size - 1).coerceAtLeast(0)
        layout(width, constraints.constrainHeight(height)) {
            var top = 0
            for (row in rows.asReversed()) {
                var left = 0
                for (index in row) {
                    val item = items[index]
                    item.placeRelative(left, top)
                    left += item.width + gap
                }
                top += row.maxOf { items[it].height } + gap
            }
        }
    }
}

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
        val width = constraints.maxWidth
        val available = Constraints(maxWidth = width)
        val label = children.first().measure(available)
        val detail = children.getOrNull(1)?.measure(available)
        val inline = isPicker && detail != null && label.width + YummySpacing.lg.roundToPx() + detail.width <= width
        val secondLine = if (inline || detail == null) 0 else YummySpacing.xxs.roundToPx() + detail.height
        val height = maxOf(label.height + secondLine, detail?.height ?: 0)
        layout(width, height) {
            label.placeRelative(0, if (inline) (height - label.height) / 2 else 0)
            if (detail != null) {
                if (inline) detail.placeRelative(width - detail.width, (height - detail.height) / 2)
                else detail.placeRelative(0, height - detail.height)
            }
        }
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
    // The compact status icon and the appearance swatch both have a trailing selection mark.
    val controls = if (optionIcon == null) 24.dp + YummySpacing.sm
        else (if (compact) 20.dp else 44.dp) + 18.dp + YummySpacing.sm * 2
    val layout = pickerLayout(
        maximum = if (compact) 288.dp else 400.dp,
        count = options.size,
        scroll = listState,
        rowInsetsAndIcons = YummySpacing.xs * 2 + controls,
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
                        val shape = YummyRadii.actionShape
                        val enabled = optionEnabled(option)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = rowHeight)
                                .semantics {
                                    role = Role.RadioButton
                                    this.selected = option == selected
                                    if (!enabled) disabled()
                                }
                                .navigationEntryFocus(enabled && option == selected, option)
                                .then(
                                    if (option == selected) Modifier.background(
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), shape,
                                    ) else Modifier,
                                )
                                .dpadClickable(shape, enabled) {
                                    if (dismissOnSelection) selectSettingsPickerOption(option, onSelected, onDismiss)
                                    else onSelected(option)
                                }
                                .padding(horizontal = YummySpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                        ) {
                            if (optionIcon == null) {
                                RadioButton(selected = option == selected, onClick = null)
                            } else {
                                optionIcon(option)
                            }
                            Text(
                                text = layout.measured[index]?.label ?: optionTitle(option),
                                style = style,
                                modifier = Modifier.weight(1f),
                            )
                            if (optionIcon != null && option == selected) {
                                Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = null,
    )
}
