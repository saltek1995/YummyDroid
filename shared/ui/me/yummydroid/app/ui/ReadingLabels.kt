package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import me.yummydroid.app.R
import me.yummydroid.app.data.PostCategory
import me.yummydroid.app.data.ReadingOrder
import me.yummydroid.app.data.ReadingSummary
import me.yummydroid.app.data.ReviewStatus

@Composable
internal fun ReadingRoute.heading(article: Boolean) = uiText(when {
    article && !news -> R.string.reading_review
    article -> R.string.reading_article
    !news -> R.string.reading_reviews
    animeId != null -> R.string.reading_anime_news
    ownerId != null -> R.string.profile_posts
    else -> R.string.reading_news
})

@Composable
internal fun ReadingRoute.emptyLabel(category: PostCategory?, status: ReviewStatus) =
    uiText(if (news) {
        when {
            category != null -> R.string.reading_empty_category
            ownerId != null -> R.string.reading_empty_posts
            else -> R.string.reading_empty_news
        }
    } else emptyReviewsLabel(status))

private fun ReadingRoute.emptyReviewsLabel(status: ReviewStatus) = when {
    animeId != null -> R.string.reading_reviews_empty
    ownReviews -> when (status) {
        ReviewStatus.Approved -> R.string.reading_empty_approved
        ReviewStatus.Waiting -> R.string.reading_empty_waiting
        ReviewStatus.Declined -> R.string.reading_empty_declined
    }
    ownerId != null && status == ReviewStatus.Approved -> R.string.reading_user_empty
    else -> R.string.reading_no_reviews
}

@Composable
internal fun ReadingRoute.entryTitle(entry: ReadingSummary): String {
    val reviewer = !news && animeId != null
    return when {
        news -> entry.title.ifBlank { uiText(R.string.reading_post_id, entry.id) }
        reviewer -> entry.author.ifBlank { entry.authorId?.let { "ID $it" } ?: uiText(R.string.ui_user) }
        else -> entry.title.ifBlank {
            entry.animeId?.let { uiText(R.string.reading_anime_id, it) } ?: entry.author
        }
    }
}

@Composable
internal fun ReadingOrder.readingDescription() = uiText(when (this) {
    ReadingOrder.Newest -> R.string.social_new
    ReadingOrder.Oldest -> R.string.social_old
    ReadingOrder.Best -> R.string.reading_best_first
})

@Composable
internal fun ReviewStatus.readingLabel() = uiText(when (this) {
    ReviewStatus.Approved -> R.string.reading_approved
    ReviewStatus.Waiting -> R.string.reading_waiting
    ReviewStatus.Declined -> R.string.reading_declined
})

@Composable
internal fun ReadingSummary.statusCaption() = when (reviewStatus) {
    ReviewStatus.Declined -> uiText(R.string.reading_rejected)
    ReviewStatus.Waiting -> uiText(R.string.reading_waiting)
    else -> ""
}
