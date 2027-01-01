package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.LibrarySection
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummySpacing

internal fun isConnectionLoadError(message: String): Boolean {
    val lower = message.trim().lowercase()
    return listOf(
        "connection closed", "connection reset", "failed to connect", "unable to resolve host",
        "unexpected end of stream", "timeout", "socket closed", "could not load data",
    ).any { lower.startsWith(it) }
}

internal enum class BrowsePlaceholderKind(val icon: ImageVector) {
    History(Icons.Default.History),
    Downloads(Icons.Default.FileDownload),
    Schedule(Icons.Default.CalendarMonth),
    Favorites(Icons.Default.FavoriteBorder),
    Library(Icons.Default.Bookmarks),
    Catalog(Icons.Default.VideoLibrary),
    Search(Icons.Default.SearchOff),
    Filters(Icons.Default.FilterList),
    Failure(Icons.Default.ErrorOutline),
}

@Composable
internal fun BrowsePlaceholder(
    kind: BrowsePlaceholderKind,
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    actionModifier: Modifier = Modifier,
) {
    BrowsePlaceholderContent(kind, title, modifier, hint) {
        DialogActionButton(actionLabel, onAction, actionModifier, primary = true)
    }
}

@Composable
internal fun BrowsePlaceholderContent(
    kind: BrowsePlaceholderKind,
    title: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    actions: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = if (kind == BrowsePlaceholderKind.Failure) colors.error else colors.primary
    BoxWithConstraints(
        modifier.fillMaxWidth().padding(horizontal = YummySpacing.lg, vertical = YummySpacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        val compact = maxHeight < 244.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val bounded = constraints.hasBoundedHeight
        Column(
            Modifier.widthIn(max = 360.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) YummySpacing.sm else YummySpacing.lg),
        ) {
            // A grid item already scrolls. In a bounded pane keep the button visible even for long errors.
            val textArea = if (bounded) Modifier.weight(1f, fill = false)
                .navigationVerticalScroll(rememberScrollState()) else Modifier
            Column(textArea, horizontalAlignment = Alignment.CenterHorizontally) {
                if (!compact) {
                    Icon(kind.icon, null, Modifier.size(36.dp), tint = accent)
                    Spacer(Modifier.height(YummySpacing.sm))
                }
                Text(
                    title, Modifier.semantics { heading() }, color = colors.onSurface,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                )
                if (!hint.isNullOrBlank()) {
                    Spacer(Modifier.height(YummySpacing.xs))
                    Text(
                        hint, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            actions()
        }
    }
}

internal data class BrowseEmptyAction(
    val kind: BrowsePlaceholderKind,
    val label: String,
    val hint: String? = null,
    val onClick: () -> Unit,
)

internal data class BrowseEmptyState(
    val message: String,
    val action: BrowseEmptyAction?,
    val failureTitle: String,
)

private fun BrowseResults.emptyMessage(deviceOnly: Boolean): Int = when {
    emptySearch -> R.string.ui_nothing_found
    emptyFilters -> R.string.ui_no_items_match_the_selected_filters
    deviceOnly -> R.string.browse_history_device_empty
    section == BrowseSection.History -> R.string.ui_history_is_empty
    else -> R.string.ui_catalog_is_empty
}

private fun BrowseResults.failureMessage(historyFilterFailed: Boolean): Int = when {
    section != BrowseSection.History -> R.string.browse_catalog_failed
    historyFilterFailed -> R.string.browse_history_filter_failed
    else -> R.string.browse_history_failed
}

@Composable
internal fun browseEmptyState(
    results: BrowseResults,
    offline: Boolean,
    editQuery: () -> Unit,
    editFilters: () -> Unit,
    openCatalog: () -> Unit,
    refresh: () -> Unit,
    siteHistoryDisabled: Boolean = false,
    historyFilterFailed: Boolean = false,
): BrowseEmptyState {
    val history = results.section == BrowseSection.History
    val deviceOnly = history && siteHistoryDisabled && !offline
    val message = uiText(results.emptyMessage(deviceOnly))
    val action = when {
        offline -> null
        results.emptySearch -> BrowseEmptyAction(
            BrowsePlaceholderKind.Search, uiText(R.string.ux_edit_query), uiText(R.string.browse_search_hint), editQuery,
        )
        results.emptyFilters -> BrowseEmptyAction(BrowsePlaceholderKind.Filters, uiText(R.string.browse_edit_filters), onClick = editFilters)
        history -> BrowseEmptyAction(
            BrowsePlaceholderKind.History, uiText(R.string.ux_open_catalog),
            uiText(if (deviceOnly) R.string.browse_history_device_hint else R.string.browse_history_hint), openCatalog,
        )
        else -> BrowseEmptyAction(BrowsePlaceholderKind.Catalog, uiText(R.string.ui_refresh), onClick = refresh)
    }
    return BrowseEmptyState(message, action, uiText(results.failureMessage(historyFilterFailed)))
}

@Composable
internal fun libraryEmptyState(
    section: LibrarySection,
    offline: Boolean,
    unfinishedOnly: Boolean,
    openCatalog: (() -> Unit)?,
): BrowseEmptyState {
    val message = when {
        unfinishedOnly -> uiText(R.string.ui_no_items_match_the_selected_filters)
        section == LibrarySection.OfflineHistory -> uiText(R.string.ui_history_is_empty)
        offline -> uiText(R.string.library_offline_empty)
        else -> section.emptyMessage()
    }
    val action = if (offline || unfinishedOnly || openCatalog == null) null else BrowseEmptyAction(
        BrowsePlaceholderKind.Library, uiText(R.string.ux_open_catalog), onClick = openCatalog,
    )
    return BrowseEmptyState(message, action, uiText(R.string.browse_library_failed))
}

@Composable
internal fun scheduleEmptyState(
    scope: ScheduleScope,
    noEntries: Boolean,
    onAction: () -> Unit,
): BrowseEmptyState {
    val message = when (scope) {
        ScheduleScope.MyWeek -> R.string.schedule_my_week_empty
        ScheduleScope.Library -> R.string.schedule_library_empty
        ScheduleScope.All -> if (noEntries) R.string.ui_schedule_is_empty else R.string.ui_no_upcoming_releases_yet
    }
    val action = if (scope == ScheduleScope.All) {
        BrowseEmptyAction(BrowsePlaceholderKind.Schedule, uiText(R.string.ui_refresh), onClick = onAction)
    } else {
        BrowseEmptyAction(BrowsePlaceholderKind.Library, uiText(R.string.browse_show_all), onClick = onAction)
    }
    return BrowseEmptyState(uiText(message), action, uiText(R.string.browse_schedule_failed))
}

@Composable
internal fun BrowseStatus(
    empty: BrowseEmptyState,
    error: String?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    actionModifier: Modifier = Modifier,
) {
    if (error != null) {
        val hint = if (isConnectionLoadError(error)) uiText(R.string.browse_connection_hint)
            else error.takeUnless { it.isBlank() || it == empty.failureTitle }
        BrowsePlaceholder(
            BrowsePlaceholderKind.Failure, empty.failureTitle, uiText(R.string.ui_retry), onRetry,
            modifier, hint, actionModifier,
        )
    } else {
        BrowseEmpty(empty, modifier, actionModifier)
    }
}

@Composable
internal fun BrowseEmpty(empty: BrowseEmptyState, modifier: Modifier, actionModifier: Modifier = Modifier) {
    val action = empty.action
    if (action == null) EmptyPane(empty.message, modifier)
    else BrowsePlaceholder(
        action.kind, empty.message, action.label, action.onClick, modifier, action.hint, actionModifier,
    )
}

@Composable
internal fun EmptyPane(
    message: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
