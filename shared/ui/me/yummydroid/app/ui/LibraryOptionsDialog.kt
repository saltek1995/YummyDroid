package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.yummydroid.app.LibraryPreferences
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeSort
import me.yummydroid.app.librarySorts

private enum class LibraryPicker { Sort, Direction, Position }

@Composable
internal fun LibraryOptionsDialog(
    settings: LibraryPreferences,
    section: LibrarySection,
    onApply: (LibraryPreferences) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(settings) { mutableStateOf(settings) }
    var picker by remember { mutableStateOf<LibraryPicker?>(null) }
    val index = draft.order.indexOf(section)
    val positionTitle = uiText(R.string.library_tab_position, section.title())
    ShelfDialog(
        maxPanelWidth = 480.dp,
        paneTitle = uiText(R.string.library_options),
        onDismissRequest = onDismiss,
        scrollBody = true,
        text = {
            Column(Modifier.navigationEntryFocus(true)) {
                SettingsActionRow(
                    uiText(R.string.ui_sorting), draft.sort.libraryTitle(),
                    { picker = LibraryPicker.Sort }, isPicker = true,
                )
                SettingsActionRow(
                    uiText(R.string.library_sort_order), draft.sort.directionTitle(draft.reverse),
                    { picker = LibraryPicker.Direction }, isPicker = true,
                )
                SettingsActionRow(
                    positionTitle, uiText(R.string.library_tab_number, index + 1, draft.order.size),
                    { picker = LibraryPicker.Position }, isPicker = true,
                )
                SettingsSwitchRow(uiText(R.string.library_reopen), draft.reopenLastSection) {
                    draft = draft.copy(reopenLastSection = it)
                }
            }
        },
        confirmButton = {
            DialogActionGroup {
                DialogActionButton(uiText(R.string.ui_reset), { draft = LibraryPreferences() }, compact = true)
                DialogActionButton(uiText(R.string.ui_apply), { onApply(draft) }, compact = true, primary = true)
            }
        },
    )
    when (picker) {
        LibraryPicker.Sort -> SettingsPickerDialog(
            title = uiText(R.string.ui_sorting),
            options = librarySorts,
            selected = draft.sort,
            optionTitle = { it.libraryTitle() },
            onSelected = { if (it != draft.sort) draft = draft.copy(sort = it, reverse = false) },
            onDismiss = { picker = null },
        )
        LibraryPicker.Direction -> SettingsPickerDialog(
            title = uiText(R.string.library_sort_order),
            options = listOf(false, true),
            selected = draft.reverse,
            optionTitle = { draft.sort.directionTitle(it) },
            onSelected = { draft = draft.copy(reverse = it) },
            onDismiss = { picker = null },
        )
        LibraryPicker.Position -> {
            val otherTabs = draft.order - section
            SettingsPickerDialog(
                title = positionTitle,
                options = draft.order.indices.toList(),
                selected = index,
                optionTitle = { target ->
                    if (target == 0) uiText(R.string.library_tab_first)
                    else uiText(R.string.library_tab_after, target + 1, otherTabs[target - 1].title())
                },
                onSelected = { draft = draft.move(section, it) },
                onDismiss = { picker = null },
            )
        }
        null -> Unit
    }
}

@Composable
private fun AnimeSort.libraryTitle() = when (this) {
    AnimeSort.Top -> uiText(R.string.library_rank)
    AnimeSort.Id -> uiText(R.string.library_date_added)
    AnimeSort.RatingCounters -> uiText(R.string.library_vote_count)
    AnimeSort.Title -> uiText(R.string.ui_sort_a_z)
    AnimeSort.Rating -> uiText(R.string.ui_rating_5709e2)
    AnimeSort.Year -> uiText(R.string.ui_year)
    AnimeSort.Views -> uiText(R.string.ui_sort_views)
    AnimeSort.Random -> uiText(R.string.ui_sort_random)
}

@Composable
private fun AnimeSort.directionTitle(reverse: Boolean): String {
    val ascending = forward != reverse
    return uiText(
        when (this) {
            AnimeSort.Top -> if (ascending) R.string.library_high_rank else R.string.library_low_rank
            AnimeSort.Year, AnimeSort.Id -> if (ascending) R.string.social_old else R.string.social_new
            AnimeSort.Title -> if (ascending) R.string.library_a_z else R.string.library_z_a
            else -> if (ascending) R.string.ui_sort_ascending else R.string.library_descending
        },
    )
}
