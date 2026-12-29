package me.yummydroid.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class Blogger(
    val id: Long,
    val name: String,
    val about: String,
    val avatarUrl: String,
    val videoCount: Long,
    val subscribers: Long,
    val subscribed: Boolean,
)

data class BloggerVideo(
    val id: Long,
    val title: String,
    val category: String,
    val description: String,
    val imageUrl: String,
    val service: String,
    val watchUrl: String?,
    val hasSpoiler: Boolean,
    val publishedAt: Long,
    val views: Long,
    val creator: String = "",
    val votes: ReadingVotes? = null,
)

data class BloggerPage<T>(val entries: List<T>, val nextOffset: Int?)

/** Rebuild the public page at launch time, including for a copied or restored video. */
fun BloggerVideo.publicWatchUrl(): String? =
    watchUrl?.publicVideoLink()?.takeIf { it.first == service }?.second

private const val BLOGGER_PAGE_SIZE = 20
private const val BLOGGER_MAX_OFFSET = 100_000_000

private fun pageParams(offset: Int): List<Pair<String, String>> {
    require(offset in 0..BLOGGER_MAX_OFFSET)
    return listOf("limit" to BLOGGER_PAGE_SIZE.toString(), "offset" to offset.toString())
}

private fun <T> List<T>.page(offset: Int, id: (T) -> Long): BloggerPage<T> = BloggerPage(
    entries = filter { id(it) > 0 }.distinctBy(id),
    // The server counts every row, including duplicates at a page boundary.
    nextOffset = (offset + size).takeIf { size == BLOGGER_PAGE_SIZE && it <= BLOGGER_MAX_OFFSET },
)

suspend fun YummyAnimeApi.getBloggers(token: String?, offset: Int = 0): BloggerPage<Blogger> {
    val response = transport.get<BloggersDto>("/bloggers", pageParams(offset), token)
    return response.bloggers.map { row ->
        Blogger(
            id = row.id,
            name = row.nickname.cleanApiText().ifBlank { "#${row.id}" },
            about = row.about.cleanApiText(),
            avatarUrl = row.avatars.imageUrl(),
            videoCount = row.videosCount,
            subscribers = row.subscriptions,
            subscribed = row.isSubscribed,
        )
    }.page(offset, Blogger::id)
}

suspend fun YummyAnimeApi.getBloggerVideos(
    bloggerId: Long,
    offset: Int = 0,
    token: String? = null,
): BloggerPage<BloggerVideo> {
    require(bloggerId > 0)
    return bloggerVideoPage("/bloggers/videos", offset, token, listOf("blogger_id" to bloggerId.toString()))
}

suspend fun YummyAnimeApi.getAnimeBloggerVideos(
    animeId: Long,
    offset: Int = 0,
    token: String? = null,
): BloggerPage<BloggerVideo> {
    require(animeId > 0)
    return bloggerVideoPage("/anime/$animeId/bloggervideos", offset, token)
}

private suspend fun YummyAnimeApi.bloggerVideoPage(
    path: String,
    offset: Int,
    token: String?,
    filters: List<Pair<String, String>> = emptyList(),
): BloggerPage<BloggerVideo> {
    val response = transport.get<List<BloggerVideoDto>>(path, pageParams(offset) + filters, token)
    return response.map { row ->
        val link = row.iframeUrl.publicVideoLink()
        BloggerVideo(
            id = row.id,
            title = row.title.cleanApiText().ifBlank { "#${row.id}" },
            category = row.category?.title.orEmpty().cleanApiText(),
            description = row.descriptions?.run { big.ifBlank { small } }.orEmpty().cleanApiText(),
            imageUrl = row.previews.imageUrl(),
            service = link?.first.orEmpty(),
            watchUrl = link?.second,
            hasSpoiler = row.hasSpoiler,
            publishedAt = row.publishDate,
            views = row.views,
            creator = row.creator?.nickname.orEmpty().cleanApiText(),
            votes = row.likes,
        )
    }.page(offset, BloggerVideo::id)
}

suspend fun YummyAnimeApi.voteBloggerVideo(token: String, videoId: Long, vote: Int): ReadingVotes {
    require(token.isNotBlank() && videoId > 0 && vote in -1..1)
    return sendCommunityVote(token, VoteTarget(VoteKind.BloggerVideo, videoId), vote)
}

suspend fun YummyAnimeApi.setBloggerSubscription(token: String, bloggerId: Long, subscribe: Boolean): Long {
    require(token.isNotBlank() && bloggerId > 0)
    val path = "/bloggers/$bloggerId/subscribe"
    val result = if (subscribe) {
        transport.putEmpty<BloggerSubscriptionDto>(path, token)
    } else {
        transport.delete<BloggerSubscriptionDto>(path, token)
    }
    check(result.subscriptions >= 0)
    return result.subscriptions
}

private fun AvatarDto?.imageUrl(): String = this?.run {
    big.ifBlank { small }.ifBlank { full }.normalizeUrl().toHttpUrlOrNull()?.toString()
}.orEmpty()

@Serializable
private data class BloggersDto(val bloggers: List<BloggerDto>)

@Serializable
private data class BloggerDto(
    val id: Long,
    val nickname: String = "",
    val about: String = "",
    val avatars: AvatarDto? = null,
    val subscriptions: Long = 0,
    @SerialName("videos_count") val videosCount: Long = 0,
    @SerialName("is_subscribed") val isSubscribed: Boolean = false,
)

@Serializable
private data class BloggerSubscriptionDto(val subscriptions: Long)

@Serializable
private data class BloggerVideoDto(
    val id: Long,
    val title: String = "",
    val category: BloggerCategoryDto? = null,
    val descriptions: BloggerDescriptionsDto? = null,
    val previews: AvatarDto? = null,
    val views: Long = 0,
    val creator: BloggerCreatorDto? = null,
    val likes: ReadingVotes? = null,
    @SerialName("publish_date") val publishDate: Long = 0,
    @SerialName("iframe_url") val iframeUrl: String = "",
    @SerialName("has_spoiler") val hasSpoiler: Boolean = false,
)

@Serializable
private data class BloggerCreatorDto(val nickname: String = "")

@Serializable
private data class BloggerCategoryDto(val title: String = "")

@Serializable
private data class BloggerDescriptionsDto(val big: String = "", val small: String = "")
