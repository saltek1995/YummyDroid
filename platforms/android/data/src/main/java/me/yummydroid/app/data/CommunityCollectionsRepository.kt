package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun YummyAnimeRepository.collectionAccess(profileId: Long?) =
    CollectionAccess(profileId, profileId?.let { authStorage?.tokenForProfile(it) })

suspend fun YummyAnimeRepository.collectionViewerId(profileId: Long?): Long? =
    withContext(Dispatchers.IO) { collectionAccess(profileId).viewerId }

private fun YummyAnimeRepository.collectionToken(profileId: Long): String =
    collectionAccess(profileId).token ?: error("No active session for this profile")

suspend fun YummyAnimeRepository.getMyCollections(
    profileId: Long,
    offset: Int,
    limit: Int,
): List<AnimeCollectionSummary> = ownerPage(profileId, profileId, PageWindow(offset, limit), requireOwner = true).value

suspend fun YummyAnimeRepository.getUserCollections(
    ownerId: Long,
    offset: Int,
    limit: Int,
): List<AnimeCollectionSummary> = getOwnerCollectionsPage(ownerId, null, offset, limit).value

suspend fun YummyAnimeRepository.getOwnerCollectionsPage(
    ownerId: Long,
    viewerId: Long?,
    offset: Int,
    limit: Int,
): RepositoryContent<List<AnimeCollectionSummary>> =
    ownerPage(ownerId, viewerId, PageWindow(offset, limit), requireOwner = false)

private suspend fun YummyAnimeRepository.ownerPage(
    ownerId: Long,
    viewerId: Long?,
    window: PageWindow,
    requireOwner: Boolean,
): RepositoryContent<List<AnimeCollectionSummary>> = withContext(Dispatchers.IO) {
    val access = collectionAccess(viewerId?.takeIf { it == ownerId })
    if (requireOwner) check(access.viewerId == ownerId) { "No active session for this profile" }
    val page = api.ownerCollections(ownerId, access.viewerId, access.token, window)
    if (access.token != null) check(collectionToken(ownerId) == access.token)
    page
}

suspend fun YummyAnimeRepository.viewCollection(id: Long, profileId: Long?): ViewedCollection =
    withContext(Dispatchers.IO) {
        val access = collectionAccess(profileId)
        val viewed = api.readCollection(id, access.viewerId, access.token)
        access.viewerId?.let { check(collectionToken(it) == access.token) }
        viewed
    }

suspend fun YummyAnimeRepository.saveCollection(
    profileId: Long,
    original: ViewedCollection?,
    draft: CollectionDraft,
): Long = withContext(Dispatchers.IO) {
    require(original == null || original.canEdit(profileId))
    val token = collectionToken(profileId)
    api.writeCollection(profileId, token, original, draft) { check(collectionToken(profileId) == token) }
}

suspend fun YummyAnimeRepository.deleteCollection(profileId: Long, original: ViewedCollection) =
    withContext(Dispatchers.IO) {
        require(original.canEdit(profileId))
        api.removeCollection(profileId, collectionToken(profileId), original)
    }

suspend fun YummyAnimeRepository.voteCollection(
    profileId: Long,
    collection: ViewedCollection,
    action: Int,
): ViewedCollection = withContext(Dispatchers.IO) {
    collection.submitVote(profileId, action) { target, vote -> communityVotes.submit(profileId, target, vote) }
}
