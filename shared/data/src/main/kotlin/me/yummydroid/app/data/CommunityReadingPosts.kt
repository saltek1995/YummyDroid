package me.yummydroid.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal val postCategoryUris = setOf("anime_news", "site_news", "articles", "interview")

@Serializable
data class PostCategory(val id: Int, val title: String, val uri: String)

data class PostDraft(
    val title: String = "",
    val text: String = "",
    val categoryId: Int? = null,
    val anime: List<ReadingAnime> = emptyList(),
)

class OwnedPost internal constructor(
    val id: Long,
    val authorId: Long,
    val original: PostDraft,
    val formatted: Boolean,
)

suspend fun YummyAnimeApi.getPostCategories(): List<PostCategory> =
    transport.get<List<PostCategory>>("/posts/categories")
        .map { it.copy(title = it.title.cleanApiText()) }
        .filter { it.id in 1..4 && it.uri in postCategoryUris && it.title.isNotBlank() }
        .distinctBy { it.id }
        .distinctBy { it.uri }
        .also { check(it.isNotEmpty()) }

class PostSession(private val api: YummyAnimeApi, val profileId: Long, token: () -> String?) {
    private val verified = ReadingSessionGuard(profileId, token)

    suspend fun getNewsArticle(id: Long): ReadingArticle {
        require(id > 0)
        return verified { api.loadNewsArticle(id, profileId, it) }
    }

    suspend fun savePost(draft: PostDraft, post: OwnedPost? = null): Long {
        require(post == null || post.id > 0 && post.authorId == profileId)
        val body = draft.changesFrom(post?.original)
        return verified { credential ->
            if (post == null) {
                val result = api.transport.post<PostWriteResult, PostWriteDto>("/posts", body, credential)
                result.id.also { check(it > 0) }
            } else {
                check(api.transport.patch<Boolean, PostWriteDto>("/posts/${post.id}", body, credential))
                post.id
            }
        }
    }

    suspend fun deletePost(post: OwnedPost) {
        require(post.id > 0 && post.authorId == profileId)
        verified { check(api.transport.delete<Boolean>("/posts/${post.id}", it)) }
    }
}

// The API returns rich HTML. Omit unchanged fields, including any original embedded links.
private fun PostDraft.changesFrom(original: PostDraft?): PostWriteDto {
    val changedTitle = title.trim().takeIf { it != original?.title?.trim() }
    val changedText = text.trim().takeIf { it != original?.text?.trim() }
    val category = categoryId.takeIf { it != original?.categoryId }
    val ids = anime.map { it.id }.takeIf { it != original?.anime?.map(ReadingAnime::id) }
    require(changedTitle == null || changedTitle.isNotEmpty())
    require(changedText == null || changedText.isNotEmpty())
    require(if (original == null) category in 1..4 else category == null || category in 1..4)
    return PostWriteDto(changedTitle, changedText?.asPostHtml(), category, ids)
}

private fun String.asPostHtml() = lineSequence().joinToString("<br>") {
    it.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

@Serializable
private data class PostWriteDto(
    val title: String? = null,
    val text: String? = null,
    val category: Int? = null,
    @SerialName("anime_ids") val animeIds: List<Long>? = null,
) {
    init {
        require(animeIds == null || animeIds.all { it > 0 } && animeIds.distinct().size == animeIds.size)
        require(title != null || text != null || category != null || animeIds != null)
    }
}

@Serializable
private data class PostWriteResult(@SerialName("post_id") val id: Long)
