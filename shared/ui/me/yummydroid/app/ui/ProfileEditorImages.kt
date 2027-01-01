package me.yummydroid.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

@Composable
internal fun ProfileEditorImages(state: ProfileEditorState, picker: ProfileImagePicker) {
    val profile = checkNotNull(state.draft)
    val enabled = state.preparing == null && !state.writing && !picker.busy
    SettingsGroup(uiText(R.string.profile_images)) {
        for (kind in ProfileImageKind.entries) {
            val avatar = kind == ProfileImageKind.Avatar
            val url = if (avatar) profile.avatarUrl else profile.bannerUrl
            Column(
                modifier = Modifier.fillMaxWidth().padding(YummySpacing.sm),
                verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.preparing == kind) {
                    Text(uiText(R.string.profile_image_preparing))
                    LoadingIndicator()
                } else {
                    ProfileImagePreview(kind, state, url)
                }
                ProfileImageActions(kind, state, picker, enabled, url)
                if (state.imageError == kind) {
                    ProfileEditorError(
                        if (state.pickerUnavailable) uiText(R.string.profile_image_picker_unavailable)
                        else picker.invalidMessage,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileImageActions(
    kind: ProfileImageKind,
    state: ProfileEditorState,
    picker: ProfileImagePicker,
    enabled: Boolean,
    url: String,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val avatar = kind == ProfileImageKind.Avatar
    ProfileEditorActions { compact ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DialogActionButton(
                text = uiText(if (avatar) R.string.profile_choose_avatar else R.string.profile_choose_banner),
                modifier = Modifier.weight(1f, fill = compact),
                enabled = enabled,
                compact = compact,
                onClick = {
                    keyboard?.hide()
                    state.clearImageError()
                    picker.choose(kind)
                },
            )
            if (kind in state.images) {
                DialogActionIconButton(
                    icon = Icons.AutoMirrored.Filled.Undo,
                    label = uiText(if (avatar) R.string.profile_avatar_undo else R.string.profile_banner_undo),
                    enabled = enabled,
                    onClick = { state.undoImage(kind) },
                )
            } else if (url.isNotBlank()) {
                DialogActionIconButton(
                    icon = Icons.Default.Delete,
                    label = uiText(if (avatar) R.string.profile_delete_avatar else R.string.profile_delete_banner),
                    enabled = enabled,
                    onClick = { state.changeImage(kind, null) },
                )
            }
        }
    }
}

@Composable
private fun ProfileImagePreview(kind: ProfileImageKind, state: ProfileEditorState, url: String? = null) {
    val avatar = kind == ProfileImageKind.Avatar
    val label = uiText(if (avatar) R.string.profile_avatar else R.string.profile_banner)
    val picture = state.images[kind]
    val description = if (url == null && picture != null) {
        val action = if (avatar) R.string.profile_upload_avatar else R.string.profile_upload_banner
        uiText(action, kind.width, kind.height)
    } else "$label · ${kind.width} × ${kind.height}"
    Text(description, style = MaterialTheme.typography.titleSmall)
    ProfileImageContent(kind, picture, kind in state.images, url, label)
}

@Composable
private fun ProfileImageContent(
    kind: ProfileImageKind,
    picture: SelectedProfileImage?,
    changed: Boolean,
    url: String?,
    label: String,
) {
    val avatar = kind == ProfileImageKind.Avatar
    val width = if (avatar) Modifier.width(96.dp) else Modifier.fillMaxWidth()
    val bounds = width.aspectRatio(kind.width.toFloat() / kind.height).clip(YummyRadii.actionShape)
    when {
        picture != null -> Image(profileImageBitmap(picture), label, bounds)
        changed -> Text(
            uiText(if (avatar) R.string.profile_avatar_removed else R.string.profile_banner_removed),
            color = MaterialTheme.colorScheme.error,
        )
        url != null && (url.startsWith("https://") || url.startsWith("http://")) -> PosterImage(url, label, bounds)
    }
}

@Composable
internal fun ProfileImageReview(
    state: ProfileEditorState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    ShelfDialog(
        maxPanelWidth = DefaultShelfDialogWidth,
        onDismissRequest = onDismiss,
        paneTitle = uiText(R.string.profile_confirm_images),
        scrollBody = true,
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(YummySpacing.md),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(uiText(R.string.profile_confirm_images), style = MaterialTheme.typography.titleMedium)
                for (kind in state.images.keys) ProfileImagePreview(kind, state)
            }
        },
        dismissButton = {
            DialogActionButton(
                text = uiText(R.string.ui_cancel),
                onClick = onDismiss,
                modifier = Modifier.navigationEntryFocus(true),
            )
        },
        confirmButton = {
            DialogActionButton(
                text = uiText(R.string.ui_apply),
                onClick = onConfirm,
                primary = true,
            )
        },
    )
}
