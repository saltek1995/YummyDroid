package me.yummydroid.app.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import me.yummydroid.app.R
import me.yummydroid.app.data.*
import me.yummydroid.app.formatCommentTimestamp
import me.yummydroid.app.ui.theme.YummySpacing

private fun ReadingRoute.canManage(article: ReadingArticle?): Boolean =
    profileId != null && (if (news) article?.ownedPost != null else article?.ownedReview != null)

// The route owns one feed. A picker, editor or conversation never creates a sibling feed.
@Composable
internal fun ReadingBrowserState.ReadingScreen(
    route: ReadingRoute,
    pages: ReadingPages,
    animeTitle: String = "",
    commentsAvailable: Boolean = true,
    onDismiss: () -> Unit,
    onAuthor: ((Long) -> Unit)?,
    onAnime: ((Long) -> Unit)?,
    load: suspend (animeId: Long?, id: Long) -> ReadingArticle,
    voteStatus: ClientVoteStatus?,
    submitVote: suspend (VoteTarget, Int) -> ReadingVotes?,
    discussion: @Composable (Long, CommentTarget, () -> Unit) -> Unit,
    loadCategories: suspend () -> List<PostCategory>,
    writer: ReadingWriter?,
) {
    val changes = route.updates()
    val query = query(route)
    val list = key(query, changes?.revision) {
        retainedFeed(pages, query, changes, rememberLazyListState())
    }
    var change by remember { mutableStateOf<ReadingChange?>(null) }
    fun complete(id: Long, result: ReadingChange) {
        close(restoreFocus = false)
        change = result
        changes?.changed(id)
    }
    val entry = current(changes)
    key(entry?.id) {
        val deletion = rememberReadingOperation<Unit>()
        val deleting = deletion.pending != null
        // Keep loaded content across a nested discussion or draft.
        var article by remember { mutableStateOf<ReadingArticle?>(null) }
        // After recreation, reload and recheck ownership before restoring a nested action.
        val panel = when (val requested = action) {
            ReadingAction.Edit, ReadingAction.Delete -> requested.takeIf { writer != null && route.canManage(article) }
            ReadingAction.Write -> requested.takeIf {
                writer != null && (if (route.news) route.canWritePost else route.profileId != null && route.animeId != null)
            }
            ReadingAction.Discussion -> requested.takeIf { article?.commentable == true && commentsAvailable }
            else -> requested
        }
        if (entry == null) {
            val notice = route.notice(change)
            ReadingSectionPage(route.heading(article = false), list.feed.scroll, onDismiss) {
                key(change) { ReadingToolbar(route, list) }
                if (notice.isNotBlank()) {
                    Text(notice, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.primary)
                }
                ReadingRows(route, list) {
                    change = null
                    open(it, changes?.revision ?: 0)
                }
            }
        } else {
            val scroll = articleScroll
            ReadingSectionPage(route.heading(article = true), scroll, { if (!deleting) close() }) {
                ReadingArticleView(
                    route, entry, article, scroll, animeTitle,
                    load = { load(route.reviewAnime(entry), entry.id) },
                    onLoaded = { article = it },
                    onAuthor = onAuthor.takeUnless { deleting || route.ownerId != null }, onAnime = onAnime.takeUnless { deleting },
                ) { content ->
                    if (deleting) {
                        LoadingIndicator()
                    } else {
                        val original = content.ownedReview
                        val published = original == null || original.status == ReviewStatus.Approved
                        val canManage = writer != null && route.canManage(content)
                        val target = route.voteTarget(entry.id)
                        val confirmed: (ReadingVotes) -> Unit = { article = content.copy(votes = it) }
                        ReadingVoteBar(
                            target, content.votes.takeIf { published }, confirmed,
                            voting = if (published) voteStatus?.reading(target, content.votes, confirmed) {
                                submitVote(target, it)
                            } else null,
                            discuss = if (content.commentable && commentsAvailable) ({ action = ReadingAction.Discussion }) else null,
                            edit = if (canManage) ({ action = ReadingAction.Edit }) else null,
                            delete = if (canManage) ({ action = ReadingAction.Delete }) else null,
                        )
                    }
                }
            }
        }
        when (panel) {
            null -> Unit
            ReadingAction.Discussion -> discussion(checkNotNull(entry).id, route.commentTarget) { action = null }
            ReadingAction.Filter, ReadingAction.Sort -> ReadingFilters(route.news, loadCategories) { change = null }
            ReadingAction.Write, ReadingAction.Edit -> checkNotNull(writer).Editor(
                if (panel == ReadingAction.Write) null else checkNotNull(article),
                route.animeId, animeTitle, ::complete, dismiss = { action = null },
            )
            ReadingAction.Delete -> {
                val owned = checkNotNull(article)
                ReadingConfirmation(
                    title = uiText(if (route.news) R.string.reading_delete_post else R.string.reading_delete),
                    question = uiText(if (route.news) R.string.reading_delete_post_prompt else R.string.reading_delete_prompt),
                    action = uiText(R.string.ui_delete),
                    error = uiText(if (route.news) R.string.reading_post_delete_failed else R.string.reading_delete_failed),
                    operation = deletion, onDismiss = { action = null },
                ) { complete(checkNotNull(writer).delete(owned), ReadingChange.Deleted) }
            }
        }
    }
}

@Composable
private fun ReadingBrowserState.ReadingToolbar(route: ReadingRoute, list: ReadingFeed) {
    val filter = route.news || route.ownReviews
    val sort = if (route.news || route.ownerId == null) order.readingDescription() else ""
    val showSort = sort.isNotBlank()
    val canWrite = route.canCreate(list)
    if (!filter && !showSort && !canWrite) return
    val filterLabel = when {
        route.news -> category?.title.orEmpty()
        route.ownReviews -> status.readingLabel()
        else -> ""
    }
    val summary = listOf(filterLabel, sort).filter(String::isNotBlank).joinToString(" · ")
    val focus = remember { returnToRow == null }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val compact = maxWidth < 440.dp * scale.coerceAtLeast(1f)
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            if (summary.isNotBlank()) Text(
                summary, Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (filter) {
                val active = category != null || status != ReviewStatus.Approved
                val label = uiText(if (route.news) R.string.reading_category else R.string.reading_review_status)
                DialogActionIconButton(
                    Icons.Default.FilterList, label, { action = ReadingAction.Filter },
                    Modifier.navigationEntryFocus(focus).semantics { selected = active }, primary = active,
                )
            }
            if (showSort) DialogActionIconButton(
                Icons.Default.SwapVert, uiText(R.string.ui_sorting), { action = ReadingAction.Sort },
                Modifier.navigationEntryFocus(focus && !filter).semantics { stateDescription = sort },
                primary = order != ReadingOrder.Newest,
            )
            if (canWrite) {
                val write = uiText(if (route.news) R.string.reading_write_post else R.string.reading_write)
                val entry = Modifier.navigationEntryFocus(focus && !filter && !showSort)
                val create = { action = ReadingAction.Write }
                if (!compact || summary.isBlank()) DialogActionButton(write, create, entry, primary = true)
                else DialogActionIconButton(Icons.Default.Edit, write, create, entry, primary = true)
            }
        }
    }
}

@Composable
private fun ReadingBrowserState.ReadingRows(
    route: ReadingRoute, list: ReadingFeed,
    onOpen: (ReadingSummary) -> Unit,
) {
    val feed = list.feed
    val id = remember(feed) { returnToRow }
    val requester = remember(feed) { FocusRequester() }
    var restoring by remember(feed) { mutableStateOf(id != null) }
    LaunchedEffect(feed) {
        rowRestored()
        if (!restoring) return@LaunchedEffect
        try {
            val index = feed.rows.indexOfFirst { it.id == id }
            if (index < 0) return@LaunchedEffect
            repeat(6) { attempt ->
                withFrameNanos { }
                if (feed.scroll.layoutInfo.visibleItemsInfo.any { it.key == id }) {
                    if (runCatching { requester.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                } else if (attempt == 0) {
                    feed.scroll.scrollToItem(index)
                }
            }
        } finally {
            restoring = false
        }
    }
    // A lateral drag cancels the press, without switching the route or starting a request.
    val viewport = Modifier.fillMaxSize().onPreviewKeyEvent {
        it.key == Key.DirectionLeft || it.key == Key.DirectionRight
    }.pointerInput(Unit) {
        detectHorizontalDragGestures { change, _ -> change.consume() }
    }
    if (feed.loading) LaunchedEffect(list, feed.nextOffset) { list.load() }
    ReadingScroll(feed.scroll, viewport, article = false) {
        items(feed.rows, key = { it.id }, contentType = { "article" }) { entry ->
            val focus = when {
                entry.id == id -> Modifier.focusRequester(requester)
                else -> Modifier.focusProperties { canFocus = !restoring }
            }
            ReadingListEntry(
                entry, !route.news, route.entryTitle(entry),
                remember(entry.createdAtSeconds) { formatCommentTimestamp(entry.createdAtSeconds) },
                entry.statusCaption(), focus,
            ) { onOpen(entry) }
        }
        val offset = feed.nextOffset
        item(key = "page-$offset") {
            when {
                feed.loading -> ReadingProgress()
                feed.failed -> ReadingRetry(feed.rows.isEmpty()) { feed.loading = true }
                offset == null && feed.rows.isEmpty() -> Text(route.emptyLabel(category, status))
                offset == null -> Unit
                !feed.manualLoad -> {
                    LaunchedEffect(list, offset) { feed.loading = true }
                    ReadingProgress()
                }
                else -> DialogActionButton(
                    uiText(R.string.social_more),
                    { feed.loading = true },
                    Modifier.navigationEntryFocus(feed.rows.isEmpty()),
                )
            }
        }
    }
}

@Composable
private fun ReadingArticleView(
    route: ReadingRoute, entry: ReadingSummary, article: ReadingArticle?, scroll: LazyListState,
    animeTitle: String,
    load: suspend () -> ReadingArticle, onLoaded: (ReadingArticle) -> Unit,
    onAuthor: ((Long) -> Unit)?, onAnime: ((Long) -> Unit)?,
    footer: @Composable (ReadingArticle) -> Unit,
) {
    var failed by remember { mutableStateOf(false) }
    if (article == null && !failed) LaunchedEffect(Unit) {
        try {
            onLoaded(load())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        if (article == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (failed) ReadingRetry(true) { failed = false } else ReadingProgress()
            }
        } else {
            val labels = ReadingArticleLabels(
                title = route.entryTitle(entry).ifBlank { animeTitle },
                date = remember(entry.createdAtSeconds) { formatCommentTimestamp(entry.createdAtSeconds) },
                status = entry.statusCaption(),
                emptyText = uiText(if (!route.news) R.string.reading_review_no_text else R.string.reading_no_text),
                moderationLabel = uiText(R.string.reading_moderation_note),
            )
            ReadingScroll(scroll, Modifier.weight(1f), article = true) {
                readingArticleContent(
                    entry, article, !route.news, labels,
                    onAuthor = onAuthor, onAnime = onAnime, currentAnimeId = route.animeId,
                )
            }
            footer(article)
        }
    }
}

@Composable
internal fun ReadingSectionPage(
    title: String, scroll: LazyListState, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) = WithDialogScroll(scroll) {
    ClientSectionPage(title, onBack, content = content)
}
