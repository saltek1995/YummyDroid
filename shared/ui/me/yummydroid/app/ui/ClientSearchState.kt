package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import me.yummydroid.app.data.isValidCatalogQuery

internal enum class SearchLayout { Phone, Directional, Keyboard }

internal fun visibleSearchHistory(searchHistory: List<String>): List<String> = searchHistory.take(6)

internal fun submittedSearchQuery(
    query: String,
    catalogSearch: Boolean = true,
    layout: SearchLayout = SearchLayout.Directional,
): String? {
    if (catalogSearch && !isValidCatalogQuery(query)) return null
    // A keyboard dialog stages both filters and can apply an empty draft to reset either.
    if (layout == SearchLayout.Keyboard) return query.trim()
    // Live history has already cleared the filter. Only nonempty confirmations enter recents.
    return if (catalogSearch) query else query.trim().takeIf { it.isNotEmpty() }
}

internal class ClientSearchState(
    val actions: SearchDialogActions,
    val focus: SearchDialogFocusState,
    val visibleHistory: List<String>,
    val historyFocusRequesters: List<FocusRequester>,
    val edit: (String) -> Unit,
    val selectHistory: (String) -> Unit,
    val recognize: (String) -> Unit,
)

@Composable
internal fun rememberClientSearch(
    query: String,
    catalogSearch: Boolean,
    layout: SearchLayout,
    onSubmitQuery: (String) -> Unit,
    onDismiss: () -> Unit,
    searchHistory: List<String> = emptyList(),
    onQueryChange: (String) -> Unit = {},
    onHistorySelected: (String) -> Unit = onSubmitQuery,
    isTelevision: Boolean = false,
    onExitDown: () -> Unit = onDismiss,
    showKeyboard: () -> Unit = {},
    hideKeyboard: () -> Unit = {},
): ClientSearchState {
    var draft by remember(query, catalogSearch) { mutableStateOf(query) }
    val focus = remember { SearchDialogFocusState() }
    val visibleHistory = remember(searchHistory) { visibleSearchHistory(searchHistory) }
    val historyFocus = remember(visibleHistory) { visibleHistory.map { FocusRequester() } }
    val liveHistory = !catalogSearch && layout != SearchLayout.Keyboard
    val actions = SearchDialogActions(
        query = { draft },
        isTelevision = isTelevision,
        inputFocusRequester = focus.inputFocusRequester,
        historyFocusRequesters = historyFocus,
        showKeyboard = showKeyboard,
        hideKeyboardAction = hideKeyboard,
        onSubmitQuery = onSubmitQuery,
        onDismiss = onDismiss,
        onExitDown = onExitDown,
        catalogSearch = catalogSearch,
        layout = layout,
        onClearQuery = {
            draft = ""
            if (liveHistory || layout == SearchLayout.Directional) onQueryChange("")
        },
    )
    return ClientSearchState(
        actions = actions,
        focus = focus,
        visibleHistory = visibleHistory,
        historyFocusRequesters = historyFocus,
        edit = {
            draft = it
            if (liveHistory) onQueryChange(it)
        },
        selectHistory = {
            draft = it
            onHistorySelected(it)
            actions.finishSearch()
        },
        recognize = {
            draft = it
            actions.submitAndHideKeyboard()
        },
    )
}

internal class SearchDialogActions(
    private val query: () -> String,
    val isTelevision: Boolean,
    private val inputFocusRequester: FocusRequester,
    private val historyFocusRequesters: List<FocusRequester>,
    private val showKeyboard: () -> Unit,
    private val hideKeyboardAction: () -> Unit,
    private val onSubmitQuery: (String) -> Unit,
    private val onDismiss: () -> Unit,
    private val onExitDown: () -> Unit,
    val catalogSearch: Boolean = true,
    private val onClearQuery: () -> Unit = {},
    val layout: SearchLayout = SearchLayout.Directional,
) {
    val draft get() = query()
    val submittedQuery get() = submittedSearchQuery(draft, catalogSearch, layout)

    fun submitCurrentQuery(): Boolean {
        val submitted = submittedQuery ?: return false
        onSubmitQuery(submitted)
        return true
    }

    // Dismiss never commits a draft or records a live filter as a search.
    fun dismissSearch() {
        hideKeyboard()
        onDismiss()
    }

    fun exitDownFromSearch(): Boolean {
        hideKeyboard()
        onExitDown()
        return true
    }

    fun focusInput(): Boolean {
        val focusMoved = inputFocusRequester.requestFocusSafely()
        if (!isTelevision) showKeyboard()
        return focusMoved
    }

    fun focusHistoryOrExit(): Boolean {
        val firstHistoryFocus = historyFocusRequesters.firstOrNull()
        return if (firstHistoryFocus == null) {
            exitDownFromSearch()
        } else {
            hideKeyboard()
            firstHistoryFocus.requestFocusSafely()
        }
    }

    fun submitAndHideKeyboard() {
        if (submitCurrentQuery()) finishSearch()
    }

    fun finishSearch() {
        hideKeyboard()
        if (isTelevision) onExitDown() else onDismiss()
    }

    fun clearQuery() {
        onClearQuery()
        focusInput()
    }

    fun hideKeyboard() {
        hideKeyboardAction()
    }
}

internal class SearchDialogFocusState {
    val inputFocusRequester = FocusRequester()
    val micFocusRequester = FocusRequester()
    val clearFocusRequester = FocusRequester()

    var auxiliaryFocused by mutableStateOf(false)
    var inputFocused by mutableStateOf(false)
        private set
    var micFocused by mutableStateOf(false)
        private set
    var clearFocused by mutableStateOf(false)
        private set
    var focusedHistoryIndex by mutableIntStateOf(-1)
        private set

    fun updateInputFocus(focused: Boolean) {
        inputFocused = focused
        if (focused) focusedHistoryIndex = -1
    }

    fun updateMicFocus(focused: Boolean) {
        micFocused = focused
        if (focused) focusedHistoryIndex = -1
    }

    fun updateClearFocus(focused: Boolean) {
        clearFocused = focused
        if (focused) focusedHistoryIndex = -1
    }

    fun setHistoryFocused(index: Int, focused: Boolean) {
        if (focused) {
            focusedHistoryIndex = index
        } else if (focusedHistoryIndex == index) {
            focusedHistoryIndex = -1
        }
    }

    fun retainHistoryIndexWithin(size: Int) {
        if (focusedHistoryIndex >= size) focusedHistoryIndex = -1
    }
}
