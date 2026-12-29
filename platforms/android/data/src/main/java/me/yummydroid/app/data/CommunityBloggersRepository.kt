package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private suspend fun <T> YummyAnimeRepository.bloggerRequest(
    profileId: Long?,
    request: suspend (String?) -> T,
): T = withContext(Dispatchers.IO) {
    val token = profileId?.let { checkNotNull(authStorage?.tokenForProfile(it)) }
    val result = request(token)
    if (profileId != null) check(authStorage?.tokenForProfile(profileId) == token)
    result
}

suspend fun YummyAnimeRepository.getBloggers(profileId: Long?, offset: Int = 0): BloggerPage<Blogger> =
    bloggerRequest(profileId) { api.getBloggers(it, offset) }

suspend fun YummyAnimeRepository.getBloggerVideos(
    bloggerId: Long,
    offset: Int = 0,
    profileId: Long? = null,
): BloggerPage<BloggerVideo> {
    require(bloggerId > 0)
    return bloggerRequest(profileId) { api.getBloggerVideos(bloggerId, offset, it) }
}

suspend fun YummyAnimeRepository.getAnimeBloggerVideos(
    animeId: Long,
    offset: Int = 0,
    profileId: Long? = null,
): BloggerPage<BloggerVideo> {
    require(animeId > 0)
    return bloggerRequest(profileId) { api.getAnimeBloggerVideos(animeId, offset, it) }
}

suspend fun YummyAnimeRepository.voteBloggerVideo(profileId: Long, videoId: Long, vote: Int): ReadingVotes? =
    communityVotes.submit(profileId, VoteTarget(VoteKind.BloggerVideo, videoId), vote)

suspend fun YummyAnimeRepository.setBloggerSubscription(
    profileId: Long,
    bloggerId: Long,
    subscribe: Boolean,
): Long {
    require(bloggerId > 0)
    return bloggerRequest(profileId) { api.setBloggerSubscription(checkNotNull(it), bloggerId, subscribe) }
}
