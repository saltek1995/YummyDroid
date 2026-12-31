package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

// Keep the request with its owner even when a confirmation closes before the reply.
internal class ReadingOperation<T : Any>(private val scope: CoroutineScope) {
    var pending by mutableStateOf<T?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    fun clearFailure() {
        failed = false
    }

    fun run(value: T, request: suspend () -> Unit) {
        if (pending != null) return
        pending = value
        failed = false
        scope.launch {
            try {
                request()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                pending = null
            }
        }
    }
}

@Composable
internal fun <T : Any> rememberReadingOperation(): ReadingOperation<T> {
    val scope = rememberCoroutineScope()
    return remember(scope) { ReadingOperation(scope) }
}

@Composable
internal fun ReadingError(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun ReadingTextField(
    text: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
    label: String,
    saving: Boolean,
    isError: Boolean,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
    review: Boolean = false,
) {
    val short = currentWindowSizeDp().height < 550.dp
    OutlinedTextField(
        value = text, onValueChange = onChange, enabled = !saving,
        colors = shelfFieldColors(),
        label = { Text(label) }, isError = isError,
        shape = YummyRadii.actionShape,
        singleLine = singleLine,
        minLines = if (singleLine) 1 else if (short) 3 else 4,
        maxLines = when {
            singleLine -> 1
            review -> if (short) 5 else 10
            short -> 4
            else -> 8
        },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = if (singleLine) ImeAction.Next else ImeAction.Default,
        ),
        modifier = modifier.fillMaxWidth().padding(1.dp).navigationFocusTarget(enabled = !saving, textInput = true),
    )
}

private enum class ReadingEditorPrompt { Submit, Discard }

@Composable
internal fun ReadingEditorDialog(
    title: String, submit: String, prompt: String, failure: String,
    creating: Boolean, changed: Boolean, valid: Boolean, replacesFormatting: Boolean,
    onDismiss: () -> Unit, save: suspend () -> Unit,
    searching: Boolean = false,
    fields: @Composable (saving: Boolean) -> Unit,
) {
    val operation = rememberReadingOperation<Unit>()
    val saving = operation.pending != null
    val scroll = rememberScrollState()
    var confirmation by remember { mutableStateOf<ReadingEditorPrompt?>(null) }
    val dirty by rememberUpdatedState(changed)
    val dismiss: () -> Unit = {
        if (operation.pending == null) {
            if (dirty) confirmation = ReadingEditorPrompt.Discard else onDismiss()
        }
    }
    val send: () -> Unit = { if (valid && !saving) confirmation = ReadingEditorPrompt.Submit }
    val warning = if (replacesFormatting) uiText(R.string.reading_plain_text) else null
    if (confirmation == null && !searching) {
        ShelfDialog(
            maxPanelWidth = 740.dp,
            onDismissRequest = dismiss,
            paneTitle = title,
            text = {
                Column(
                    Modifier.fillMaxWidth().submitOnEnter(control = true, submit = send).dialogVerticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                ) {
                    fields(saving)
                    if (warning != null) Text(warning, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                val keyboard = LocalSoftwareKeyboardController.current
                val shortcut = Modifier.submitOnEnter(control = true, submit = send)
                DialogActionButton(uiText(R.string.ui_cancel), { keyboard?.hide(); dismiss() }, shortcut, enabled = !saving)
                DialogActionButton(
                    submit, { keyboard?.hide(); send() }, shortcut, primary = true,
                    enabled = valid && !saving, loading = saving,
                )
            },
        )
    }
    when (confirmation) {
        null -> Unit
        ReadingEditorPrompt.Discard -> {
            val question = uiText(R.string.reading_discard_prompt)
            ReadingPromptDialog(
                title = question, question = question, warning = uiText(R.string.reading_discard_warning),
                dismissLabel = uiText(R.string.ui_continue), onDismiss = { confirmation = null },
                action = uiText(R.string.reading_discard), onConfirm = onDismiss,
            )
        }
        ReadingEditorPrompt.Submit -> ReadingConfirmation(
            title, prompt, uiText(if (creating) R.string.ui_send else R.string.social_save),
            failure, operation, onDismiss = { confirmation = null }, warning = warning,
        ) { if (valid) save() }
    }
}

@Composable
internal fun ReadingConfirmation(
    title: String, question: String, action: String, error: String, operation: ReadingOperation<Unit>,
    onDismiss: () -> Unit, warning: String? = null, onConfirm: suspend () -> Unit,
) {
    val sending = operation.pending != null
    val dismiss: () -> Unit = {
        if (operation.pending == null) {
            operation.clearFailure()
            onDismiss()
        }
    }
    ReadingPromptDialog(
        title = title, question = question, warning = warning,
        dismissLabel = uiText(R.string.ui_cancel), onDismiss = dismiss,
        action = action, onConfirm = { operation.run(Unit, onConfirm) },
        sending = sending, error = error.takeIf { operation.failed },
    )
}

@Composable
private fun ReadingPromptDialog(
    title: String, question: String, warning: String?,
    dismissLabel: String, onDismiss: () -> Unit, action: String, onConfirm: () -> Unit,
    sending: Boolean = false, error: String? = null,
) {
    val cancel = remember { FocusRequester() }
    ShelfDialog(
        maxPanelWidth = 460.dp,
        onDismissRequest = onDismiss,
        paneTitle = title,
        scrollBody = true,
        messageReturnFocus = cancel,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                Text(question)
                if (warning != null) Text(warning, style = MaterialTheme.typography.bodySmall)
                if (error != null) ReadingError(error)
            }
        },
        confirmButton = {
            DialogActionButton(
                dismissLabel, onDismiss, Modifier.focusRequester(cancel).navigationEntryFocus(!sending), enabled = !sending,
            )
            DialogActionButton(action, onConfirm, primary = true, loading = sending)
        },
    )
}
