package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii

@Composable
internal fun ClientSearchForm(
    state: ClientSearchState,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    onLaunchVoiceSearch: (() -> Unit)? = null,
) {
    val actions = state.actions
    val focus = state.focus
    val keyboard = actions.layout == SearchLayout.Keyboard
    val narrow = currentWindowSizeDp().width < 340.dp
    // On desktop, arrows visit the action buttons between the field and the history.
    val firstHistory = if (keyboard) FocusRequester.Default
        else state.historyFocusRequesters.firstOrNull() ?: FocusRequester.Default
    val query = actions.draft
    val submitted = actions.submittedQuery
    val invalid = actions.catalogSearch && submitted == null

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(if (narrow) 2.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onLaunchVoiceSearch != null) {
            val hint = uiText(R.string.ui_voice_search)
            ActionHint(hint) {
                IconButton(
                    onClick = onLaunchVoiceSearch,
                    shape = YummyRadii.actionShape,
                    modifier = Modifier.size(if (narrow) 48.dp else 56.dp)
                        .focusRequester(focus.micFocusRequester)
                        .focusProperties {
                            right = focus.inputFocusRequester
                            down = firstHistory
                        }
                        .onFocusChanged { focus.updateMicFocus(it.hasFocus) }
                        .focusRing(YummyRadii.actionShape),
                ) {
                    Icon(Icons.Default.Mic, contentDescription = hint)
                }
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = state.edit,
            shape = YummyRadii.actionShape,
            colors = shelfFieldColors(),
            leadingIcon = if (query.isEmpty() && actions.layout == SearchLayout.Directional && !narrow) {
                { Icon(Icons.Default.Search, contentDescription = null) }
            } else null,
            trailingIcon = if (query.isEmpty()) null else {
                { SearchClearButton(state, firstHistory) }
            },
            placeholder = {
                Text(
                    uiText(if (keyboard && !actions.catalogSearch) R.string.search_in_history else R.string.ui_find_anime),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            },
            singleLine = true,
            isError = keyboard && invalid,
            supportingText = if (invalid) {
                { Text(uiText(R.string.ui_search_minimum_length)) }
            } else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { actions.submitAndHideKeyboard() }),
            modifier = inputModifier.weight(1f)
                .padding(if (keyboard) 0.dp else 2.dp)
                .focusRequester(focus.inputFocusRequester)
                .focusProperties {
                    if (onLaunchVoiceSearch != null) left = focus.micFocusRequester
                    if (query.isNotEmpty() && !keyboard) right = focus.clearFocusRequester
                    down = firstHistory
                }
                .onFocusChanged { focus.updateInputFocus(it.hasFocus) },
        )
    }
    if (actions.layout != SearchLayout.Directional) SearchActions(state, submitted)
    ClientSearchHistory(state)
}

@Composable
private fun SearchClearButton(state: ClientSearchState, firstHistory: FocusRequester) {
    val focus = state.focus
    val label = uiText(R.string.ui_clear)
    val modifier = Modifier.focusRequester(focus.clearFocusRequester)
        .focusProperties {
            left = focus.inputFocusRequester
            down = firstHistory
        }
        .onFocusChanged { focus.updateClearFocus(it.hasFocus) }
    FieldAction(Icons.Default.Clear, label, state.actions::clearQuery, modifier)
}

@Composable
private fun SearchActions(state: ClientSearchState, submitted: String?) {
    val actions = state.actions
    val compact = actions.layout == SearchLayout.Phone
    val submitLabel = when {
        compact -> R.string.ui_search
        submitted == "" -> R.string.ui_reset
        else -> R.string.people_find
    }
    DialogActionGroup {
        val button = Modifier.onFocusChanged { state.focus.auxiliaryFocused = it.isFocused }
        if (actions.catalogSearch || !compact) {
            DialogActionButton(
                text = uiText(R.string.ui_cancel),
                onClick = actions::dismissSearch,
                modifier = button,
                compact = compact,
            )
        }
        DialogActionButton(
            text = uiText(submitLabel),
            onClick = actions::submitAndHideKeyboard,
            enabled = submitted != null,
            modifier = button.semantics(mergeDescendants = true) {
                role = Role.Button
                if (submitted == null) disabled()
            },
            compact = compact,
            primary = true,
        )
    }
}
