package me.yummydroid.app.data

suspend fun YummyAnimeRepository.getPostCategories(): List<PostCategory> = api.getPostCategories()

internal fun YummyAnimeRepository.posts(profileId: Long) =
    PostSession(api, profileId) { authStorage?.tokenForProfile(profileId) }

suspend fun YummyAnimeRepository.savePost(profileId: Long, draft: PostDraft, post: OwnedPost? = null): Long =
    posts(profileId).savePost(draft, post)

suspend fun YummyAnimeRepository.deletePost(profileId: Long, post: OwnedPost) =
    posts(profileId).deletePost(post)
