package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun PeopleSectionHeader(
    title: String, onBack: () -> Unit, subtitle: String? = null, focusBack: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        ToolbarButton(
            Icons.AutoMirrored.Filled.ArrowBack, uiText(R.string.ui_back),
            Modifier.size(ToolbarTarget).navigationEntryFocus(focusBack), onClick = onBack,
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) CommunityCaption(subtitle)
        }
    }
}
