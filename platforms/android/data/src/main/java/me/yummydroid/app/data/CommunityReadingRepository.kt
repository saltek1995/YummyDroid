package me.yummydroid.app.data

suspend fun YummyAnimeRepository.getReadingPage(animeId: Long?, offset: Int = 0): ReadingPage {
    if (animeId != null) return getAnimeReviewPage(animeId, null, offset)
    return getNewsPage(offset)
}

suspend fun YummyAnimeRepository.getNewsPage(
    offset: Int = 0,
    animeId: Long? = null,
    ownerId: Long? = null,
    order: ReadingOrder = ReadingOrder.Newest,
    category: String? = null,
): ReadingPage = api.getNewsPage(offset, animeId, ownerId, order, category)

suspend fun YummyAnimeRepository.getAllReviews(
    offset: Int = 0,
    order: ReadingOrder = ReadingOrder.Newest,
): ReadingPage = api.getAllReviews(offset, order)

suspend fun YummyAnimeRepository.getAnimeReviewPage(
    animeId: Long,
    profileId: Long?,
    offset: Int = 0,
    order: ReadingOrder = ReadingOrder.Newest,
): ReadingPage {
    if (profileId != null) return reviews(profileId).getAnimeReviewPage(animeId, offset, order)
    return api.getAnimeReviewPage(animeId, offset, order = order)
}

suspend fun YummyAnimeRepository.getUserReviews(
    ownerId: Long,
    offset: Int = 0,
    status: ReviewStatus = ReviewStatus.Approved,
): ReadingPage = if (status == ReviewStatus.Approved) api.getUserReviews(ownerId, offset)
else reviews(ownerId).getUserReviews(ownerId, offset, status)

suspend fun YummyAnimeRepository.getReadingArticle(
    animeId: Long?,
    id: Long,
    profileId: Long? = null,
): ReadingArticle = when {
    animeId == null && profileId != null -> posts(profileId).getNewsArticle(id)
    animeId == null -> api.getNewsArticle(id)
    profileId != null -> reviews(profileId).getReviewArticle(animeId, id)
    else -> api.getReviewArticle(animeId, id)
}

private fun YummyAnimeRepository.reviews(profileId: Long) =
    ReviewSession(api, profileId) { authStorage?.tokenForProfile(profileId) }

suspend fun YummyAnimeRepository.createReview(profileId: Long, animeId: Long, draft: ReviewDraft): Long =
    reviews(profileId).createReview(animeId, draft)

suspend fun YummyAnimeRepository.editReview(profileId: Long, review: OwnedReview, draft: ReviewDraft) =
    reviews(profileId).editReview(review, draft)

suspend fun YummyAnimeRepository.deleteReview(profileId: Long, review: OwnedReview) =
    reviews(profileId).deleteReview(review)

suspend fun YummyAnimeRepository.voteReading(
    profileId: Long,
    animeId: Long?,
    id: Long,
    vote: Int,
): ReadingVotes? {
    require(id > 0 && (animeId == null || animeId > 0) && vote in -1..1)
    val kind = if (animeId == null) VoteKind.Post else VoteKind.Review
    return communityVotes.submit(profileId, VoteTarget(kind, id), vote)
}
