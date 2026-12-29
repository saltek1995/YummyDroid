package me.yummydroid.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

data class CommunityUser(
    val id: Long,
    val nickname: String,
    val avatarUrl: String,
    val about: String,
    val banned: Boolean,
    val lastOnline: Long,
    val registered: Long,
    val daysOnline: Int?,
    val watchSeconds: Long?,
    val recentEpisodes: Long?,
    /** Profile chart in seconds. Its source is independent of the detailed statistics tab. */
    val watchByFormat: List<UserWatchStat> = emptyList(),
    val watchDays: List<UserWatchDay> = emptyList(),
)

data class PeoplePage(val users: List<CommunityUser>, val nextOffset: Int?)

enum class WatchStatGroup(internal val path: String, val isDuration: Boolean = false) {
    Genres("genres"),
    Ratings("ratings"),
    // The site maps types-v2's "count" to spent_time in seconds. Lists call that field "seconds".
    Formats("types-v2", isDuration = true),
    ListTimes("lists", isDuration = true),
}

data class UserWatchStat(val label: String, val value: Long)

/** The API reports a Unix timestamp in seconds for each day of viewing history. */
data class UserWatchDay(val timestamp: Long, val episodes: Long, val seconds: Long)

enum class FriendList(internal val path: String) {
    Friends("friends"),
    Requests("requests"),
    SentRequests("sent-requests"),
    Followers("followers"),
    Following("following"),
}

private const val PEOPLE_PAGE_SIZE = 24

suspend fun YummyAnimeApi.searchPeople(nickname: String, offset: Int = 0): PeoplePage {
    require(offset in 0..100_000_000)
    if (nickname.isBlank()) return PeoplePage(emptyList(), null)
    val rows = transport.get<PeopleSearchDto>(
        "/users",
        listOf(
            "nickname" to nickname.trim(),
            "order_by" to "a_z",
            "limit" to PEOPLE_PAGE_SIZE.toString(),
            "offset" to offset.toString(),
        ),
    ).items
    // Offset counts server rows, including any repeated or unusable entries.
    val next = (offset + rows.size).takeIf { rows.size >= PEOPLE_PAGE_SIZE && it <= 100_000_000 }
    return PeoplePage(rows.toCommunityUsers(), next)
}

suspend fun YummyAnimeApi.getPublicProfile(userId: Long): CommunityUser {
    require(userId > 0)
    val user = transport.get<CommunityUserDto>("/users/id$userId")
    check(user.id == userId) { "Unexpected profile ID" }
    return user.toCommunityUser()
}

suspend fun YummyAnimeApi.getUserWatchStats(
    ownerId: Long,
    group: WatchStatGroup,
    token: String?,
): List<UserWatchStat>? {
    require(ownerId > 0)
    val path = "/users/$ownerId/stats/${group.path}"
    return try {
        if (group == WatchStatGroup.Ratings) {
            transport.get<List<RatingBucketDto>?>(path, authToken = token)
                ?.mapNotNull { it.toAnimeRatingBucket() }
                ?.filter { it.count > 0 }
                ?.sortedByDescending { it.rating }
                ?.map { UserWatchStat("${it.rating}/10", it.count) }
        } else {
            transport.get<List<WatchCountDto>?>(path, authToken = token)
                ?.map { row ->
                    val label = when (group) {
                        WatchStatGroup.Formats -> row.type?.name.orEmpty().ifBlank { row.type?.shortname.orEmpty() }
                        WatchStatGroup.ListTimes -> row.list?.title.orEmpty()
                        else -> row.title
                    }
                    UserWatchStat(label.cleanApiText(), if (group == WatchStatGroup.ListTimes) row.seconds else row.count)
                }
                ?.filter { it.label.isNotBlank() && it.value > 0 }
                ?.sortedByDescending { it.value }
        }
    } catch (error: ApiHttpException) {
        if (error.statusCode != 401 && error.statusCode != 403) throw error
        null
    }
}

suspend fun YummyAnimeApi.getFriends(
    ownerId: Long,
    viewerId: Long?,
    list: FriendList,
    token: String?,
): List<CommunityUser> {
    require(ownerId > 0 && (list == FriendList.Friends || ownerId == viewerId))
    require(if (viewerId == null) token == null else viewerId > 0 && !token.isNullOrBlank())
    return transport.get<List<CommunityUserDto>>(
        "/users/$ownerId/friends/${list.path}",
        authToken = token,
    ).toCommunityUsers()
}

suspend fun YummyAnimeApi.friendship(profileId: Long, userId: Long, token: String): FriendList? {
    val path = friendshipPath(profileId, userId)
    require(token.isNotBlank())
    val status = try {
        transport.get<FriendshipDto?>(path, authToken = token)?.status
    } catch (error: ApiHttpException) {
        if (error.statusCode != 404) throw error
        null
    }
    if (status.isNullOrBlank()) return null
    return FriendList.entries.firstOrNull { it.path == status } ?: error("Unknown friendship status")
}

suspend fun YummyAnimeApi.updateFriendship(profileId: Long, userId: Long, add: Boolean, token: String) {
    val path = friendshipPath(profileId, userId)
    require(token.isNotBlank())
    val accepted = if (add) transport.putEmpty<Boolean>(path, token) else transport.delete<Boolean>(path, token)
    check(accepted) { "Friendship update not confirmed" }
}

private fun friendshipPath(profileId: Long, userId: Long): String {
    require(profileId > 0 && userId > 0 && profileId != userId)
    return "/users/$profileId/friends/$userId"
}

@Serializable
private data class FriendshipDto(val status: String?)

@Serializable
private data class PeopleSearchDto(val items: List<CommunityUserDto>)

@Serializable
private data class WatchCountDto(
    val title: String = "",
    val count: Long = 0,
    val type: NamedDto? = null,
    val list: NamedDto? = null,
    val seconds: Long = 0,
)

@Serializable
private data class CommunityUserDto(
    val id: Long = 0,
    val nickname: String = "",
    val avatars: AvatarDto? = null,
    val about: String = "",
    val banned: Boolean = false,
    @SerialName("last_online") val lastOnline: Long = 0,
    @SerialName("register_date") val registered: Long = 0,
    @SerialName("days_online") val daysOnline: Int? = null,
    val watches: UserWatchesDto? = null,
) {
    fun toCommunityUser() = CommunityUser(
        id = id,
        nickname = nickname.trim().ifBlank { "ID $id" },
        avatarUrl = listOf(avatars?.big, avatars?.full, avatars?.small).firstOrNull { !it.isNullOrBlank() }.normalizeUrl(),
        about = about.cleanApiText(),
        banned = banned,
        lastOnline = lastOnline,
        registered = registered,
        daysOnline = daysOnline?.takeIf { it >= 0 },
        watchSeconds = watches?.sum?.sumOf { it.seconds.coerceAtLeast(0) },
        recentEpisodes = watches?.history?.sumOf { it.episodes.coerceAtLeast(0) },
        watchByFormat = watches?.sum.orEmpty()
            .filter { it.seconds > 0 }
            .groupingBy { it.name.cleanApiText().ifBlank { it.shortname.cleanApiText() } }
            .fold(0L) { total, row -> total + row.seconds }
            .filterKeys { it.isNotBlank() }
            .map { (label, seconds) -> UserWatchStat(label, seconds) }
            .sortedByDescending { it.value },
        watchDays = watches?.history.orEmpty()
            .filter { it.timestamp > 0 }
            .map { UserWatchDay(it.timestamp, it.episodes.coerceAtLeast(0), it.seconds.coerceAtLeast(0)) },
    )
}

private fun List<CommunityUserDto>.toCommunityUsers() =
    filter { it.id > 0 }.distinctBy { it.id }.map { it.toCommunityUser() }

@Serializable
private data class UserWatchesDto(val sum: List<WatchTimeDto>? = null, val history: List<WatchDayDto>? = null)

@Serializable
private data class WatchTimeDto(
    val name: String = "",
    val shortname: String = "",
    @SerialName("spent_time") val seconds: Long = 0,
)

@Serializable
private data class WatchDayDto(
    @SerialName("when") val timestamp: Long = 0,
    @SerialName("ep_count") val episodes: Long = 0,
    @SerialName("duration") val seconds: Long = 0,
)
