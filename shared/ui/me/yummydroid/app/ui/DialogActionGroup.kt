package me.yummydroid.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import me.yummydroid.app.ui.theme.YummySpacing

// Keep source order for focus traversal. Measure the actual translated labels,
// including font scale and padding, before choosing a row or a stack.
@Composable
internal fun DialogActionGroup(
    modifier: Modifier = Modifier,
    keepLastPair: Boolean = false,
    content: @Composable () -> Unit,
) {
    Layout(content, modifier.fillMaxWidth()) { children, constraints ->
        val gap = YummySpacing.sm.roundToPx()
        // A custom footer can be a whole editor (including BoxWithConstraints).
        // Only groups of sibling buttons need intrinsic measurements.
        val preferred = if (children.size == 1 && constraints.hasBoundedWidth) listOf(constraints.maxWidth)
        else children.map { it.maxIntrinsicWidth(Constraints.Infinity).coerceAtMost(constraints.maxWidth) }
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth
        else preferred.sum() + gap * (children.size - 1).coerceAtLeast(0)
        val rows = dialogButtonWidths(preferred, width, gap, keepLastPair)
        var index = 0
        val lines = rows.map { widths ->
            widths.map { childWidth -> children[index++].measure(Constraints.fixedWidth(childWidth)) }
        }
        val height = lines.sumOf { line -> line.maxOf { it.height } } + gap * (lines.size - 1).coerceAtLeast(0)
        layout(width, constraints.constrainHeight(height)) {
            var y = 0
            for (line in lines) {
                var x = 0
                val tallest = line.maxOf { it.height }
                for (child in line) {
                    child.placeRelative(x, y + (tallest - child.height) / 2)
                    x += child.width + gap
                }
                y += tallest + gap
            }
        }
    }
}

private fun dialogButtonWidths(preferred: List<Int>, width: Int, gap: Int, keepLastPair: Boolean): List<List<Int>> {
    if (preferred.isEmpty()) return emptyList()
    val available = width - gap * (preferred.size - 1)
    if (preferred.size == 1) return listOf(listOf(width))
    if (preferred.sum() > available) {
        // A long independent Reset command can sit above Cancel and Apply.
        // Otherwise keep the last primary action on its own full row.
        val split = if (keepLastPair) preferred.size / 2 else (preferred.size + 1) / 2
        return dialogButtonWidths(preferred.take(split), width, gap, keepLastPair) +
            dialogButtonWidths(preferred.drop(split), width, gap, keepLastPair)
    }
    // Equal columns unless a longer label needs a little of its neighbour's space.
    val widths = IntArray(preferred.size)
    var remaining = available
    val order = if (preferred.all { it <= available / preferred.size }) preferred.indices
        else preferred.indices.sortedByDescending { preferred[it] }
    order.forEachIndexed { index, slot ->
        val size = maxOf(preferred[slot], remaining / (preferred.size - index))
        widths[slot] = size
        remaining -= size
    }
    return listOf(widths.toList())
}
