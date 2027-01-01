package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun ClientTitleStatusIcon(status: UserAnimeListMark?, size: Dp, focused: Boolean = false) {
    val visual = status?.visual(isLightAppearance())
    Icon(
        imageVector = visual?.icon ?: Icons.Default.RemoveCircleOutline,
        contentDescription = null,
        tint = if (focused) LocalContentColor.current else visual?.color ?: LocalContentColor.current,
        modifier = Modifier.size(size),
    )
}

@Composable
internal fun ClientTitleStatusDialog(
    current: UserAnimeListMark?,
    select: (UserAnimeListMark?) -> Unit,
    dismiss: () -> Unit,
    waitForSave: Boolean = false,
    busy: Boolean = false,
    saving: Boolean = false,
    notice: String? = null,
    retry: (() -> Unit)? = null,
) {
    var pending by remember { mutableStateOf<UserAnimeListMark?>(null) }
    SettingsPickerDialog(
        title = uiText(R.string.ux_choose_status),
        options = if (retry == null) listOf(null) + UserAnimeListMark.displayOrder else emptyList(),
        selected = current,
        optionTitle = { it?.localizedTitle() ?: uiText(R.string.ux_no_status) },
        optionIcon = { item -> StatusOptionIcon(item, pending, saving) },
        compact = true,
        dismissOnSelection = !waitForSave,
        // Keep the pressed row focusable until its save completes.
        optionEnabled = { !busy || (saving && it == pending) },
        onSelected = { choice ->
            if (!busy && choice != current) {
                pending = choice
                select(choice)
            }
        },
        onDismiss = { if (!saving) dismiss() },
        header = { StatusDialogHeader(notice, retry, busy) },
    )
}

@Composable
private fun StatusOptionIcon(item: UserAnimeListMark?, pending: UserAnimeListMark?, saving: Boolean) {
    if (saving && pending == item) LoadingIndicator(Modifier.size(20.dp))
    else ClientTitleStatusIcon(item, 20.dp)
}

@Composable
private fun StatusDialogHeader(notice: String?, retry: (() -> Unit)?, busy: Boolean) {
    if (notice != null) Text(notice, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (retry == null) return
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    else DialogMenuRow(Icons.Default.Refresh, uiText(R.string.title_reload_lists), preferred = true, onClick = retry)
}

@Composable
internal fun ClientTitleRating(
    animeId: Long,
    viewerId: Long?,
    score: Double?,
    canRate: Boolean,
    interactive: Boolean = true,
    modalInput: @Composable (open: Boolean, dismiss: () -> Unit) -> Unit = { _, _ -> },
    badge: @Composable (score: Double, enabled: Boolean, show: () -> Unit) -> Unit,
    dialog: @Composable (dismiss: () -> Unit) -> Unit,
) {
    var open by remember(animeId, viewerId, canRate, interactive) { mutableStateOf(false) }
    val dismiss = { open = false }
    modalInput(open && interactive && canRate, dismiss)
    if (score != null) badge(score, canRate) { open = true }
    if (open && interactive && canRate) dialog(dismiss)
}

internal typealias TitleRatingTarget = (value: Int, hover: (Boolean) -> Unit) -> Modifier

@Composable
internal fun ClientTitleRatingDialog(
    selected: Int?,
    onDismiss: () -> Unit,
    onSelected: (Int?) -> Unit,
    busy: Boolean = false,
    saving: Boolean = false,
    notice: String? = null,
    targets: @Composable (initial: Int) -> TitleRatingTarget,
) {
    var focused by remember(selected) { mutableStateOf<Int?>(null) }
    var hovered by remember(selected) { mutableStateOf<Int?>(null) }
    ShelfDialog(
        maxPanelWidth = 520.dp,
        onDismissRequest = { if (!saving) onDismiss() },
        paneTitle = uiText(R.string.ui_rate_anime),
        edgeToEdge = true,
        text = {
            val target = targets((selected ?: 1).coerceIn(1, 10))
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                DetailsRatingScale(
                    selected = selected,
                    focusedRating = if (showsKeyboardFocus()) focused else hovered,
                    onFocusChanged = { value, active ->
                        if (active) {
                            focused = value
                            hovered = null
                        } else if (focused == value) focused = null
                    },
                    onSelected = { value -> if (!busy) onSelected(value.takeUnless { it == selected }) },
                    ratingLabel = uiText(R.string.ui_rating),
                    focusModifier = { value ->
                        target(value) { active ->
                            if (active) hovered = value else if (hovered == value) hovered = null
                        }.semantics { if (busy) disabled() }
                    },
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (notice != null) Text(notice, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = null,
    )
}
