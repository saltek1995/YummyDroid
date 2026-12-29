package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import me.yummydroid.app.R
import me.yummydroid.app.data.*

internal enum class ReadingChange { Submitted, Saved, Deleted }

@Composable
internal fun ReadingRoute.notice(change: ReadingChange?) = when (change) {
    null -> ""
    ReadingChange.Saved -> uiText(R.string.reading_saved)
    ReadingChange.Deleted -> uiText(if (news) R.string.reading_post_deleted else R.string.reading_deleted)
    ReadingChange.Submitted -> uiText(if (news) R.string.reading_post_sent else R.string.reading_review_sent)
}

// Bound to one authenticated reader. Both hosts use the same editor and completion rules.
internal sealed interface ReadingWriter {
    class Posts(
        val lookup: CollectionLookup,
        val categories: suspend () -> List<PostCategory>,
        val save: suspend (PostDraft, OwnedPost?) -> Long,
        val remove: suspend (OwnedPost) -> Unit,
    ) : ReadingWriter

    class Reviews(
        val create: suspend (Long, ReviewDraft) -> Long,
        val edit: suspend (OwnedReview, ReviewDraft) -> Unit,
        val remove: suspend (OwnedReview) -> Unit,
    ) : ReadingWriter
}

@Composable
internal fun ReadingWriter.Editor(
    article: ReadingArticle?, animeId: Long?, animeTitle: String,
    changed: (Long, ReadingChange) -> Unit, dismiss: () -> Unit,
) {
    val result = if (article == null) ReadingChange.Submitted else ReadingChange.Saved
    when (this) {
        is ReadingWriter.Posts -> {
            val original = article?.ownedPost
            val anime = animeId?.takeIf { original == null }?.let { ReadingAnime(it, animeTitle) }
            ReadingPostEditor(lookup, categories, original, anime, dismiss) { draft ->
                changed(save(draft, original), result)
            }
        }
        is ReadingWriter.Reviews -> {
            val original = article?.ownedReview
            ReviewEditorForm(original, { draft ->
                val id = if (original == null) create(checkNotNull(animeId), draft) else {
                    edit(original, draft)
                    original.id
                }
                changed(id, result)
            }, dismiss)
        }
    }
}

internal suspend fun ReadingWriter.delete(article: ReadingArticle): Long = when (this) {
    is ReadingWriter.Posts -> checkNotNull(article.ownedPost).also { remove(it) }.id
    is ReadingWriter.Reviews -> checkNotNull(article.ownedReview).also { remove(it) }.id
}
