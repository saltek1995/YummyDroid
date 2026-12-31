package me.yummydroid.app.ui

import me.yummydroid.app.data.OfflineAnimeEntry
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.R
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.FilterCatalog
import me.yummydroid.app.data.FilterOption
import me.yummydroid.app.data.YummyAnimeApi

internal fun desktopSearchQuery(query: String, history: Boolean = false): String? =
    submittedSearchQuery(query, catalogSearch = !history, layout = SearchLayout.Keyboard)

@Composable
internal fun DesktopSearch(
    query: String,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit,
    history: Boolean = false,
    searchHistory: List<String> = emptyList(),
) {
    val state = rememberClientSearch(
        query = query,
        searchHistory = searchHistory,
        catalogSearch = !history,
        layout = SearchLayout.Keyboard,
        onSubmitQuery = onApply,
        onDismiss = onDismiss,
    )
    val title = uiText(if (history) R.string.search_in_history else R.string.ui_search)
    DesktopDialog(
        title, state.actions::dismissSearch, maxPanelWidth = 460.dp,
        bodyModifier = Modifier.dialogVerticalScroll(rememberScrollState()),
    ) {
        ClientSearchForm(
            state = state,
            inputModifier = Modifier.onPreviewKeyEvent {
                if (state.focus.clearFocused || (it.key != Key.Enter && it.key != Key.NumPadEnter)) false else {
                    if (it.type == KeyEventType.KeyDown) state.actions.submitAndHideKeyboard()
                    true
                }
            },
        )
        LaunchedEffect(Unit) { state.actions.focusInput() }
    }
}

@Composable
internal fun DesktopFilters(
    api: YummyAnimeApi,
    filters: BrowseFilters,
    onApply: (BrowseFilters) -> Unit,
    onDismiss: () -> Unit,
    genreTags: List<FilterOption> = emptyList(),
    history: Boolean = false,
    saved: suspend () -> List<OfflineAnimeEntry> = { emptyList() },
) {
    var catalog by remember(api) { mutableStateOf<FilterCatalog?>(null) }
    var attempt by remember(api) { mutableIntStateOf(0) }
    var failed by remember(api) { mutableStateOf(false) }
    val owner = LocalViewerId.current
    var entries by remember(owner) { mutableStateOf(emptyList<OfflineAnimeEntry>()) }
    LaunchedEffect(owner) { entries = saved() }
    LaunchedEffect(api, attempt) {
        if (attempt == 0) return@LaunchedEffect
        failed = false
        try {
            catalog = withContext(Dispatchers.IO) { api.getFilterCatalog() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    key(api) {
        CatalogFiltersDialog(
            filters = filters,
            remoteCatalog = catalog,
            savedEntries = entries,
            errorMessage = if (failed) uiText(R.string.filter_catalog_failed) else null,
            genreTags = genreTags,
            isHistory = history,
            viewer = owner,
            loadOnDemand = true,
            onApply = onApply,
            onReset = { onApply(BrowseFilters()) },
            onRequestCatalog = { if (attempt == 0 || failed) attempt++ },
            onDismiss = onDismiss,
        )
    }
}
