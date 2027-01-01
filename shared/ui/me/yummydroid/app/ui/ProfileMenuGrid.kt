package me.yummydroid.app.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

internal val LocalCompactProfileMenu = staticCompositionLocalOf { false }
internal val LocalStackedProfileAction = staticCompositionLocalOf { false }

@Composable
internal fun ProfileMenuDivider() {
    HorizontalDivider(
        Modifier.padding(vertical = 5.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f),
    )
}

internal enum class ProfileMenuLayout { Account, Shortcuts, UserActions }

/** The profile's shortcut groups stack in narrow windows. Activity actions always form pairs in reading order. */
@Composable
internal fun ProfileMenuGrid(layout: ProfileMenuLayout = ProfileMenuLayout.Account, content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val shortcuts = layout == ProfileMenuLayout.Shortcuts
        val paired = when (layout) {
            ProfileMenuLayout.Account -> maxWidth >= 404.dp * scale
            ProfileMenuLayout.Shortcuts -> maxWidth >= 296.dp * scale
            ProfileMenuLayout.UserActions -> true
        }
        val tight = paired && maxWidth < 380.dp * scale
        // Preserve the reader's font size. Place the icon above the text if it
        // would otherwise split even a single word across several lines.
        val stacked = layout == ProfileMenuLayout.UserActions && maxWidth < 292.dp * scale
        CompositionLocalProvider(LocalCompactProfileMenu provides tight, LocalStackedProfileAction provides stacked) {
            Layout(content = content, modifier = Modifier.fillMaxWidth()) { items, constraints ->
                val width = constraints.maxWidth
                val gap = if (tight) 4.dp.roundToPx() else 8.dp.roundToPx()
                val grid = ProfileGridGeometry(items.size, paired, shortcuts)
                val cell = if (paired) (width - gap).coerceAtLeast(0) / 2 else width
                val heights = IntArray(grid.rows)
                // The focus bounds of both cells must share their top and bottom even when only
                // one label wraps. Otherwise a vertical key can jump diagonally to the taller cell.
                if (paired) items.forEachIndexed { index, item ->
                    val line = grid.row(index)
                    heights[line] = maxOf(heights[line], item.minIntrinsicHeight(cell))
                }
                val entries = items.mapIndexed { index, item ->
                    val line = grid.row(index)
                    val entry = item.measure(Constraints.fixedWidth(cell).copy(minHeight = heights[line]))
                    heights[line] = maxOf(heights[line], entry.height)
                    entry
                }
                val offsets = heights.runningFold(0, Int::plus)
                layout(width, offsets.last()) {
                    entries.forEachIndexed { index, entry ->
                        val line = grid.row(index)
                        entry.placeRelative(if (grid.secondColumn(index)) width - cell else 0,
                            offsets[line] + (heights[line] - entry.height) / 2)
                    }
                }
            }
        }
    }
}

private class ProfileGridGeometry(count: Int, private val paired: Boolean, private val shortcuts: Boolean) {
    val rows = if (paired) (count + 1) / 2 else count

    fun row(index: Int) = when {
        !paired -> index
        shortcuts -> index % rows
        else -> index / 2
    }

    fun secondColumn(index: Int) = paired && (if (shortcuts) index >= rows else index % 2 == 1)
}
