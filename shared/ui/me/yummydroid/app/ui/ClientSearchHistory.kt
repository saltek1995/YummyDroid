package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceBorder
import me.yummydroid.app.ui.theme.yummySurfaceColor

// A null index removes an entry. Undo restores its position in the original list.
internal val LocalEditSearchHistory = staticCompositionLocalOf<(String, Boolean, Int?) -> Unit> { { _, _, _ -> } }

@Composable
internal fun ClientSearchHistory(state: ClientSearchState) {
    val actions = state.actions
    val focusState = state.focus
    val visibleHistory = state.visibleHistory
    val historyFocusRequesters = state.historyFocusRequesters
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
            inputFocusRequester = if (actions.layout == SearchLayout.Keyboard) FocusRequester.Default
                else focusState.inputFocusRequester,
            onSelect = state.selectHistory,
            phoneLayout = actions.layout == SearchLayout.Phone,
            onRemove = {
                removed = IndexedValue(visibleHistory.indexOf(it), it)
                editHistory(it, actions.catalogSearch, null)
            },
            onAuxiliaryFocus = { focusState.auxiliaryFocused = it },
            onFocusedIndexChange = focusState::setHistoryFocused,
        )
    }
}

@Composable
private fun SearchHistoryDropdown(
    history: List<String>,
    focusRequesters: List<FocusRequester>,
    inputFocusRequester: FocusRequester,
    onSelect: (String) -> Unit,
    phoneLayout: Boolean,
    onFocusedIndexChange: (Int, Boolean) -> Unit,
    onRemove: (String) -> Unit,
    onAuxiliaryFocus: (Boolean) -> Unit,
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
                phoneLayout = phoneLayout,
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
    phoneLayout: Boolean,
    onFocusedIndexChange: (Int, Boolean) -> Unit,
    onRemove: (String) -> Unit,
    onAuxiliaryFocus: (Boolean) -> Unit,
) {
    val removeRequester = remember(query) { FocusRequester() }
    // Both focus targets reveal the entire row, including a two-line query.
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .focusProperties { right = removeRequester }
                .navigationKeyPolicy { event ->
                    event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight &&
                        removeRequester.requestFocusSafely()
                }
                .searchHistoryFocus(index, focusRequesters, inputFocusRequester, onFocusedIndexChange)
                .dpadClickable(YummyRadii.actionShape) { onSelect(query) }
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Search, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                query, maxLines = if (phoneLayout) 2 else 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
            )
        }
        val hint = uiText(R.string.ux_remove_query, query)
        ActionHint(hint) {
            IconButton(
                onClick = { onRemove(query) },
                shape = YummyRadii.actionShape,
                modifier = Modifier.width(48.dp).fillMaxHeight().focusRequester(removeRequester)
                    .focusProperties { left = focusRequesters[index] }
                    .navigationKeyPolicy { event ->
                        event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft &&
                            focusRequesters[index].requestFocusSafely()
                    }
                    .onFocusChanged { onAuxiliaryFocus(it.isFocused) }
                    .focusRing(YummyRadii.actionShape),
            ) {
                Icon(Icons.Default.Clear, hint, Modifier.size(18.dp))
            }
        }
    }
}

private fun Modifier.searchHistoryFocus(
    index: Int,
    focusRequesters: List<FocusRequester>,
    inputFocusRequester: FocusRequester,
    onFocusedIndexChange: (Int, Boolean) -> Unit,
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
