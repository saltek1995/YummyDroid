package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.FeedSection
import me.yummydroid.app.PersonalFeedPreferences
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun FeedSection.feedTitle() = uiText(when (this) {
    FeedSection.Latest -> R.string.personal_feed_latest
    FeedSection.Recommendations -> R.string.home_recommendations
    FeedSection.Upcoming -> R.string.home_upcoming
    FeedSection.Collections -> R.string.community_collections
    FeedSection.Schedule -> R.string.ui_browse_schedule
    FeedSection.Library -> R.string.ui_library
    FeedSection.History -> R.string.ui_browse_history
})

@Composable
internal fun PersonalFeedEditor(
    initial: PersonalFeedPreferences,
    onApply: (PersonalFeedPreferences) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(initial) { mutableStateOf(initial) }
    var focus by remember(initial) { mutableStateOf(initial.order.first() to 1) }
    ShelfDialog(
        maxPanelWidth = 480.dp,
        scrollBody = true,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.personal_feed_customize),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.xs)) {
                SettingsSwitchRow(uiText(R.string.personal_feed_on_launch), draft.onLaunch) {
                    draft = draft.copy(onLaunch = it)
                }
                val allowWrap = LocalDensity.current.fontScale > 1f
                draft.order.forEachIndexed { index, section ->
                    key(section) {
                        val title = section.feedTitle()
                        val hidden = section in draft.hidden
                        fun move(step: Int) {
                            draft = draft.move(section, step)
                            val target = draft.order.indexOf(section)
                            focus = section to if (target + step in draft.order.indices) step else -step
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(YummySpacing.xs),
                        ) {
                            Text(
                                title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                maxLines = if (allowWrap) 3 else 1, overflow = TextOverflow.Ellipsis,
                                autoSize = TextAutoSize.StepBased(12.sp, 14.sp),
                                color = if (hidden) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                            )
                            DialogActionIconButton(
                                if (hidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                uiText(if (hidden) R.string.personal_feed_show else R.string.personal_feed_hide, title),
                                modifier = Modifier.navigationEntryFocus(focus == (section to 0), index),
                                enabled = hidden || draft.visible.size > 1,
                                onClick = {
                                    draft = draft.toggle(section)
                                    focus = section to 0
                                },
                            )
                            DialogActionIconButton(
                                Icons.Default.ArrowUpward, uiText(R.string.home_section_move_up, title),
                                modifier = Modifier.navigationEntryFocus(focus == (section to -1), index),
                                enabled = index > 0, onClick = { move(-1) },
                            )
                            DialogActionIconButton(
                                Icons.Default.ArrowDownward, uiText(R.string.home_section_move_down, title),
                                modifier = Modifier.navigationEntryFocus(focus == (section to 1), index),
                                enabled = index < draft.order.lastIndex, onClick = { move(1) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            DialogActionGroup {
                DialogActionButton(uiText(R.string.ui_reset), compact = true, onClick = {
                    draft = PersonalFeedPreferences()
                    focus = draft.order.first() to 1
                })
                DialogActionButton(uiText(R.string.ui_cancel), compact = true, onClick = onDismiss)
                DialogActionButton(uiText(R.string.ui_apply), compact = true, primary = true, onClick = { onApply(draft) })
            }
        },
    )
}
