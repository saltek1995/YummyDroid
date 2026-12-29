package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun YummyAnimeRepository.searchPeople(nickname: String, offset: Int = 0): PeoplePage =
    api.searchPeople(nickname, offset)

suspend fun YummyAnimeRepository.getPublicProfile(userId: Long): CommunityUser = api.getPublicProfile(userId)

/** Null means the breakdown is unavailable to this viewer. An empty list means this category has no data. */
suspend fun YummyAnimeRepository.getUserWatchStats(
    ownerId: Long,
    viewerId: Long?,
    group: WatchStatGroup,
): List<UserWatchStat>? = withContext(Dispatchers.IO) {
    require(ownerId > 0)
    val token = viewerId?.let { peopleToken(it) }
    val stats = api.getUserWatchStats(ownerId, group, token)
    if (viewerId != null) check(peopleToken(viewerId) == token)
    stats
}

suspend fun YummyAnimeRepository.getFriends(
    ownerId: Long,
    viewerId: Long?,
    list: FriendList = FriendList.Friends,
): List<CommunityUser> = withContext(Dispatchers.IO) {
    require(ownerId > 0 && (list == FriendList.Friends || ownerId == viewerId))
    val token = viewerId?.let { peopleToken(it) }
    val users = api.getFriends(ownerId, viewerId, list, token)
    if (viewerId != null) check(peopleToken(viewerId) == token)
    users
}

suspend fun YummyAnimeRepository.friendship(profileId: Long, userId: Long): FriendList? = withContext(Dispatchers.IO) {
    val token = peopleToken(profileId)
    val status = api.friendship(profileId, userId, token)
    check(peopleToken(profileId) == token)
    status
}

suspend fun YummyAnimeRepository.updateFriendship(
    profileId: Long,
    userId: Long,
    add: Boolean,
) = withContext(Dispatchers.IO) {
    val token = peopleToken(profileId)
    api.updateFriendship(profileId, userId, add, token)
    check(peopleToken(profileId) == token) { "Friendship update not confirmed" }
}

private fun YummyAnimeRepository.peopleToken(profileId: Long): String =
    authStorage?.tokenForProfile(profileId) ?: error("Profile session unavailable")

fun YummyAnimeRepository.publicTitleLists(viewer: Long?) =
    PublicTitleLists(api, viewer) { viewer?.let { peopleToken(it) } }
