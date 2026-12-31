package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun <T> DialogChoiceGroup(
    title: String, choices: List<Pair<T, String>>, value: T, enabled: Boolean,
    focusSelection: Boolean = false, pick: (T) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val measure = rememberTextMeasurer()
        val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
        val longest = choices.maxOf { (_, label) -> measure.measure(label, style, softWrap = false, maxLines = 1).size.width }
        val cell = maxOf(YummySizes.actionSize, with(LocalDensity.current) { longest.toDp() } + 12.dp)
        val gap = YummySpacing.sm
        val columns = when {
            maxWidth >= cell * choices.size + gap * (choices.size - 1) -> choices.size
            choices.size == 4 && maxWidth >= cell * 2 + gap -> 2
            else -> 1
        }
        Column(
            Modifier.fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge)
            for (options in choices.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for ((option, label) in options) {
                        val chosen = value == option
                        DialogActionButton(
                            label, { pick(option) }, Modifier.weight(1f).then(
                                if (focusSelection && enabled && chosen) Modifier.navigationEntryFocus(true, option)
                                else Modifier,
                            ).semantics {
                                role = Role.RadioButton
                                selected = chosen
                            },
                            primary = chosen, compact = true, enabled = enabled,
                        )
                    }
                }
            }
        }
    }
}
