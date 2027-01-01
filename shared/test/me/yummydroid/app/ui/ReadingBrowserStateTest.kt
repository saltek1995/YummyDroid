package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.*

class ReadingBrowserStateTest {
    @Test
    fun returningToTheSameFeedRetainsItButChangingReaderOwnerOrRevisionReloads() {
        val browser = ReadingBrowserState()
        val source = Any()
        val query = browser.query(ReadingRoute(true, animeId = null, ownerId = 12, profileId = 42))
        val changes = ReadingChanges()
        fun feed(reader: Any = source, request: ReadingQuery = query) = browser.retainedFeed(
            ReadingPages(
                reader,
                news = { _, _, _, _, _ -> error("Unexpected news load") },
                animeReviews = { _, _, _, _ -> error("Unexpected title load") },
                userReviews = { _, _, _ -> error("Unexpected author load") },
                reviews = { _, _ -> error("Unexpected reviews load") },
            ), request, changes,
        )
        val original = feed()
        assertSame(original, feed(request = query.copy()))
        changes.changed(8)
        val refreshed = feed()
        assertNotSame(original, refreshed)
        val otherReader = feed(reader = Any())
        assertNotSame(refreshed, otherReader)
        val current = feed()
        val anotherAuthor = query.copy(route = query.route.copy(ownerId = 83))
        assertNotSame(current, feed(request = anotherAuthor))
    }

    @Test
    fun paginationKeepsTheOriginalFiltersAndPrivateReviewStatusStaysWithTheAuthor() = runBlocking {
        val state = ReadingBrowserState().apply {
            order = ReadingOrder.Best
            category = PostCategory(2, "Site", "site_news")
            status = ReviewStatus.Waiting
        }
        val user = ReadingRoute(false, animeId = null, ownerId = 42, profileId = 42)
        val own = state.query(user)
        val guest = state.query(user.copy(profileId = null))
        val other = state.query(user.copy(ownerId = 7))
        val news = state.query(user.copy(news = true))
        assertEquals(ReviewStatus.Declined, state.query(user, ReviewStatus.Declined).status)
        assertEquals(ReviewStatus.Approved, state.query(user.copy(profileId = null), ReviewStatus.Declined).status)
        assertEquals(ReviewStatus.Waiting, state.status)
        state.order = ReadingOrder.Newest
        state.category = null
        state.status = ReviewStatus.Approved
        val statuses = mutableListOf<Pair<Long, ReviewStatus>>()
        val page = ReadingPage(emptyList(), null)
        val pages = ReadingPages(
            Any(),
            news = { offset, anime, owner, order, category ->
                assertEquals(20, offset)
                assertNull(anime)
                assertEquals(42L, owner)
                assertEquals(ReadingOrder.Best, order)
                assertEquals("site_news", category)
                page
            },
            animeReviews = { _, _, _, _ -> error("Unexpected title load") },
            userReviews = { id, _, status -> statuses.add(id to status); page },
            reviews = { _, _ -> error("Unexpected reviews load") },
        )
        assertSame(page, pages.load(news, 20))
        for (request in listOf(own, guest, other)) pages.load(request, 10)
        assertEquals(
            listOf(42L to ReviewStatus.Waiting, 42L to ReviewStatus.Approved, 7L to ReviewStatus.Approved),
            statuses,
        )
    }

    @Test
    fun postsAndReviewsWithTheSameIdHaveIndependentDiscussionAndVoteTargets() {
        val news = ReadingRoute(true, animeId = 3, ownerId = null, profileId = 42)
        val reviews = news.copy(news = false)
        val entry = ReadingSummary(7, "Title", "Author", 1, "", animeId = 3)
        assertEquals(CommentTarget.Post, news.commentTarget)
        assertEquals(VoteTarget(VoteKind.Post, 7), news.voteTarget(entry.id))
        assertNull(news.reviewAnime(entry))
        assertEquals(CommentTarget.Review, reviews.commentTarget)
        assertEquals(VoteTarget(VoteKind.Review, 7), reviews.voteTarget(entry.id))
        assertEquals(3L, reviews.reviewAnime(entry))
    }

    @Test
    fun editsInvalidateTheSameArticleAcrossRoutesWithoutAffectingOtherAuthorsOrReviews() {
        val viewer = ReadingUpdates(42)
        val route = ReadingRoute(true, null, null, 42)
        val feed = assertNotNull(viewer.forRoute(route))
        val profile = assertNotNull(viewer.forRoute(route.copy(ownerId = 12)))
        val reviews = assertNotNull(viewer.forRoute(route.copy(news = false)))
        val article = ReadingSummary(7, "Title", "Author", 1, "")
        val browser = ReadingBrowserState()
        browser.open(article, feed.revision)
        profile.changed(9)
        assertSame(article, browser.current(feed))
        profile.changed(7)
        assertNull(browser.current(feed))
        assertSame(article, browser.current(reviews))
        assertNull(viewer.forRoute(route.copy(profileId = 83)))
        assertNull(ReadingUpdates(null).forRoute(route.copy(profileId = null)))
        browser.open(article, feed.revision)
        assertSame(article, browser.current(feed))
    }
}
