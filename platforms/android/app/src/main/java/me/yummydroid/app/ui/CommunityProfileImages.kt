package me.yummydroid.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import me.yummydroid.app.R
import me.yummydroid.app.data.ProfileImageChange
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.data.prepareProfileImage

internal typealias SelectedProfileImage = ProfileImageChange.Upload

@Composable
internal fun profileImageBitmap(image: SelectedProfileImage) = remember(image) { image.preview.asImageBitmap() }

@Composable
internal fun rememberProfileImagePicker(state: ProfileEditorState): ProfileImagePicker {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var target by rememberSaveable { mutableStateOf<ProfileImageKind?>(null) }
    // The AndroidX contract falls back to the system document picker on older versions.
    val picker = rememberLauncherForActivityResult(remember { PickVisualMedia() }) { uri ->
        val kind = target
        target = null
        if (uri != null && kind != null) {
            state.prepareImage(scope, kind) { prepareProfileImage(resolver, uri, kind) }
        }
    }
    return ProfileImagePicker(uiText(R.string.profile_image_invalid), busy = target != null) { kind ->
        target = kind
        try {
            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
        } catch (_: RuntimeException) {
            target = null
            state.pickerFailed(kind)
        }
    }
}
