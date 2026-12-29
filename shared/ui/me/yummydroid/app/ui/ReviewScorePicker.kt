package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyAlpha
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReviewScorePicker(label: String, score: Int?, enabled: Boolean, onScore: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = if (score == null) colors.onSurfaceVariant
        else ratingColorForSiteScale(score.toDouble(), isLightAppearance())
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = yummySurfaceColor(YummySurfaceRole.Row),
        shape = YummyRadii.actionShape,
    ) {
        Column(Modifier.alpha(YummyAlpha.contentAlpha(enabled))) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs),
            ) {
                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
                Icon(
                    if (score == null) Icons.Outlined.StarOutline else Icons.Default.Star,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = accent,
                )
                Text("${score ?: "—"}/10", style = MaterialTheme.typography.titleSmall, color = accent)
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Keep the last row balanced, even when ten targets fit and the eleventh would wrap.
                val columns = when {
                    maxWidth >= YummySizes.actionSize * 11 -> 11
                    maxWidth >= YummySizes.actionSize * 6 -> 6
                    maxWidth >= YummySizes.actionSize * 4 -> 4
                    else -> 3
                }
                FlowRow(modifier = Modifier.fillMaxWidth().selectableGroup(), maxItemsInEachRow = columns) {
                    for (value in 0..10) {
                        val chosen = value == score
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = YummySizes.actionSize)
                                .semantics(mergeDescendants = true) {
                                    role = Role.RadioButton
                                    selected = chosen
                                    if (!enabled) disabled()
                                }
                                .dpadClickable(YummyRadii.actionShape, enabled) { onScore(value) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier.defaultMinSize(36.dp, 36.dp)
                                    .background(if (chosen) colors.primary else Color.Transparent, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    value.toString(),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium,
                                    color = if (chosen) colors.onPrimary else colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
