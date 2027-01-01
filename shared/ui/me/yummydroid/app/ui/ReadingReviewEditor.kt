package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import me.yummydroid.app.R
import me.yummydroid.app.data.OwnedReview
import me.yummydroid.app.data.ReviewDraft

private class ReviewValidation(initial: ReviewDraft, current: ReviewDraft, creating: Boolean) {
    // Unchanged text can be empty or contain server-side formatting.
    val textChanged = current.text.trim() != initial.text.trim()
    val changed = textChanged || current.score != initial.score || current.commentable != initial.commentable
    private val blank = current.text.isBlank() && (creating || textChanged)
    val valid = changed && !blank && (current.score?.let { it in 0..10 } ?: !creating)
    val textError = blank && (current.text.isNotEmpty() || !creating)
}

@Composable
internal fun ReviewEditorForm(
    original: OwnedReview?,
    onSubmit: suspend (ReviewDraft) -> Unit,
    onDismiss: () -> Unit,
) = key(original?.id) {
    val initial = remember { original?.original ?: ReviewDraft() }
    val creating = original == null
    var text by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial.text)) }
    var score by rememberSaveable { mutableStateOf(initial.score) }
    var commentable by rememberSaveable { mutableStateOf(initial.commentable) }

    val validation = ReviewValidation(initial, ReviewDraft(text.text, score, commentable), creating)
    ReadingEditorDialog(
        kind = ReadingEditorKind.Review,
        creating = creating, changed = validation.changed, valid = validation.valid,
        replacesFormatting = original?.formatted == true && validation.textChanged,
        onDismiss = onDismiss,
        save = { onSubmit(ReviewDraft(text.text, score, commentable)) },
    ) { saving ->
        ReadingTextField(
            text, { text = it }, uiText(R.string.reading_review_text), saving,
            isError = validation.textError,
            modifier = Modifier.navigationEntryFocus(!saving), review = true,
        )
        ReviewScorePicker(uiText(R.string.reading_score), score, enabled = !saving) { score = it }
        SettingsSwitchRow(uiText(R.string.reading_comments), commentable, !saving, null) { commentable = it }
    }
}
