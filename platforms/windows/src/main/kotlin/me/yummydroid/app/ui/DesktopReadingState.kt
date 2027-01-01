package me.yummydroid.app.ui

import androidx.compose.runtime.*
import me.yummydroid.app.data.*

internal val LocalReviewSession = staticCompositionLocalOf<ReviewSession?> { null }
internal val LocalPostSession = staticCompositionLocalOf<PostSession?> { null }

internal fun DesktopVoteSession.readingVoting(target: VoteTarget, totals: ReadingVotes?) =
    voteStatus.reading(target, { totals }) { submit(target, it) }

internal fun desktopReadingPages(api: YummyAnimeApi, reader: ReviewSession? = null) = ReadingPages(
    source = reader ?: api,
    news = api::getNewsPage,
    animeReviews = { id, _, offset, order ->
        reader?.getAnimeReviewPage(id, offset, order) ?: api.getAnimeReviewPage(id, offset, order = order)
    },
    userReviews = { id, offset, status ->
        reader?.getUserReviews(id, offset, status) ?: api.getUserReviews(id, offset)
    },
    reviews = api::getAllReviews,
)

private class WindowReadingAccess(
    token: String?, viewerId: Long?, news: Boolean,
    postSession: PostSession?, reviewSession: ReviewSession?, voting: DesktopVoteSession?,
) {
    val credential = token?.takeIf { it.isNotBlank() && viewerId != null && viewerId > 0 }
    private val viewer = viewerId.takeIf { credential != null }
    val posts = postSession?.takeIf { news && it.profileId == viewer }
    val reviews = reviewSession?.takeIf { !news && it.profileId == viewer }
    val votes = voting?.takeIf { it.owner == viewer }
}

@Composable
internal fun ReadingBrowserState.WindowReader(
    api: YummyAnimeApi, news: Boolean, animeId: Long?, ownerId: Long?,
    token: String?, viewerId: Long?, onAnime: ((Long) -> Unit)?, onUser: (Long) -> Unit, onDismiss: () -> Unit,
    animeTitle: String = "",
) {
    val access = WindowReadingAccess(
        token, viewerId, news, LocalPostSession.current, LocalReviewSession.current, LocalDesktopVotes.current,
    )
    val readerToken = access.credential
    val posts = access.posts
    val reviews = access.reviews
    val votes = access.votes
    val route = ReadingRoute(news, animeId, ownerId, posts?.profileId ?: reviews?.profileId)
    key(api, route, token, viewerId, posts, reviews) {
        ReadingScreen(
            route, remember(api, reviews) { desktopReadingPages(api, reviews) }, animeTitle,
            onDismiss = onDismiss, onAuthor = onUser, onAnime = onAnime,
            load = { title, id ->
                if (title == null) posts?.getNewsArticle(id) ?: api.getNewsArticle(id, readerToken)
                else reviews?.getReviewArticle(title, id) ?: api.getReviewArticle(title, id, readerToken)
            },
            voteStatus = votes?.voteStatus,
            submitVote = { target, value -> checkNotNull(votes).submit(target, value) },
            discussion = { id, target, dismiss ->
                AnimeDiscussion(api, id, readerToken, viewerId, onUser, dismiss, target)
            },
            loadCategories = api::getPostCategories,
            writer = posts?.let { owner ->
                ReadingWriter.Posts(collectionLookup(api, token = null), api::getPostCategories, owner::savePost, owner::deletePost)
            } ?: reviews?.let { ReadingWriter.Reviews(it::createReview, it::editReview, it::deleteReview) },
        )
    }
}
