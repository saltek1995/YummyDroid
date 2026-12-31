package me.yummydroid.app.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import me.yummydroid.app.LocalWatchHistoryMergePrompt
import me.yummydroid.app.R
import me.yummydroid.app.data.UserProfile

@Composable
internal fun GuestHistoryDialog(
    viewer: UserProfile?,
    offer: LocalWatchHistoryMergePrompt?,
    answer: (LocalWatchHistoryMergePrompt, Boolean) -> Unit,
) {
    if (offer == null || viewer?.id != offer.profileId) return
    val dismiss = { answer(offer, false) }
    ShelfDialog(
        maxPanelWidth = 460.dp,
        scrollBody = true,
        onDismissRequest = dismiss,
        paneTitle = uiText(R.string.ui_local_watch_history_merge_title),
        text = {
            Text(uiText(R.string.ui_local_watch_history_merge_message, viewer.nickname, offer.entryCount))
        },
        confirmButton = {
            DialogActionGroup {
                DialogActionButton(
                    text = uiText(R.string.ui_do_not_add),
                    onClick = dismiss,
                )
                DialogActionButton(
                    text = uiText(R.string.ui_supplement_profile),
                    primary = true,
                    onClick = { answer(offer, true) },
                )
            }
        },
    )
}
