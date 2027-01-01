package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun CatalogListAction(
    icon: ImageVector, label: String, onClick: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    // All list actions form the trailing group, opposite the tabs or list title.
    val slot = modifier.offset(x = (ToolbarTarget - SectionButtonSize) / 2).size(ToolbarTarget)
    ToolbarButton(icon, label, slot, enabled = enabled, onClick = onClick)
}

// A label uses the same plate and focus ring as the surrounding toolbar icons.
// Animate the plate in the drawing layer, keeping text measurement out of a swipe.
@Composable
internal fun CatalogListTab(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    motion: TabMotion? = null,
    index: Int = 0,
    compact: Boolean = false,
    enabled: Boolean = true,
    wrapLabel: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val shape = YummyRadii.actionShape
    val highlighted by remember(motion, index, selected) {
        derivedStateOf { if (motion == null) selected else abs(motion.position - index) < 0.5f }
    }
    Box(
        modifier.defaultMinSize(minWidth = ToolbarTarget, minHeight = ToolbarTarget)
            .semantics {
                this.selected = selected
                role = Role.Tab
                if (!enabled) disabled()
            }
            // Keep the focus node mounted during a refresh.
            .focusRing(shape, color = colors.onSurface)
            .clickable { if (enabled) onClick() }
            .padding(vertical = (ToolbarTarget - SectionButtonSize) / 2),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.matchParentSize().background(colors.surface.copy(alpha = 0.87f), shape)
            .border(1.dp, colors.onSurface.copy(alpha = 0.1f), shape))
        Box(Modifier.matchParentSize().graphicsLayer {
            alpha = if (motion == null) { if (selected) 1f else 0f }
                else (1f - abs(motion.position - index)).coerceIn(0f, 1f)
        }.background(colors.primary, shape))
        CatalogTabLabel(text, highlighted, compact, wrapLabel)
    }
}

@Composable
private fun CatalogTabLabel(text: String, highlighted: Boolean, compact: Boolean, wrapLabel: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.heightIn(min = SectionButtonSize).padding(
            horizontal = if (compact) 8.dp else 14.dp,
            vertical = if (wrapLabel) YummySpacing.xs else 0.dp,
        ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = if (highlighted) colors.onPrimary else colors.onSurface,
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
            textAlign = if (wrapLabel) TextAlign.Center else null,
            maxLines = if (wrapLabel) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis,
            autoSize = if (wrapLabel) null else TextAutoSize.StepBased(11.sp, 14.sp),
        )
    }
}

@Composable
internal fun ShelfListContext(label: String, count: Int?, modifier: Modifier) {
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        Text(
            label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (count != null) ShelfListCount(count)
    }
}

@Composable
internal fun ShelfListCount(count: Int) {
    val colors = MaterialTheme.colorScheme
    val light = isLightAppearance()
    Surface(
        shape = YummyRadii.pillShape,
        color = if (light) colors.primaryContainer else colors.primary.copy(alpha = 0.14f),
        contentColor = if (light) colors.onPrimaryContainer else colors.primary,
    ) {
        Text(
            count.toString(), Modifier.padding(horizontal = YummySpacing.sm, vertical = YummySpacing.xxs),
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
        )
    }
}
