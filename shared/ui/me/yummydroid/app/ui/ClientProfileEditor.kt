package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.ProfileListsVisibility
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

private enum class EditorPrompt { Discard, Review }

@Composable
internal fun ClientProfileEditor(
    createState: () -> ProfileEditorState,
    onSaved: (UserProfile) -> Unit,
    onDismiss: () -> Unit,
    textInput: (enabled: Boolean) -> Modifier = { Modifier },
) {
    val state = rememberSaveable(
        saver = mapSaver<ProfileEditorState>(
            save = { it.savedFields() },
            restore = { saved -> createState().apply { restoreFields(saved) } },
        ),
        init = createState,
    )
    val publish by rememberUpdatedState(onSaved)
    val close by rememberUpdatedState(onDismiss)
    var prompt by remember { mutableStateOf<EditorPrompt?>(null) }
    val stage = state.stage
    LaunchedEffect(stage) { state.runStage()?.let(publish) }

    fun dismiss() {
        when {
            state.writing -> return
            prompt != null -> prompt = null
            state.dirty || state.preparing != null -> prompt = EditorPrompt.Discard
            else -> close()
        }
    }

    val showFields = stage == ProfileEditorStage.Editing || stage == ProfileEditorStage.Saving
    val picker = if (showFields) rememberProfileImagePicker(state) else null

    fun save() {
        if (!state.canSave || picker?.busy == true || prompt != null) return
        state.clearImageError()
        if (state.images.isEmpty()) state.save() else prompt = EditorPrompt.Review
    }

    val title = uiText(R.string.edit_my_profile)
    ProfileEditorDialog(title, state, picker, textInput, ::dismiss, ::save)
    when (prompt) {
        null -> Unit
        EditorPrompt.Discard -> {
            val partial = stage == ProfileEditorStage.Partial
            DiscardProfileChanges(title, partial, ::dismiss) {
                prompt = null
                if (partial) state.discardPartial() else close()
            }
        }
        EditorPrompt.Review -> ProfileImageReview(
            state = state,
            onDismiss = ::dismiss,
            onConfirm = { prompt = null; state.save() },
        )
    }
}

@Composable
private fun ProfileEditorDialog(
    title: String,
    state: ProfileEditorState,
    picker: ProfileImagePicker?,
    textInput: (enabled: Boolean) -> Modifier,
    dismiss: () -> Unit,
    save: () -> Unit,
) {
    val stage = state.stage
    val error = when (stage) {
        ProfileEditorStage.LoadFailed -> uiText(R.string.profile_edit_load_error)
        ProfileEditorStage.RefreshFailed -> uiText(R.string.profile_edit_refresh_error)
        ProfileEditorStage.Partial -> uiText(R.string.profile_edit_partial_error)
        else -> null
    }
    val retryFocus = remember { FocusRequester() }

    // Keep the form, selection and picker mounted while the confirmation owns input.
    ShelfDialog(
        maxPanelWidth = DefaultShelfDialogWidth,
        onDismissRequest = dismiss,
        paneTitle = title,
        scrollBody = true,
        messageReturnFocus = if (error != null) retryFocus else null,
        text = {
            Column(
                Modifier.fillMaxWidth().onPreviewKeyEvent {
                    if (!it.isCtrlPressed || it.key != Key.Enter) return@onPreviewKeyEvent false
                    if (it.type == KeyEventType.KeyUp) save()
                    true
                },
                verticalArrangement = Arrangement.spacedBy(YummySpacing.md),
            ) {
                when {
                    error != null -> ProfileEditorError(error)
                    picker != null -> ProfileEditorFields(state, textInput, picker)
                    else -> {
                        Text(uiText(R.string.profile_edit_loading))
                        Box(Modifier.fillMaxWidth().padding(YummySpacing.lg), contentAlignment = Alignment.Center) {
                            LoadingIndicator()
                        }
                    }
                }
            }
        },
        confirmButton = {
            ProfileEditorButtons(state, stage, picker, retryFocus.takeIf { error != null }, dismiss, save)
        },
    )
}

@Composable
private fun ProfileEditorButtons(
    state: ProfileEditorState,
    stage: ProfileEditorStage,
    picker: ProfileImagePicker?,
    retryFocus: FocusRequester?,
    dismiss: () -> Unit,
    save: () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    ProfileEditorActions { compact ->
        Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
            if (stage == ProfileEditorStage.Saving) {
                Text(uiText(R.string.profile_edit_saving))
            } else if (state.saveFailed && stage == ProfileEditorStage.Editing) {
                ProfileEditorError(uiText(R.string.profile_edit_save_error))
            }
            DialogActionGroup {
                if (retryFocus != null) {
                    DialogActionButton(
                        uiText(R.string.ui_retry), state::retry,
                        Modifier.focusRequester(retryFocus).navigationEntryFocus(true),
                        primary = true, compact = compact,
                    )
                } else {
                    DialogActionButton(
                        uiText(R.string.ui_cancel), { keyboard?.hide(); dismiss() },
                        enabled = !state.writing, compact = compact,
                    )
                    if (picker != null) {
                        DialogActionButton(
                            uiText(R.string.profile_edit_save), { keyboard?.hide(); save() },
                            enabled = state.canSave && !picker.busy, loading = state.writing,
                            primary = true, compact = compact,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscardProfileChanges(title: String, partial: Boolean, dismiss: () -> Unit, discard: () -> Unit) {
    val question = uiText(R.string.reading_discard_prompt)
    val continueFocus = remember { FocusRequester() }
    ShelfDialog(
        maxPanelWidth = 460.dp,
        paneTitle = title,
        onDismissRequest = dismiss,
        scrollBody = true,
        messageReturnFocus = continueFocus,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                Text(question, style = MaterialTheme.typography.titleSmall)
                Text(uiText(if (partial) R.string.profile_edit_partial_discard else R.string.reading_discard_warning))
            }
        },
        dismissButton = {
            DialogActionButton(
                uiText(R.string.ui_continue), dismiss,
                Modifier.focusRequester(continueFocus).navigationEntryFocus(true), primary = true,
            )
        },
        confirmButton = { DialogActionButton(uiText(R.string.reading_discard), discard) },
    )
}

@Composable
internal fun ProfileEditorActions(content: @Composable (compact: Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        content(maxWidth < 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))
    }
}

@Composable
internal fun ProfileEditorError(message: String) {
    Text(
        message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun ProfileEditorFields(
    state: ProfileEditorState,
    textInput: (enabled: Boolean) -> Modifier,
    picker: ProfileImagePicker,
) {
    val draft = checkNotNull(state.draft)
    val enabled = !state.writing
    OutlinedTextField(
        value = draft.about,
        colors = shelfFieldColors(),
        onValueChange = { state.edit(draft.copy(about = it)) },
        enabled = enabled,
        label = { Text(uiText(R.string.profile_edit_about)) },
        shape = YummyRadii.actionShape,
        minLines = 3,
        maxLines = 6,
        modifier = textInput(enabled).navigationEntryFocus(DialogNeedsKeyTarget && enabled).fillMaxWidth().padding(1.dp),
    )
    val choices = ProfileListsVisibility.entries.map { visibility ->
        val label = when (visibility) {
            ProfileListsVisibility.Everyone -> R.string.profile_edit_everyone
            ProfileListsVisibility.SignedIn -> R.string.profile_edit_signed_in
            ProfileListsVisibility.Friends -> R.string.profile_edit_friends
            ProfileListsVisibility.OnlyMe -> R.string.profile_edit_only_me
        }
        visibility to uiText(label)
    }
    DialogChoiceGroup(
        uiText(R.string.profile_edit_list_visibility), choices, draft.listsVisibility, enabled,
        focusSelection = !DialogNeedsKeyTarget,
    ) { state.edit(draft.copy(listsVisibility = it)) }
    if (draft.publicLinks.isNotEmpty()) {
        SettingsGroup(uiText(R.string.profile_edit_public_links)) {
            for ((link, visible) in draft.publicLinks) {
                SettingsSwitchRow(link.name, visible, enabled, description = null) {
                    state.edit(draft.copy(publicLinks = draft.publicLinks + (link to it)))
                }
            }
        }
    }
    ProfileEditorImages(state, picker)
}
