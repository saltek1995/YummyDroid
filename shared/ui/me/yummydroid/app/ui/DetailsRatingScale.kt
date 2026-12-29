package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor

@Composable
internal fun DetailsRatingScale(
    selected: Int?,
    focusedRating: Int?,
    onFocusChanged: (Int, Boolean) -> Unit,
    onSelected: (Int) -> Unit,
    ratingLabel: String,
    focusModifier: (Int) -> Modifier,
) {
    val filledRating = focusedRating ?: selected ?: 0
    val accent = ratingColorForSiteScale(filledRating.toDouble(), isLightAppearance())
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = yummySurfaceColor(YummySurfaceRole.Row),
        shape = YummyRadii.actionShape,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val starSize = (maxWidth / 10 - 6.dp).coerceIn(12.dp, 24.dp)
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
            ) {
                for (value in 1..10) {
                    val active = value <= filledRating
                    val highlight = when (value) {
                        focusedRating -> accent.copy(alpha = 0.16f)
                        selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        else -> Color.Transparent
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = YummySizes.actionSize)
                            .then(focusModifier(value))
                            .background(highlight, YummyRadii.actionShape)
                            .semantics {
                                contentDescription = "$ratingLabel $value"
                                role = Role.RadioButton
                                this.selected = value == selected
                            }
                            .onFocusChanged { onFocusChanged(value, it.isFocused) }
                            .dpadClickable(YummyRadii.actionShape) { onSelected(value) }
                            .padding(vertical = YummySpacing.sm),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(YummySpacing.xxs, Alignment.CenterVertically),
                    ) {
                        Icon(
                            imageVector = if (active) Icons.Default.Star else Icons.Outlined.StarOutline,
                            contentDescription = null,
                            modifier = Modifier.size(starSize),
                            tint = if (active) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = value.toString(),
                            modifier = Modifier.clearAndSetSemantics { },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (value == selected || value == focusedRating) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
