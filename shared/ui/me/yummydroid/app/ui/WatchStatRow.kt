package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.yummydroid.app.data.UserWatchStat
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun WatchStatRow(
    row: UserWatchStat,
    maximum: Long,
    modifier: Modifier = Modifier,
    showTime: Boolean = false,
    focusable: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
            .then(if (focusable) Modifier.focusRing(YummyRadii.smallShape).focusable() else Modifier)
            .padding(YummySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
            Text(row.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(
                if (showTime) watchDuration(row.value) else row.value.toString(),
                style = MaterialTheme.typography.labelLarge,
                color = colors.primary,
            )
        }
        val fraction = row.value.toFloat() / maximum.coerceAtLeast(1L)
        Box(
            Modifier.fillMaxWidth().height(5.dp).progressSemantics(fraction)
                .background(colors.surfaceVariant, YummyRadii.smallShape),
        ) {
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(fraction)
                    .background(colors.primary, YummyRadii.smallShape),
            )
        }
    }
}
