package me.yummydroid.app.ui

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import me.yummydroid.app.data.*

@Composable
internal fun CommunityReading(
    repository: YummyAnimeRepository,
    animeId: Long?,
    onDismiss: () -> Unit,
) {
    ReadingBrowser(repository, news = animeId == null, animeId = animeId, onDismiss = onDismiss)
}

@Composable
internal fun CommunityReviews(repository: YummyAnimeRepository, onDismiss: () -> Unit) {
    ReadingBrowser(repository, news = false, onDismiss = onDismiss)
}

@Composable
internal fun AnimeNews(repository: YummyAnimeRepository, animeId: Long, onDismiss: () -> Unit) {
    ReadingBrowser(repository, news = true, animeId = animeId, onDismiss = onDismiss)
}

@Composable
internal fun UserNews(repository: YummyAnimeRepository, ownerId: Long, onDismiss: () -> Unit) {
    ReadingBrowser(repository, news = true, ownerId = ownerId, onDismiss = onDismiss)
}

@Composable
internal fun ReadingBrowser(
    repository: YummyAnimeRepository,
    news: Boolean,
    animeId: Long? = null,
    ownerId: Long? = null,
    browser: ReadingBrowserState? = null,
    onAuthor: ((Long) -> Unit)? = null,
    session: CatalogCommunitySession? = null,
    onDismiss: () -> Unit,
) {
    val profileId = LocalCommunity.current?.profile?.id?.takeIf { it > 0 }
    key(news, animeId, ownerId, profileId) {
        val state = rememberSaveable(saver = readingStateSaver(session)) {
            session?.reading() ?: browser ?: ReadingBrowserState()
        }
        var author by rememberSaveable { mutableStateOf<Long?>(null) }
        val title = LocalEpisodeAnime.current?.takeIf { it.id == animeId }?.title.orEmpty()
        state.ReadingScreen(
            ReadingRoute(news, animeId, ownerId, profileId),
            pages = remember(repository) {
                ReadingPages(
                    repository, repository::getNewsPage, repository::getAnimeReviewPage,
                    repository::getUserReviews, repository::getAllReviews,
                )
            },
            animeTitle = title,
            commentsAvailable = LocalCommunity.current != null,
            onDismiss = onDismiss, onAuthor = onAuthor ?: { author = it }, onAnime = LocalOpenCommunityAnime.current,
            load = { target, id -> repository.getReadingArticle(target, id, profileId) },
            voteStatus = repository.voteStatus(profileId),
            submitVote = { target, vote -> repository.communityVotes.submit(checkNotNull(profileId), target, vote) },
            discussion = { id, target, dismiss -> CommentDirectory(id, target, dismiss) },
            loadCategories = repository::getPostCategories,
            writer = profileId?.let { owner ->
                if (news) ReadingWriter.Posts(
                    collectionLookup(repository), repository::getPostCategories,
                    save = { draft, post -> repository.savePost(owner, draft, post) },
                    remove = { repository.deletePost(owner, it) },
                ) else ReadingWriter.Reviews(
                    create = { id, draft -> repository.createReview(owner, id, draft) },
                    edit = { review, draft -> repository.editReview(owner, review, draft) },
                    remove = { repository.deleteReview(owner, it) },
                )
            },
        )
        author?.let { id ->
            CommunityPeople(repository, profileId, id, friends = false) { author = null }
        }
    }
}

// Save the query and opened card, without placing the feed or full article in saved state.
private fun readingStateSaver(session: CatalogCommunitySession?) = listSaver<ReadingBrowserState, Any?>(
    save = { state ->
        val category = state.category
        val action = state.action?.takeIf {
            it == ReadingAction.Write || it == ReadingAction.Edit || it == ReadingAction.Discussion
        }
        buildList {
            addAll(listOf(state.order.name, state.status.name, category?.id, category?.title, category?.uri, action?.name))
            state.current()?.let { entry ->
                addAll(listOf(
                    entry.id, entry.title, entry.author, entry.createdAtSeconds, entry.category,
                    entry.imageUrl, entry.rating, entry.authorId, entry.animeId, entry.reviewStatus?.name,
                ))
            }
        }
    },
    restore = { values ->
        val restored = ReadingBrowserState().apply {
            order = ReadingOrder.valueOf(values[0] as String)
            status = ReviewStatus.valueOf(values[1] as String)
            category = (values[2] as? Int)?.let { PostCategory(it, values[3] as String, values[4] as String) }
            action = (values[5] as? String)?.let(ReadingAction::valueOf)
            if (values.size > 6) open(ReadingSummary(
                values[6] as Long, values[7] as String, values[8] as String, values[9] as Long, "",
                values[10] as String, values[11] as String, values[12] as Double?, values[13] as Long?, values[14] as Long?,
                (values[15] as? String)?.let(ReviewStatus::valueOf),
            ), revision = 0)
        }
        session?.reading(restored) ?: restored
    },
)

@Composable
internal fun YummyAnimeRepository.readingVoting(
    profileId: Long?, target: VoteTarget, votes: ReadingVotes?,
    onConfirmed: (ReadingVotes) -> Unit, submit: suspend (Int) -> ReadingVotes?,
): ReadingVoting? = voteStatus(profileId)?.reading(target, votes, onConfirmed, submit)
