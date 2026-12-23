package me.yummydroid.app.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.yummydroid.app.InputAction
import me.yummydroid.app.R
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.inputActionForKeyCode
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.data.isValidCatalogQuery
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceBorder
import me.yummydroid.app.ui.theme.yummySurfaceColor

// BrowseSearchDialogActions
// null removes an entry. Undo restores its position in the original list.
internal val LocalEditSearchHistory = staticCompositionLocalOf<(String, Boolean, Int?) -> Unit> { { _, _, _ -> } }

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
) {
    fun submitCurrentQuery(): Boolean {
        val submitted = submittedSearchQuery(query(), catalogSearch) ?: return false
        onSubmitQuery(submitted)
        return true
    }

    // History filters live via onQueryChange. Closing is not an explicit submission.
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

// BrowseSearchDialogFocusState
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

@Composable
internal fun rememberSearchDialogFocusState(): SearchDialogFocusState {
    return remember { SearchDialogFocusState() }
}

// BrowseSearchDialogInput
@Composable
internal fun SearchDialogInputRow(
    query: String,
    focusState: SearchDialogFocusState,
    firstHistoryFocusRequester: FocusRequester,
    actions: SearchDialogActions,
    onQueryChange: (String) -> Unit,
    onLaunchVoiceSearch: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(if (currentWindowSizeDp().width < 340.dp) 2.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchDialogMicButton(
            focusState = focusState,
            firstHistoryFocusRequester = firstHistoryFocusRequester,
            actions = actions,
            onClick = onLaunchVoiceSearch,
        )
        SearchDialogQueryField(
            query = query,
            focusState = focusState,
            firstHistoryFocusRequester = firstHistoryFocusRequester,
            actions = actions,
            onQueryChange = onQueryChange,
        )
    }
}

@Composable
private fun SearchDialogMicButton(
    focusState: SearchDialogFocusState,
    firstHistoryFocusRequester: FocusRequester,
    actions: SearchDialogActions,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        shape = YummyRadii.actionShape,
        modifier = Modifier
            .size(if (currentWindowSizeDp().width < 340.dp) 48.dp else 56.dp)
            .focusRequester(focusState.micFocusRequester)
            .focusProperties {
                right = focusState.inputFocusRequester
                down = firstHistoryFocusRequester
            }
            .onFocusChanged { focusState.updateMicFocus(it.hasFocus) }
            .focusRing(YummyRadii.actionShape),
    ) {
        Icon(Icons.Default.Mic, contentDescription = uiText(UiStringKey.VoiceSearch))
    }
}

@Composable
private fun RowScope.SearchDialogQueryField(
    query: String,
    focusState: SearchDialogFocusState,
    firstHistoryFocusRequester: FocusRequester,
    actions: SearchDialogActions,
    onQueryChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        shape = RoundedCornerShape(14.dp),
        leadingIcon = if (query.isNotEmpty() || currentWindowSizeDp().width < 340.dp) null else {
            { Icon(Icons.Default.Search, contentDescription = null) }
        },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(
                    onClick = actions::clearQuery,
                    shape = YummyRadii.actionShape,
                    modifier = Modifier
                        .focusRequester(focusState.clearFocusRequester)
                        .focusProperties {
                            left = focusState.inputFocusRequester
                            down = firstHistoryFocusRequester
                        }
                        .onFocusChanged { focusState.updateClearFocus(it.hasFocus) }
                        .focusRing(YummyRadii.actionShape),
                ) {
                    Icon(Icons.Default.Clear, contentDescription = uiText(UiStringKey.Clear))
                }
            }
        } else null,
        placeholder = { Text(uiText(UiStringKey.FindAnime), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = true,
        supportingText = if (actions.catalogSearch && !isValidCatalogQuery(query)) {
            { Text(uiText(UiStringKey.SearchMinimumLength)) }
        } else null,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Search,
        ),
        keyboardActions = KeyboardActions(onSearch = { actions.submitAndHideKeyboard() }),
        modifier = Modifier.navigationFocusTarget(textInput = true)
            .weight(1f)
            .padding(2.dp)
            .focusRequester(focusState.inputFocusRequester)
            .focusProperties {
                left = focusState.micFocusRequester
                right = if (query.isNotEmpty()) focusState.clearFocusRequester else FocusRequester.Default
                down = firstHistoryFocusRequester
            }
            .onFocusChanged { focusState.updateInputFocus(it.hasFocus) },
    )
}

// BrowseSearchDialogInteraction
@Composable
internal fun SearchDialogInteractionContent(
    query: String,
    isTelevision: Boolean,
    visibleHistory: List<String>,
    historyFocusRequesters: List<FocusRequester>,
    focusState: SearchDialogFocusState,
    actions: SearchDialogActions,
    onQueryChange: (String) -> Unit,
    onHistorySelected: (String) -> Unit,
    onLaunchVoiceSearch: () -> Unit,
) {
    val remoteInputExecutor = SearchRemoteInputExecutor(
        visibleHistory = visibleHistory,
        historyFocusRequesters = historyFocusRequesters,
        onFocusInput = { actions.focusInput() },
        onFocusHistoryOrExit = actions::focusHistoryOrExit,
        onExitDown = { actions.exitDownFromSearch() },
        onHideKeyboard = actions::hideKeyboard,
        onFocusMic = { focusState.micFocusRequester.requestFocusSafely() },
        onHistorySelected = { onHistorySelected(it); actions.finishSearch() },
        onLaunchVoiceSearch = onLaunchVoiceSearch,
        onSubmitCurrentQuery = actions::submitAndHideKeyboard,
        onFocusClear = { focusState.clearFocusRequester.requestFocusSafely() },
        onClearQuery = actions::clearQuery,
    )
    SearchDialogPanel(
        inputPolicy = { event ->
            if (focusState.auxiliaryFocused || event.type != KeyEventType.KeyDown) false else {
                val command = resolveSearchRemoteInputCommand(
                    action = inputActionForKeyCode(event.nativeKeyEvent.keyCode),
                    focusedHistoryIndex = focusState.focusedHistoryIndex,
                    inputFocused = focusState.inputFocused,
                    micFocused = focusState.micFocused,
                    visibleHistoryCount = visibleHistory.size,
                    historyFocusRequesterCount = historyFocusRequesters.size,
                    clearFocused = focusState.clearFocused,
                    hasQuery = query.isNotEmpty(),
                )
                remoteInputExecutor.execute(command)
                command != SearchRemoteInputCommand.None
            }
        },
        query = query,
        isTelevision = isTelevision,
        visibleHistory = visibleHistory,
        historyFocusRequesters = historyFocusRequesters,
        focusState = focusState,
        actions = actions,
        onQueryChange = onQueryChange,
        onHistorySelected = { historyQuery ->
            onHistorySelected(historyQuery)
            actions.finishSearch()
        },
        onLaunchVoiceSearch = onLaunchVoiceSearch,
    )
}

// BrowseSearchDialogLifecycle
@Composable
internal fun SearchDialogLifecycleEffects(
    keyboardDismissRequest: Long,
    visibleHistory: List<String>,
    focusState: SearchDialogFocusState,
    onFocusInput: () -> Unit,
    onHideKeyboard: () -> Unit,
) {
    UiControlEffect(Unit, operation = UiControlOperation.RestoreFocus) {
        delay(80)
        onFocusInput()
    }
    LaunchedEffect(keyboardDismissRequest) {
        if (keyboardDismissRequest > 0L) onHideKeyboard()
    }
    LaunchedEffect(visibleHistory) {
        focusState.retainHistoryIndexWithin(visibleHistory.size)
    }
}

// BrowseSearchDialogPanel
@Composable
internal fun SearchDialogPanel(
    inputPolicy: (KeyEvent) -> Boolean,
    query: String,
    isTelevision: Boolean,
    visibleHistory: List<String>,
    historyFocusRequesters: List<FocusRequester>,
    focusState: SearchDialogFocusState,
    actions: SearchDialogActions,
    onQueryChange: (String) -> Unit,
    onHistorySelected: (String) -> Unit,
    onLaunchVoiceSearch: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        SearchDialogBackdrop(actions::dismissSearch)
        val window = currentWindowSizeDp()
        val short = window.height < 360.dp
        val gutter = if (isTelevision) 40.dp else if (window.width < 320.dp) 6.dp else 16.dp
        val margin = maxOf(gutter, (window.width - 680.dp) / 2)
        val top = if (short) 0.dp else 12.dp
        val camera = currentTopCutout(top, top + 64.dp)
            ?.takeIf { it.left < window.width - margin && it.right > margin }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .systemBarsPadding().imePadding()
                .padding(start = gutter, end = gutter, top = camera?.bottom ?: top,
                    bottom = if (short) 0.dp else 22.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
                    .yummyDialogMotion()
                    .navigationKeyPolicy(inputPolicy),
                color = ShelfPanelColor,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = ShelfPanelShape,
                border = ShelfPanelBorder,
                shadowElevation = 10.dp,
            ) {
                SearchDialogPanelContent(
                    query = query,
                    visibleHistory = visibleHistory,
                    historyFocusRequesters = historyFocusRequesters,
                    focusState = focusState,
                    actions = actions,
                    onQueryChange = onQueryChange,
                    onHistorySelected = onHistorySelected,
                    onLaunchVoiceSearch = onLaunchVoiceSearch,
                )
            }
        }
    }
}

@Composable
private fun SearchDialogBackdrop(onDismiss: () -> Unit) {
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.60f))
            .pointerInput(Unit) { detectTapGestures { currentOnDismiss() } },
    )
}

// BrowseSearchDialogPanelContent
@Composable
internal fun SearchDialogPanelContent(
    query: String,
    visibleHistory: List<String>,
    historyFocusRequesters: List<FocusRequester>,
    focusState: SearchDialogFocusState,
    actions: SearchDialogActions,
    onQueryChange: (String) -> Unit,
    onHistorySelected: (String) -> Unit,
    onLaunchVoiceSearch: () -> Unit,
) {
    val firstHistoryFocusRequester = historyFocusRequesters.firstOrNull() ?: FocusRequester.Default
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState())
            .padding(if (currentWindowSizeDp().height < 360.dp) 2.dp else YummySpacing.sm),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
    ) {
        SearchDialogInputRow(
            query = query,
            focusState = focusState,
            firstHistoryFocusRequester = firstHistoryFocusRequester,
            actions = actions,
            onQueryChange = onQueryChange,
            onLaunchVoiceSearch = onLaunchVoiceSearch,
        )
        val editHistory = LocalEditSearchHistory.current
        var removed by remember { mutableStateOf<IndexedValue<String>?>(null) }
        val undoFocus = remember { FocusRequester() }
        LaunchedEffect(removed) {
            if (actions.isTelevision && removed != null) undoFocus.requestFocusSafely()
        }
        removed?.let { (index, queryToRestore) ->
            DialogActionButton(
                text = uiText(R.string.ux_undo) + " · " + queryToRestore,
                onClick = {
                    editHistory(queryToRestore, actions.catalogSearch, index)
                    removed = null
                    actions.focusInput()
                },
                modifier = Modifier.focusRequester(undoFocus)
                    .onFocusChanged { focusState.auxiliaryFocused = it.isFocused },
                compact = true,
            )
        }
        if (visibleHistory.isNotEmpty()) {
            SearchHistoryDropdown(
                history = visibleHistory,
                focusRequesters = historyFocusRequesters,
                inputFocusRequester = focusState.inputFocusRequester,
                onSelect = onHistorySelected,
                onRemove = {
                    removed = IndexedValue(visibleHistory.indexOf(it), it)
                    editHistory(it, actions.catalogSearch, null)
                },
                onAuxiliaryFocus = { focusState.auxiliaryFocused = it },
                onFocusedIndexChange = focusState::setHistoryFocused,
                onFocusInput = actions::focusInput,
                onExitDown = actions::exitDownFromSearch,
            )
        }
    }
}

// BrowseSearchDialogRuntime
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchDialog(
    query: String,
    catalogSearch: Boolean = true,
    searchHistory: List<String> = emptyList(),
    keyboardDismissRequest: Long = 0L,
    onKeyboardVisibilityChanged: (Boolean) -> Unit = {},
    onQueryChange: (String) -> Unit,
    onSubmitQuery: (String) -> Unit = {},
    onHistorySelected: (String) -> Unit = {},
    onDismiss: () -> Unit,
    onExitDown: () -> Unit = onDismiss,
) {
    val keyboardVisible = WindowInsets.isImeVisible
    var draftQuery by remember(query) { mutableStateOf(query) }
    SideEffect { onKeyboardVisibilityChanged(keyboardVisible) }
    val configuration = LocalConfiguration.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusState = rememberSearchDialogFocusState()
    val isTelevision = remember(configuration.uiMode) {
        val uiMode = configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        uiMode == Configuration.UI_MODE_TYPE_TELEVISION
    }
    val visibleHistory = remember(query, searchHistory) {
        visibleSearchHistory(searchHistory)
    }
    val historyFocusRequesters = remember(visibleHistory) {
        visibleHistory.map { FocusRequester() }
    }
    val actions = SearchDialogActions(
        query = { draftQuery },
        isTelevision = isTelevision,
        inputFocusRequester = focusState.inputFocusRequester,
        historyFocusRequesters = historyFocusRequesters,
        showKeyboard = { keyboardController?.show() },
        hideKeyboardAction = { keyboardController?.hide() },
        onSubmitQuery = onSubmitQuery,
        onDismiss = onDismiss,
        onExitDown = onExitDown,
        catalogSearch = catalogSearch,
        onClearQuery = {
            draftQuery = ""
            onQueryChange("")
        },
    )
    val launchVoiceSearch = rememberSearchVoiceAction(
        language = LocalUiLanguage.current,
        prompt = uiText(UiStringKey.WhatShouldIFind),
        unavailableMessage = uiText(UiStringKey.VoiceSearchIsNotAvailableOnThisDevice),
        onBeforeLaunch = actions::hideKeyboard,
        onRecognized = { recognizedText ->
            draftQuery = recognizedText
            submittedSearchQuery(recognizedText, catalogSearch)?.let { submitted ->
                onSubmitQuery(submitted)
                actions.finishSearch()
            }
        },
    )

    SearchDialogLifecycleEffects(
        keyboardDismissRequest = keyboardDismissRequest,
        visibleHistory = visibleHistory,
        focusState = focusState,
        onFocusInput = actions::focusInput,
        onHideKeyboard = actions::hideKeyboard,
    )
    SearchDialogInteractionContent(
        query = draftQuery,
        isTelevision = isTelevision,
        visibleHistory = visibleHistory,
        historyFocusRequesters = historyFocusRequesters,
        focusState = focusState,
        actions = actions,
        onQueryChange = {
            draftQuery = it
            if (!catalogSearch) onQueryChange(it)
        },
        onHistorySelected = { selected ->
            draftQuery = selected
            onHistorySelected(selected)
        },
        onLaunchVoiceSearch = launchVoiceSearch,
    )
}

// BrowseSearchHistoryDropdown
@Composable
internal fun SearchHistoryDropdown(
    history: List<String>,
    focusRequesters: List<FocusRequester>,
    inputFocusRequester: FocusRequester,
    onSelect: (String) -> Unit,
    onFocusedIndexChange: (Int, Boolean) -> Unit,
    onFocusInput: () -> Boolean,
    onExitDown: () -> Boolean,
    onRemove: (String) -> Unit = {},
    onAuxiliaryFocus: (Boolean) -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(YummyRadii.smallShape)
            .background(yummySurfaceColor(YummySurfaceRole.Panel))
            .border(yummySurfaceBorder(YummySurfaceRole.Panel), YummyRadii.smallShape),
    ) {
        history.forEachIndexed { index, historyQuery ->
            if (index > 0) SearchHistoryDivider()
            SearchHistoryRow(
                query = historyQuery,
                index = index,
                focusRequesters = focusRequesters,
                inputFocusRequester = inputFocusRequester,
                onSelect = onSelect,
                onFocusedIndexChange = onFocusedIndexChange,
                onFocusInput = onFocusInput,
                onExitDown = onExitDown,
                onRemove = onRemove,
                onAuxiliaryFocus = onAuxiliaryFocus,
            )
        }
    }
}

@Composable
private fun SearchHistoryDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.14f)),
    )
}

@Composable
private fun SearchHistoryRow(
    query: String,
    index: Int,
    focusRequesters: List<FocusRequester>,
    inputFocusRequester: FocusRequester,
    onSelect: (String) -> Unit,
    onFocusedIndexChange: (Int, Boolean) -> Unit,
    onFocusInput: () -> Boolean,
    onExitDown: () -> Boolean,
    onRemove: (String) -> Unit = {},
    onAuxiliaryFocus: (Boolean) -> Unit = {},
) {
    val removeRequester = remember(query) { FocusRequester() }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .focusProperties { right = removeRequester }
                .navigationKeyPolicy { event ->
                    event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight &&
                        removeRequester.requestFocusSafely()
                }
                .searchHistoryFocus(index, focusRequesters, inputFocusRequester, onFocusedIndexChange, onFocusInput, onExitDown)
                .dpadClickable(YummyRadii.actionShape) { onSelect(query) }
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Search, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(query, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        }
        IconButton(
            onClick = { onRemove(query) },
            shape = YummyRadii.actionShape,
            modifier = Modifier.focusRequester(removeRequester)
                .focusProperties { left = focusRequesters[index] }
                .navigationKeyPolicy { event ->
                    event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft &&
                        focusRequesters[index].requestFocusSafely()
                }
                .onFocusChanged { onAuxiliaryFocus(it.isFocused) }
                .focusRing(YummyRadii.actionShape),
        ) {
            Icon(Icons.Default.Clear, uiText(R.string.ux_remove_query, query), Modifier.size(18.dp))
        }
    }
}

private fun Modifier.searchHistoryFocus(
    index: Int,
    focusRequesters: List<FocusRequester>,
    inputFocusRequester: FocusRequester,
    onFocusedIndexChange: (Int, Boolean) -> Unit,
    onFocusInput: () -> Boolean,
    onExitDown: () -> Boolean,
): Modifier {
    return focusRequester(focusRequesters.getOrElse(index) { FocusRequester.Default })
        .focusProperties {
            up = if (index == 0) inputFocusRequester else focusRequesters[index - 1]
            down = focusRequesters.getOrElse(index + 1) { FocusRequester.Default }
        }
        .onFocusChanged { state ->
            onFocusedIndexChange(index, state.isFocused || state.hasFocus)
        }

}

internal fun visibleSearchHistory(searchHistory: List<String>): List<String> = searchHistory.take(6)

internal fun submittedSearchQuery(query: String, catalogSearch: Boolean = true): String? {
    if (!catalogSearch) return query.trim().takeIf { it.isNotBlank() }
    // The catalog submits its raw draft; an empty value removes only q.
    return query.takeIf(::isValidCatalogQuery)
}

// BrowseSearchRemoteInputPolicy
internal sealed interface SearchRemoteInputCommand {
    data object None : SearchRemoteInputCommand
    data object FocusInput : SearchRemoteInputCommand
    data object FocusHistoryOrExit : SearchRemoteInputCommand
    data object ExitDown : SearchRemoteInputCommand
    data object FocusMic : SearchRemoteInputCommand
    data object LaunchVoiceSearch : SearchRemoteInputCommand
    data object SubmitCurrentQuery : SearchRemoteInputCommand
    data object FocusClear : SearchRemoteInputCommand
    data object ClearQuery : SearchRemoteInputCommand
    data class FocusHistory(val index: Int, val hideKeyboard: Boolean) : SearchRemoteInputCommand
    data class SelectHistory(val index: Int) : SearchRemoteInputCommand
}

private class SearchRemoteInputExecutor(
    private val visibleHistory: List<String>,
    private val historyFocusRequesters: List<FocusRequester>,
    private val onFocusInput: () -> Unit,
    private val onFocusHistoryOrExit: () -> Boolean,
    private val onExitDown: () -> Unit,
    private val onHideKeyboard: () -> Unit,
    private val onFocusMic: () -> Unit,
    private val onHistorySelected: (String) -> Unit,
    private val onLaunchVoiceSearch: () -> Unit,
    private val onSubmitCurrentQuery: () -> Unit,
    private val onFocusClear: () -> Unit,
    private val onClearQuery: () -> Unit,
) {
    fun execute(command: SearchRemoteInputCommand) {
        when (command) {
            SearchRemoteInputCommand.None -> Unit
            SearchRemoteInputCommand.FocusInput -> onFocusInput()
            SearchRemoteInputCommand.FocusHistoryOrExit -> onFocusHistoryOrExit()
            SearchRemoteInputCommand.ExitDown -> onExitDown()
            SearchRemoteInputCommand.FocusMic -> onFocusMic()
            SearchRemoteInputCommand.LaunchVoiceSearch -> onLaunchVoiceSearch()
            SearchRemoteInputCommand.SubmitCurrentQuery -> submitCurrentQuery()
            SearchRemoteInputCommand.FocusClear -> onFocusClear()
            SearchRemoteInputCommand.ClearQuery -> onClearQuery()
            is SearchRemoteInputCommand.FocusHistory -> focusHistory(command)
            is SearchRemoteInputCommand.SelectHistory -> selectHistory(command)
        }
    }

    private fun submitCurrentQuery() {
        onSubmitCurrentQuery()
    }

    private fun focusHistory(command: SearchRemoteInputCommand.FocusHistory) {
        if (command.hideKeyboard) onHideKeyboard()
        historyFocusRequesters.getOrNull(command.index)?.requestFocusSafely()
    }

    private fun selectHistory(command: SearchRemoteInputCommand.SelectHistory) {
        onHistorySelected(visibleHistory[command.index])
    }
}

internal fun resolveSearchRemoteInputCommand(
    action: InputAction?,
    focusedHistoryIndex: Int,
    visibleHistoryCount: Int,
    historyFocusRequesterCount: Int,
    inputFocused: Boolean,
    micFocused: Boolean,
    clearFocused: Boolean = false,
    hasQuery: Boolean = false,
): SearchRemoteInputCommand = when (action) {
    InputAction.Up -> resolveSearchUpCommand(focusedHistoryIndex, inputFocused, micFocused)
    InputAction.Down -> resolveSearchDownCommand(focusedHistoryIndex, historyFocusRequesterCount)
    InputAction.Left -> if (clearFocused) SearchRemoteInputCommand.FocusInput
        else resolveSearchLeftCommand(focusedHistoryIndex, inputFocused, micFocused)
    InputAction.Right -> when {
        micFocused -> SearchRemoteInputCommand.FocusInput
        inputFocused && !clearFocused && hasQuery -> SearchRemoteInputCommand.FocusClear
        else -> SearchRemoteInputCommand.None
    }
    InputAction.Confirm -> if (clearFocused) SearchRemoteInputCommand.ClearQuery else resolveSearchConfirmCommand(
        focusedHistoryIndex = focusedHistoryIndex,
        visibleHistoryCount = visibleHistoryCount,
        inputFocused = inputFocused,
        micFocused = micFocused,
    )
    InputAction.Play,
    InputAction.Pause,
    InputAction.PlayPause,
    InputAction.PreviousEpisode,
    InputAction.NextEpisode,
    InputAction.Back,
    null -> SearchRemoteInputCommand.None
}

private fun resolveSearchUpCommand(
    focusedHistoryIndex: Int,
    inputFocused: Boolean,
    micFocused: Boolean,
): SearchRemoteInputCommand {
    return when {
        focusedHistoryIndex > 0 -> SearchRemoteInputCommand.FocusHistory(
            index = focusedHistoryIndex - 1,
            hideKeyboard = false,
        )
        focusedHistoryIndex == 0 -> SearchRemoteInputCommand.FocusInput
        !inputFocused && !micFocused -> SearchRemoteInputCommand.FocusInput
        else -> SearchRemoteInputCommand.None
    }
}

private fun resolveSearchDownCommand(
    focusedHistoryIndex: Int,
    historyFocusRequesterCount: Int,
): SearchRemoteInputCommand {
    return when {
        focusedHistoryIndex < 0 -> SearchRemoteInputCommand.FocusHistoryOrExit
        focusedHistoryIndex + 1 >= historyFocusRequesterCount -> SearchRemoteInputCommand.ExitDown
        else -> SearchRemoteInputCommand.FocusHistory(
            index = focusedHistoryIndex + 1,
            hideKeyboard = true,
        )
    }
}

private fun resolveSearchLeftCommand(
    focusedHistoryIndex: Int,
    inputFocused: Boolean,
    micFocused: Boolean,
): SearchRemoteInputCommand {
    return when {
        inputFocused -> SearchRemoteInputCommand.FocusMic
        !micFocused && focusedHistoryIndex < 0 -> SearchRemoteInputCommand.FocusMic
        else -> SearchRemoteInputCommand.None
    }
}

private fun resolveSearchConfirmCommand(
    focusedHistoryIndex: Int,
    visibleHistoryCount: Int,
    inputFocused: Boolean,
    micFocused: Boolean,
): SearchRemoteInputCommand {
    return when {
        focusedHistoryIndex in 0 until visibleHistoryCount -> {
            SearchRemoteInputCommand.SelectHistory(focusedHistoryIndex)
        }
        micFocused -> SearchRemoteInputCommand.LaunchVoiceSearch
        inputFocused -> SearchRemoteInputCommand.SubmitCurrentQuery
        else -> SearchRemoteInputCommand.FocusInput
    }
}

// BrowseSearchVoiceAction
@Composable
internal fun rememberSearchVoiceAction(
    language: ContentLanguage,
    prompt: String,
    unavailableMessage: String,
    onBeforeLaunch: () -> Unit,
    onRecognized: (String) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val recognizedText = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (recognizedText.isNotBlank()) {
                onRecognized(recognizedText)
            }
        }
    }
    return {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.voiceRecognizerTag())
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        }
        onBeforeLaunch()
        if (!tryLaunchVoiceSearch { launcher.launch(intent) }) {
            Toast.makeText(context, unavailableMessage, Toast.LENGTH_SHORT).show()
        }
    }
}

// A recognizer can be missing, disabled by device policy, or fail during activity launch.
internal inline fun tryLaunchVoiceSearch(launch: () -> Unit): Boolean = try {
    launch()
    true
} catch (cancelled: kotlinx.coroutines.CancellationException) {
    throw cancelled
} catch (_: RuntimeException) {
    false
}
