package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.defaultHomeSections
import me.yummydroid.app.ui.theme.YummySpacing

internal class SettingsOrder<T : Enum<T>>(
    val order: List<T>,
    val stateKey: Any? = null,
    val visibility: Boolean,
    val change: (List<T>, Boolean) -> Unit,
)

@Composable
internal fun SettingsOrder<BrowseSection>.homeTitle() =
    uiText(R.string.settings_home)

@Composable
internal fun SettingsOrder<DetailsFocusBlock>.detailsTitle() =
    uiText(R.string.settings_details)

internal fun SettingsOrder<BrowseSection>.homeEditor() = SettingsEditor(
    summary = { uiText(R.string.settings_home_summary) },
) { title, dismiss ->
    SectionOrderDialog(
        title, this, defaultHomeSections, { it.sectionTitle(forOrder = true) }, dismiss,
    ) { toggle ->
        SettingsSwitchRow(
            uiText(R.string.settings_show_continue), toggle.value, true,
            uiText(R.string.settings_show_continue_hint), toggle.change,
        )
    }
}

internal fun SettingsOrder<DetailsFocusBlock>.detailsEditor() = SettingsEditor(
    summary = { uiText(R.string.settings_details_summary) },
) { title, dismiss ->
    SectionOrderDialog(
        title, this, defaultDetailsSectionOrder, { detailsSectionTitle(it) }, dismiss,
    ) { toggle ->
        SettingsSwitchRow(
            uiText(R.string.settings_show_backdrop), toggle.value, true,
            uiText(R.string.settings_show_backdrop_hint), toggle.change,
        )
    }
}

@Composable
private fun <T : Enum<T>> SectionOrderDialog(
    title: String,
    binding: SettingsOrder<T>,
    defaults: List<T>,
    titleFor: @Composable (T) -> String,
    onDismiss: () -> Unit,
    visibility: @Composable (SettingsToggle) -> Unit,
) {
    var order by remember(binding.stateKey, binding.order) { mutableStateOf(binding.order) }
    var visible by remember(binding.stateKey, binding.visibility) { mutableStateOf(binding.visibility) }
    var focusedMove by remember(binding.stateKey, binding.order) {
        mutableStateOf(order.first() to 1)
    }
    ShelfDialog(
        maxPanelWidth = 520.dp,
        scrollBody = true,
        onDismissRequest = onDismiss,
        paneTitle = title,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                visibility(SettingsToggle(visible) { visible = it })
                HorizontalDivider()
                Text(uiText(R.string.home_section_order), style = MaterialTheme.typography.titleSmall)
                order.forEachIndexed { index, section ->
                    key(section) {
                        val label = titleFor(section)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                        ) {
                            Text("${index + 1}. $label", Modifier.weight(1f))
                            for (step in listOf(-1, 1)) {
                                val moveLabel = if (step < 0) R.string.home_section_move_up else R.string.home_section_move_down
                                DialogActionIconButton(
                                    if (step < 0) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                    uiText(moveLabel, label),
                                    enabled = index + step in order.indices,
                                    modifier = Modifier.navigationEntryFocus(focusedMove == (section to step), index),
                                    onClick = {
                                        val current = order
                                        val from = current.indexOf(section)
                                        val target = from + step
                                        if (from >= 0 && target in current.indices) {
                                            order = current.toMutableList().apply { add(target, removeAt(from)) }
                                            focusedMove = section to if (target + step in current.indices) step else -step
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            SettingsButtonRow {
                DialogActionButton(
                    uiText(R.string.settings_reset_order),
                    enabled = order != defaults,
                    onClick = {
                        order = defaults
                        focusedMove = defaults.first() to 1
                    },
                )
                DialogActionButton(uiText(R.string.ui_cancel), onClick = onDismiss)
                DialogActionButton(uiText(R.string.ui_apply), primary = true, onClick = {
                    binding.change(order, visible)
                    onDismiss()
                })
            }
        },
    )
}
