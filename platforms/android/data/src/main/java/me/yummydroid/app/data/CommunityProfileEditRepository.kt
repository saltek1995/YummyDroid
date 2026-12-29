package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

suspend fun YummyAnimeRepository.getEditableCommunityProfile(profileId: Long): EditableCommunityProfile =
    withContext(Dispatchers.IO) {
        val token = authStorage?.tokenForProfile(profileId) ?: error("Profile session unavailable")
        api.getEditableCommunityProfile(profileId, token).also { check(authStorage.tokenForProfile(profileId) == token) }
    }

suspend fun YummyAnimeRepository.saveCommunityProfile(
    original: EditableCommunityProfile,
    draft: EditableCommunityProfile,
): UserProfile = withContext(Dispatchers.IO) {
    val token = authStorage?.tokenForProfile(original.profileId) ?: error("Profile session unavailable")
    api.patchCommunityProfile(original, draft, token)
    try {
        refreshEditedCommunityProfile(original.profileId)
    } catch (failure: Exception) {
        ensureActive()
        failure.throwIfCancellation()
        throw CommittedMutationRefreshException(failure)
    }
}

/** A failed read after a successful update can be retried without resending any changes. */
suspend fun YummyAnimeRepository.refreshEditedCommunityProfile(profileId: Long): UserProfile =
    withContext(Dispatchers.IO) {
        val token = authStorage?.tokenForProfile(profileId) ?: error("Profile session unavailable")
        val updated = api.refreshEditedCommunityProfile(profileId, token)
        ensureActive()
        check(authStorage.refreshProfile(token, updated))
        updated
    }
