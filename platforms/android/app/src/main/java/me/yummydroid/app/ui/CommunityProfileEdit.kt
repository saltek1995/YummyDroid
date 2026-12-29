package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import me.yummydroid.app.data.EditableCommunityProfile
import me.yummydroid.app.data.ProfileImageChange
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.applyProfileImageChange
import me.yummydroid.app.data.getEditableCommunityProfile
import me.yummydroid.app.data.refreshEditedCommunityProfile
import me.yummydroid.app.data.saveCommunityProfile

@Composable
internal fun CommunityProfileEdit(
    repository: YummyAnimeRepository,
    profile: UserProfile,
    onSaved: (UserProfile) -> Unit,
    onDismiss: () -> Unit,
) = key(repository) {
    CommunityProfileEditor(
        profileId = profile.id,
        load = { repository.getEditableCommunityProfile(profile.id) },
        changeImage = { kind, change -> repository.applyProfileImageChange(profile.id, kind, change) },
        save = repository::saveCommunityProfile,
        refresh = { repository.refreshEditedCommunityProfile(profile.id) },
        onSaved = onSaved,
        onDismiss = onDismiss,
    )
}

@Composable
internal fun CommunityProfileEditor(
    profileId: Long,
    load: suspend () -> EditableCommunityProfile,
    changeImage: suspend (ProfileImageKind, ProfileImageChange) -> Unit,
    save: suspend (EditableCommunityProfile, EditableCommunityProfile) -> UserProfile,
    refresh: suspend () -> UserProfile,
    onSaved: (UserProfile) -> Unit,
    onDismiss: () -> Unit,
) = key(profileId) {
    ClientProfileEditor(
        createState = {
            ProfileEditorState(
                profileId = profileId,
                load = load,
                writeImage = { kind, image -> changeImage(kind, image ?: ProfileImageChange.Remove) },
                writeFields = save,
                refresh = refresh,
            )
        },
        onSaved = onSaved,
        onDismiss = onDismiss,
        textInput = { Modifier.navigationFocusTarget(enabled = it, textInput = true) },
    )
}
