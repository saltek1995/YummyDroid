package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import me.yummydroid.app.AuthUiState
import me.yummydroid.app.LoadState
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.readyDataOrNull

@Composable
internal fun FiltersDialogAccordion(
    filters: BrowseFilters,
    auth: AuthUiState,
    catalogState: LoadState<FilterCatalog>,
    offlineEntries: List<OfflineAnimeEntry>,
    forcedOfflineMode: Boolean,
    onApply: (BrowseFilters) -> Unit,
    onReset: () -> Unit,
    onRetryCatalog: () -> Unit,
    onDismiss: () -> Unit,
    isHistory: Boolean = false,
) {
    key(auth.profile?.id, forcedOfflineMode) {
        CatalogFiltersDialog(
            filters = filters,
            remoteCatalog = catalogState.readyDataOrNull() ?: FilterCatalog.Empty,
            savedEntries = offlineEntries,
            errorMessage = (catalogState as? LoadState.Error)?.message,
            viewer = auth.profile?.id,
            forcedOfflineMode = forcedOfflineMode,
            isHistory = isHistory,
            onApply = onApply,
            onReset = onReset,
            onRequestCatalog = onRetryCatalog,
            onDismiss = onDismiss,
        )
    }
}
