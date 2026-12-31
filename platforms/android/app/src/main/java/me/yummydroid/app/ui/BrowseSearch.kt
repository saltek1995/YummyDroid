package me.yummydroid.app.ui

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.yummydroid.app.InputAction
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.inputActionForKeyCode
import me.yummydroid.app.ui.theme.YummySpacing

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
    SideEffect { onKeyboardVisibilityChanged(keyboardVisible) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val layout = currentWindowLayout()
    val state = rememberClientSearch(
        query = query,
        catalogSearch = catalogSearch,
        layout = if (layout.phone) SearchLayout.Phone else SearchLayout.Directional,
        onSubmitQuery = onSubmitQuery,
        onDismiss = onDismiss,
        searchHistory = searchHistory,
        onQueryChange = onQueryChange,
        onHistorySelected = onHistorySelected,
        isTelevision = layout.television,
        onExitDown = onExitDown,
        showKeyboard = { keyboardController?.show() },
        hideKeyboard = { keyboardController?.hide() },
    )
    val actions = state.actions
    val launchVoiceSearch = rememberSearchVoiceAction(
        language = LocalUiLanguage.current,
        prompt = uiText(UiStringKey.WhatShouldIFind),
        unavailableMessage = uiText(UiStringKey.VoiceSearchIsNotAvailableOnThisDevice),
        onBeforeLaunch = actions::hideKeyboard,
        onRecognized = state.recognize,
    )
    UiControlEffect(Unit, operation = UiControlOperation.RestoreFocus) {
        delay(80)
        actions.focusInput()
    }
    LaunchedEffect(keyboardDismissRequest) {
        if (keyboardDismissRequest > 0L) actions.hideKeyboard()
    }
    LaunchedEffect(state.visibleHistory) {
        state.focus.retainHistoryIndexWithin(state.visibleHistory.size)
    }
    SearchDialogPanel(state, launchVoiceSearch)
}

private fun searchRemoteInputPolicy(
    state: ClientSearchState,
    onLaunchVoiceSearch: () -> Unit,
): (KeyEvent) -> Boolean {
    val actions = state.actions
    val focusState = state.focus
    val visibleHistory = state.visibleHistory
    val historyFocusRequesters = state.historyFocusRequesters
    val remoteInputExecutor = SearchRemoteInputExecutor(
        visibleHistory = visibleHistory,
        historyFocusRequesters = historyFocusRequesters,
        onFocusInput = { actions.focusInput() },
        onFocusHistoryOrExit = actions::focusHistoryOrExit,
        onExitDown = { actions.exitDownFromSearch() },
        onHideKeyboard = actions::hideKeyboard,
        onFocusMic = { focusState.micFocusRequester.requestFocusSafely() },
        onHistorySelected = state.selectHistory,
        onLaunchVoiceSearch = onLaunchVoiceSearch,
        onSubmitCurrentQuery = actions::submitAndHideKeyboard,
        onFocusClear = { focusState.clearFocusRequester.requestFocusSafely() },
        onClearQuery = actions::clearQuery,
    )
    return { event ->
        if (focusState.auxiliaryFocused || event.type != KeyEventType.KeyDown) false else {
            val command = resolveSearchRemoteInputCommand(
                action = inputActionForKeyCode(event.nativeKeyEvent.keyCode),
                focusedHistoryIndex = focusState.focusedHistoryIndex,
                inputFocused = focusState.inputFocused,
                micFocused = focusState.micFocused,
                visibleHistoryCount = visibleHistory.size,
                historyFocusRequesterCount = historyFocusRequesters.size,
                clearFocused = focusState.clearFocused,
                hasQuery = actions.draft.isNotEmpty(),
            )
            remoteInputExecutor.execute(command)
            command != SearchRemoteInputCommand.None
        }
    }
}

@Composable
private fun SearchDialogPanel(state: ClientSearchState, onLaunchVoiceSearch: () -> Unit) {
    val actions = state.actions
    val inputPolicy = searchRemoteInputPolicy(state, onLaunchVoiceSearch)
    Box(modifier = Modifier.fillMaxSize()) {
        SearchDialogBackdrop(actions::dismissSearch)
        val window = currentWindowSizeDp()
        val short = window.height < 360.dp || (actions.layout == SearchLayout.Phone && window.height < window.width)
        val gutter = if (actions.isTelevision) 40.dp else if (window.width < 320.dp) 6.dp else 16.dp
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
                Column(
                    modifier = Modifier.padding(horizontal = YummySpacing.sm)
                        .dialogVerticalScroll(rememberScrollState())
                        .padding(vertical = if (short) YummySpacing.xxs else YummySpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(YummySpacing.xs),
                ) {
                    ClientSearchForm(
                        state = state,
                        inputModifier = Modifier.navigationFocusTarget(textInput = true),
                        onLaunchVoiceSearch = onLaunchVoiceSearch,
                    )
                }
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
