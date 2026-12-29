package me.yummydroid.app.ui

import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.applyProfileImageChange
import me.yummydroid.app.data.getEditableCommunityProfile
import me.yummydroid.app.data.patchCommunityProfile
import me.yummydroid.app.data.refreshEditedCommunityProfile

internal typealias DesktopProfileEditorState = ProfileEditorState

internal fun DesktopProfileEditorState(api: YummyAnimeApi, token: String, profileId: Long) = ProfileEditorState(
    profileId = profileId,
    load = { api.getEditableCommunityProfile(profileId, token) },
    writeImage = { kind, png -> api.applyProfileImageChange(profileId, kind, png, token) },
    writeFields = { original, draft ->
        api.patchCommunityProfile(original, draft, token)
        null
    },
    refresh = { api.refreshEditedCommunityProfile(profileId, token) },
)
