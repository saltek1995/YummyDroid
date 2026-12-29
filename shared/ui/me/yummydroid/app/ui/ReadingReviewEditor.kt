package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import me.yummydroid.app.R
import me.yummydroid.app.data.OwnedReview
import me.yummydroid.app.data.ReviewDraft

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

    // Unchanged text can be empty or contain server-side formatting.
    val textChanged = text.text.trim() != initial.text.trim()
    val changed = textChanged || score != initial.score || commentable != initial.commentable
    val blank = text.text.isBlank() && (creating || textChanged)
    val valid = changed && !blank && (score?.let { it in 0..10 } ?: !creating)
    val replacesFormatting = original?.formatted == true && textChanged
    ReadingEditorDialog(
        title = uiText(if (creating) R.string.reading_write else R.string.reading_edit),
        submit = uiText(if (creating) R.string.reading_submit else R.string.social_save),
        prompt = uiText(if (creating) R.string.reading_submit_prompt else R.string.reading_edit_prompt),
        failure = uiText(R.string.reading_save_failed),
        creating = creating, changed = changed, valid = valid, replacesFormatting = replacesFormatting,
        onDismiss = onDismiss,
        save = { onSubmit(ReviewDraft(text.text, score, commentable)) },
    ) { saving ->
        ReadingTextField(
            text, { text = it }, uiText(R.string.reading_review_text), saving,
            isError = blank && (text.text.isNotEmpty() || !creating),
            modifier = Modifier.navigationEntryFocus(!saving), review = true,
        )
        ReviewScorePicker(uiText(R.string.reading_score), score, enabled = !saving) { score = it }
        SettingsSwitchRow(uiText(R.string.reading_comments), commentable, !saving, null) { commentable = it }
    }
}
