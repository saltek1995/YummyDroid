package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.theme.YummyRadii

@Composable
internal fun ScheduleTimeBadge(time: String) {
    val colors = MaterialTheme.colorScheme
    Text(
        text = time,
        style = MaterialTheme.typography.labelMedium,
        color = if (isLightAppearance()) colors.onPrimary else Color(0xFF211200),
        fontWeight = FontWeight.Black,
        maxLines = 1,
        modifier = Modifier.background(colors.primary.copy(alpha = 0.94f), YummyRadii.smallShape)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    )
}
