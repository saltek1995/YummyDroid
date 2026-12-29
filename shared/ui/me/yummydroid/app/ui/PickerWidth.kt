package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

internal data class PickerText(val label: String, val subtitle: String? = null)

internal class PickerLayout(val panelWidth: Dp, val measured: Map<Int, PickerText>)

private const val PickerSampleSize = 32

@Composable
internal fun pickerLayout(
    maximum: Dp,
    count: Int,
    scroll: LazyListState,
    rowInsetsAndIcons: Dp,
    labelStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    selectedIndex: Int = 0,
    text: @Composable (Int) -> PickerText,
): PickerLayout {
    // An empty picker can still host an error message and a retry action above the list.
    if (count == 0) return PickerLayout(maximum, emptyMap())
    // Include both ends and the selected row even in very large episode queues. Rows
    // outside this sample can wrap without moving the panel as they scroll into view.
    val indices = remember(count, selectedIndex) {
        if (count <= PickerSampleSize) (0 until count).toList()
        else (List(PickerSampleSize) { (it.toLong() * (count - 1) / (PickerSampleSize - 1)).toInt() } +
            selectedIndex.coerceIn(0, count - 1)).distinct()
    }
    val labels = indices.associateWith { text(it) }
    val measurer = rememberTextMeasurer()
    val subtitleStyle = MaterialTheme.typography.bodySmall
    val density = LocalDensity.current
    val widest = remember(labels, measurer, labelStyle, subtitleStyle, maximum) {
        val bounds = Constraints(maxWidth = with(density) { maximum.roundToPx() })
        fun width(value: String, style: TextStyle) =
            measurer.measure(value, style, softWrap = false, maxLines = 1, constraints = bounds).size.width
        val pixels = labels.values.maxOf { row ->
            maxOf(width(row.label, labelStyle), row.subtitle?.let { width(it, subtitleStyle) } ?: 0)
        }
        with(density) { pixels.toDp() }
    }
    val scrollbar = if (scroll.canScrollForward || scroll.canScrollBackward) 12.dp else 0.dp
    val row = maxOf(YummySizes.actionSize, widest + rowInsetsAndIcons)
    return PickerLayout(minOf(maximum, row + scrollbar + YummySpacing.lg * 2), labels)
}
