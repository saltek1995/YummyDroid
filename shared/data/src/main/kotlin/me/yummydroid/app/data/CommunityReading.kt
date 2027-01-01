package me.yummydroid.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

data class ReadingSummary(
    val id: Long,
    val title: String,
    val author: String,
    val createdAtSeconds: Long,
    val preview: String,
    val category: String = "",
    val imageUrl: String = "",
    val rating: Double? = null,
    val authorId: Long? = null,
    val animeId: Long? = null,
    val reviewStatus: ReviewStatus? = null,
)

data class ReadingPage(val entries: List<ReadingSummary>, val nextOffset: Int?, val canAdd: Boolean = false)

data class ReadingArticle(
    val text: String,
    val authorId: Long?,
    val votes: ReadingVotes?,
    val ownedReview: OwnedReview? = null,
    val ownedPost: OwnedPost? = null,
    val linkedAnime: List<ReadingAnime> = emptyList(),
    val commentable: Boolean = true,
    val moderationNote: String = "",
    val rating: Double? = null,
    val blocks: List<ReadingBlock> = emptyList(),
    val author: String = "",
)

enum class ReadingOrder { Newest, Oldest, Best }

enum class ReviewStatus(val apiValue: String) {
    Approved("approved"), Waiting("waiting"), Declined("declined"),
}

data class ReadingAnime(val id: Long, val title: String)

data class ReviewDraft(val text: String = "", val score: Int? = null, val commentable: Boolean = true)

class OwnedReview internal constructor(
    val id: Long,
    val animeId: Long,
    val authorId: Long,
    val original: ReviewDraft,
    val formatted: Boolean,
    val status: ReviewStatus? = ReviewStatus.Approved,
)

@Serializable
data class ReadingVotes(val likes: Long, val dislikes: Long, val vote: Int = 0) {
    @kotlinx.serialization.Transient
    val voteRevision = nextVoteRevision()
}

private const val READING_PAGE_SIZE = 10
private const val MAX_POST_SKIP = 1_000
private const val MAX_REVIEW_OFFSET = 100_000_000

suspend fun YummyAnimeApi.getNewsPage(
    offset: Int = 0,
    animeId: Long? = null,
    ownerId: Long? = null,
    order: ReadingOrder = ReadingOrder.Newest,
    category: String? = null,
): ReadingPage = withContext(Dispatchers.IO) {
    require(offset in 0..MAX_POST_SKIP)
    require(animeId == null || animeId > 0)
    require(ownerId == null || ownerId > 0)
    require(category == null || category in postCategoryUris)
    val params = buildList {
        add("skip" to offset.toString())
        add("limit" to READING_PAGE_SIZE.toString())
        add("sort" to order.sortValue(posts = true))
        if (animeId != null) add("anime_id" to animeId.toString())
        if (ownerId != null) add("user_id" to ownerId.toString())
        if (category != null) add("category" to category)
    }
    val rows = transport.get<List<ReadingPostDto>>("/posts", params)
    rows.filter { ownerId == null || it.isAuthor(ownerId) }
        .map { it.summary() }
        .readingPage(offset, rows.size, MAX_POST_SKIP)
}

private fun ReadingPostDto.summary() = ReadingSummary(
    id = id,
    title = title.readableText(),
    author = user?.nickname.orEmpty().readableText(),
    authorId = user?.id?.takeIf { it > 0 },
    createdAtSeconds = createdAt,
    preview = preview.readableText(),
    category = category?.title.orEmpty().readableText(),
    imageUrl = image.normalizeUrl().takeIf {
        it.startsWith("https://") || it.startsWith("http://")
    }.orEmpty(),
)

private fun ReadingOrder.sortValue(posts: Boolean) = when (this) {
    ReadingOrder.Newest -> "new"
    ReadingOrder.Oldest -> "old"
    ReadingOrder.Best -> if (posts) "best" else "top"
}

suspend fun YummyAnimeApi.getAllReviews(
    offset: Int = 0,
    order: ReadingOrder = ReadingOrder.Newest,
): ReadingPage = withContext(Dispatchers.IO) {
    require(offset in 0..MAX_REVIEW_OFFSET)
    val rows = transport.get<List<ReadingReviewDto>>(
        "/reviews", reviewParams(offset) + ("sort" to order.sortValue(posts = false)),
    )
    rows.filter { it.type == ReviewStatus.Approved.apiValue && it.linkedId != null }
        .map { it.summary() }
        .readingPage(offset, rows.size, MAX_REVIEW_OFFSET)
}

// A token alone personalizes votes but cannot grant access to unpublished work.
suspend fun YummyAnimeApi.getAnimeReviewPage(
    animeId: Long,
    offset: Int = 0,
    token: String? = null,
    order: ReadingOrder = ReadingOrder.Newest,
): ReadingPage = withContext(Dispatchers.IO) {
    require(animeId > 0 && offset in 0..MAX_REVIEW_OFFSET)
    loadAnimeReviewPage(animeId, ReviewAccess(null, token?.takeIf { it.isNotBlank() }), offset, order)
}

private class ReviewAccess(val profileId: Long?, val token: String?)

private suspend fun YummyAnimeApi.loadAnimeReviewPage(
    animeId: Long, access: ReviewAccess, offset: Int, order: ReadingOrder,
): ReadingPage {
    val response = transport.get<ReadingReviewsDto>(
        "/anime/$animeId/reviews",
        reviewParams(offset) + ("sort" to order.sortValue(posts = false)),
        access.token,
    )
    return response.reviews.filter { it.readableBy(animeId, access.profileId) }.map { it.summary() }.readingPage(
        offset, response.reviews.size, MAX_REVIEW_OFFSET, canAdd = access.profileId != null && response.canAdd,
    )
}

private fun ReadingReviewDto.readableBy(titleId: Long, profileId: Long?): Boolean =
    (animeId == 0L || animeId == titleId) &&
        (anime?.id == null || anime.id == 0L || anime.id == titleId) &&
        (type == ReviewStatus.Approved.apiValue || isAuthor(profileId))

private fun ReadingReviewDto.isAuthor(profileId: Long?): Boolean =
    profileId != null && authorId == profileId && (userId <= 0 || userId == profileId)

suspend fun YummyAnimeApi.getUserReviews(ownerId: Long, offset: Int = 0): ReadingPage =
    withContext(Dispatchers.IO) { loadUserReviews(ownerId, offset, ReviewStatus.Approved, null) }

private suspend fun YummyAnimeApi.loadUserReviews(
    ownerId: Long, offset: Int, status: ReviewStatus, token: String?,
): ReadingPage {
    require(ownerId > 0 && offset in 0..MAX_REVIEW_OFFSET)
    val rows = transport.get<List<ReadingReviewDto>>(
        "/users/$ownerId/reviews",
        reviewParams(offset) + ("type" to status.apiValue),
        token,
    )
    return rows.filter {
        it.type == status.apiValue && it.linkedId != null &&
            (it.authorId == ownerId || token == null && it.authorId == null) &&
            (it.userId <= 0 || it.userId == ownerId)
    }
        .map { it.summary() }
        .readingPage(offset, rows.size, MAX_REVIEW_OFFSET)
}

private fun reviewParams(offset: Int) = listOf("limit" to READING_PAGE_SIZE.toString(), "offset" to offset.toString())

private fun ReadingReviewDto.summary() = ReadingSummary(
    id = id,
    title = anime?.title.orEmpty().readableText(),
    author = authorName,
    authorId = authorId,
    createdAtSeconds = createdAt,
    preview = preview.readableText(),
    rating = score,
    animeId = linkedId,
    reviewStatus = status(),
)

private fun ReadingReviewDto.status() =
    ReviewStatus.entries.firstOrNull { it.apiValue == type }

// Server offsets count raw rows even if publications repeat between requests.
private fun List<ReadingSummary>.readingPage(offset: Int, count: Int, maximum: Int, canAdd: Boolean = false) =
    ReadingPage(
        entries = filter { it.id > 0 }.distinctBy { it.id },
        nextOffset = (offset + count).takeIf { count == READING_PAGE_SIZE && it <= maximum },
        canAdd = canAdd,
    )

suspend fun YummyAnimeApi.getNewsArticle(id: Long, token: String? = null): ReadingArticle = withContext(Dispatchers.IO) {
    require(id > 0)
    loadNewsArticle(id, profileId = null, token = token?.takeIf { it.isNotBlank() })
}

private fun ReadingPostDto.isAuthor(profileId: Long) =
    user?.id == profileId && (userId <= 0 || userId == profileId)

internal suspend fun YummyAnimeApi.loadNewsArticle(id: Long, profileId: Long?, token: String?): ReadingArticle {
    val post = transport.get<ReadingPostDto>("/posts/$id", authToken = token)
    check(post.id == id)
    val content = post.content.readingContent()
    val authorId = post.user?.id?.takeIf { it > 0 }
    val links = post.animes.mapNotNull { it.asLink() }.distinctBy { it.id }
    val owned = if (profileId != null && post.isAuthor(profileId)) {
        OwnedPost(
            id, profileId, PostDraft(post.title.readableText(), content.text, post.category?.id, links),
            formatted = content.formatted,
        )
    } else null
    return ReadingArticle(
        content.text, authorId, post.likes, ownedPost = owned, linkedAnime = links,
        commentable = post.commentable, blocks = content.blocks, author = post.user?.nickname.orEmpty().readableText(),
    )
}

suspend fun YummyAnimeApi.getReviewArticle(
    animeId: Long, id: Long, token: String? = null,
): ReadingArticle = withContext(Dispatchers.IO) {
    require(animeId > 0 && id > 0)
    loadReviewArticle(animeId, id, profileId = null, token = token?.takeIf { it.isNotBlank() })
}

private suspend fun YummyAnimeApi.loadReviewArticle(
    animeId: Long, id: Long, profileId: Long?, token: String?,
): ReadingArticle {
    val review = transport.get<ReadingReviewDto>("/reviews/$id", authToken = token)
    check(review.id == id && review.readableBy(animeId, profileId))
    val content = review.text.readingContent()
    val owned = if (profileId != null && review.isAuthor(profileId)) {
        val score = review.score?.takeIf { it % 1.0 == 0.0 }?.toInt()
        OwnedReview(
            id, animeId, profileId, ReviewDraft(content.text, score, review.commentable),
            formatted = content.formatted,
            status = review.status(),
        )
    } else null
    return ReadingArticle(
        content.text, review.authorId, review.likes, owned,
        linkedAnime = listOfNotNull(review.anime?.asLink(animeId)?.takeIf { it.id == animeId }),
        commentable = review.commentable,
        moderationNote = if (owned != null) review.checkComment.readableText() else "",
        rating = review.score,
        blocks = content.blocks,
        author = review.authorName,
    )
}

/** Bound to the live credential for one login, including requests completing after a switch. */
internal class ReadingSessionGuard(profileId: Long, private val token: () -> String?) {
    init { require(profileId > 0) }

    suspend operator fun <T> invoke(block: suspend (String) -> T): T = withContext(Dispatchers.IO) {
        val session = checkNotNull(token()?.takeIf(String::isNotBlank))
        val response = block(session)
        check(token() == session)
        response
    }
}

class ReviewSession(private val api: YummyAnimeApi, val profileId: Long, token: () -> String?) {
    private val verified = ReadingSessionGuard(profileId, token)

    suspend fun getAnimeReviewPage(
        animeId: Long, offset: Int = 0, order: ReadingOrder = ReadingOrder.Newest,
    ): ReadingPage {
        require(animeId > 0 && offset in 0..MAX_REVIEW_OFFSET)
        return verified { api.loadAnimeReviewPage(animeId, ReviewAccess(profileId, it), offset, order) }
    }

    suspend fun getUserReviews(
        ownerId: Long, offset: Int = 0, status: ReviewStatus = ReviewStatus.Approved,
    ): ReadingPage {
        require(ownerId == profileId || status == ReviewStatus.Approved)
        return verified { session ->
            api.loadUserReviews(ownerId, offset, status, session.takeUnless { status == ReviewStatus.Approved })
        }
    }

    suspend fun getReviewArticle(animeId: Long, id: Long): ReadingArticle {
        require(animeId > 0 && id > 0)
        return verified { api.loadReviewArticle(animeId, id, profileId, it) }
    }

    suspend fun createReview(animeId: Long, draft: ReviewDraft): Long {
        require(animeId > 0 && draft.text.isNotBlank())
        val score = requireNotNull(draft.score).also { require(it in 0..10) }
        val body = ReviewWriteDto(animeId, draft.text.trim(), ReviewScoreDto(score), draft.commentable)
        return verified {
            val result = api.transport.post<ReviewWriteResult, ReviewWriteDto>("/reviews", body, it)
            check(result.id > 0)
            result.id
        }
    }

    suspend fun editReview(review: OwnedReview, draft: ReviewDraft) {
        requireOwner(review)
        val original = review.original
        // The API returns rendered HTML. A score-only change must leave rich text untouched.
        val text = draft.text.trim().takeIf { it != original.text.trim() }
        val score = draft.score.takeIf { it != original.score }
        val comments = draft.commentable.takeIf { it != original.commentable }
        require(text == null || text.isNotEmpty())
        require(score == null || score in 0..10)
        require(text != null || score != null || comments != null)
        val body = ReviewWriteDto(text = text, rating = score?.let(::ReviewScoreDto), commentable = comments)
        verified {
            val result = api.transport.patch<ReviewWriteResult, ReviewWriteDto>("/reviews/${review.id}", body, it)
            check(result.id == review.id)
        }
    }

    suspend fun deleteReview(review: OwnedReview) {
        requireOwner(review)
        verified { check(api.transport.delete<Boolean>("/reviews/${review.id}", it)) }
    }

    private fun requireOwner(review: OwnedReview) {
        require(review.id > 0 && review.animeId > 0 && review.authorId == profileId)
    }
}

@Serializable
private data class ReadingAuthorDto(val nickname: String = "", val id: Long = 0)

@Serializable
private data class ReadingCategoryDto(val title: String = "", val id: Int? = null)

@Serializable
private data class ReadingPostDto(
    val id: Long,
    val title: String = "",
    val category: ReadingCategoryDto? = null,
    val user: ReadingAuthorDto? = null,
    @SerialName("user_id") val userId: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0,
    @SerialName("preview_image") val image: String = "",
    @SerialName("content_preview") val preview: String = "",
    val content: String = "",
    val commentable: Boolean = true,
    val likes: ReadingVotes? = null,
    val animes: List<ReviewAnimeDto> = emptyList(),
)

@Serializable
private data class ReadingReviewsDto(
    val reviews: List<ReadingReviewDto>,
    @SerialName("can_add") val canAdd: Boolean = false,
)

@Serializable
private data class ReviewWriteDto(
    @SerialName("anime_id") val animeId: Long? = null,
    val text: String? = null,
    val rating: ReviewScoreDto? = null,
    val commentable: Boolean? = null,
)

@Serializable
private data class ReviewScoreDto(val average: Int)

@Serializable
private data class ReviewWriteResult(@SerialName("review_id") val id: Long)

@Serializable
private data class ReviewAnimeDto(
    val title: String = "",
    @SerialName("anime_id") val id: Long? = null,
) {
    fun asLink(fallbackId: Long? = null): ReadingAnime? {
        val animeId = id?.takeIf { it > 0 } ?: fallbackId ?: return null
        return ReadingAnime(animeId, title.readableText())
    }
}

@Serializable
private data class ReadingRatingDto(val average: Double? = null)

@Serializable
private data class ReadingReviewDto(
    @SerialName("review_id") val id: Long,
    @SerialName("anime_id") val animeId: Long = 0,
    val anime: ReviewAnimeDto? = null,
    val type: String = "approved",
    val commentable: Boolean = true,
    @SerialName("check_comment") val checkComment: String = "",
    @SerialName("user_id") val userId: Long = 0,
    val author: ReadingAuthorDto? = null,
    val nickname: String = "",
    val rating: ReadingRatingDto? = null,
    @SerialName("create_date") val createdAt: Long = 0,
    @SerialName("text_preview") val preview: String = "",
    @SerialName("text_html") val text: String = "",
    val likes: ReadingVotes? = null,
) {
    val authorId: Long?
        get() = author?.id?.takeIf { it > 0 } ?: userId.takeIf { it > 0 }

    val score: Double?
        get() = rating?.average?.takeIf { it in 0.0..10.0 }

    val authorName: String
        get() = author?.nickname.orEmpty().ifBlank { nickname }.readableText()

    // Both forms occur in feeds. Never attach a nested title to a different anime.
    val linkedId: Long?
        get() {
            val nested = anime?.id ?: 0L
            return when {
                animeId == 0L -> nested.takeIf { it > 0 }
                animeId > 0 && (nested == 0L || nested == animeId) -> animeId
                else -> null
            }
        }
}
