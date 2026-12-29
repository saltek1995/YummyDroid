package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeApi

@Composable
internal fun DesktopProfileEditor(
    api: YummyAnimeApi,
    token: String,
    profile: UserProfile,
    onSaved: (UserProfile) -> Unit,
    onDismiss: () -> Unit,
) = key(api, token, profile.id) {
    ClientProfileEditor(
        createState = { DesktopProfileEditorState(api, token, profile.id) },
        onSaved = { onSaved(it); onDismiss() },
        onDismiss = onDismiss,
    )
}
