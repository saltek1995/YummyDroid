package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.CommentSort
import me.yummydroid.app.data.ReadingVotes
import me.yummydroid.app.ui.theme.YummySpacing

internal class CommentSession(
    val editors: SaveableStateHolder,
    val reported: MutableState<LongArray>,
)

@Composable
internal fun rememberCommentSession(): CommentSession {
    val editors = rememberSaveableStateHolder()
    val reported = rememberSaveable { mutableStateOf(longArrayOf()) }
    return remember(editors, reported) { CommentSession(editors, reported) }
}

internal class CommentDraft(
    val text: String,
    val ready: Boolean,
    val error: Boolean,
    val change: (String) -> Unit,
    val submitted: (String) -> Unit = {},
)

@Composable
internal fun CommentScreen(
    discussion: AnimeDiscussionState,
    session: CommentSession,
    onUser: (Long) -> Unit,
    onDismiss: () -> Unit,
    voteState: @Composable (AnimeComment, (ReadingVotes) -> Unit) -> AnimeComment,
    directThread: Boolean = false,
    animeTitle: String = "",
    openUrl: (String) -> Unit,
) = key(discussion.target.name, discussion.objectId, discussion.viewer) {
    val scope = key(discussion) { rememberCoroutineScope() }
    val current = discussion.thread
    val panel = discussion.panel
    val form = discussion.editor
    DiscussionEffects(discussion, current, form, panel, animeTitle)
    // Keep the draft attached while a reply, action menu or thread replaces the feed.
    val rootDraft = if (discussion.canPost && !directThread) discussion.commentDraft() else null
    val back = discussionBack(discussion, directThread, panel, form, onDismiss)

    // Only the active dialog owns input. Keep separate return targets and scroll states for the two lists.
    val feedFocus = remember(discussion.feed) { mutableStateOf<Pair<Long, CommentControl>?>(null) }
    val lastFocus = if (current == null) feedFocus else remember(current) {
        mutableStateOf<Pair<Long, CommentControl>?>(null)
    }
    if (form == null && panel == null) key(current) {
        DiscussionDialog(discussion, current, rootDraft, scope, lastFocus, onUser, voteState, back)
    }
    if (form != null) {
        DiscussionForm(discussion, session, form, scope, back)
    }
    if (panel != null) key(panel) {
        CommentActions(panel, discussion, onUser, back, openUrl) { scope.launch { discussion.confirmReport() } }
    }
}

@Composable
private fun DiscussionEffects(
    discussion: AnimeDiscussionState,
    current: CommunityFeed<AnimeComment>?,
    form: DiscussionEditor?,
    panel: CommentPanel?,
    animeTitle: String,
) {
    if (discussion.snapshots != null && current != null) {
        LaunchedEffect(current, current.rows, current.loading, current.failed, animeTitle) {
            discussion.saveReadThread(current, animeTitle)
        }
    }
    // The title can retain a discussion after its dialog has gone away.
    val captcha = LocalCaptchaRetry.current
    if (captcha != null) {
        val retry by rememberUpdatedState(captcha)
        DisposableEffect(discussion, current, form, panel) {
            discussion.captchaRetry = { failure, action -> retry(failure, action) }
            onDispose { discussion.captchaRetry = null }
        }
    }
}

private fun discussionBack(
    discussion: AnimeDiscussionState, directThread: Boolean, panel: CommentPanel?, form: DiscussionEditor?,
    onDismiss: () -> Unit,
): () -> Unit = {
    if (!discussion.sending) {
        val leavingRoot = directThread && panel == null && form == null
        if (leavingRoot || !discussion.back()) onDismiss()
    }
}

@Composable
private fun DiscussionForm(
    discussion: AnimeDiscussionState, session: CommentSession, form: DiscussionEditor,
    scope: CoroutineScope, back: () -> Unit,
) {
    val stateKey = "${form.target.id}:${form.action}"
    session.editors.SaveableStateProvider(stateKey) {
        val stored = if (form.action == DiscussionAction.Reply) discussion.commentDraft(form.rootId, form.target.id) else null
        CommentEditor(discussion, form, stored, back) { text ->
            scope.launch {
                if (discussion.sending || discussion.editor !== form) return@launch
                form.draft = text
                discussion.submitEditor {
                    stored?.submitted?.invoke(text)
                    session.editors.removeState(stateKey)
                }
            }
        }
    }
}

@Composable
private fun DiscussionDialog(
    discussion: AnimeDiscussionState,
    current: CommunityFeed<AnimeComment>?,
    rootDraft: CommentDraft?,
    scope: CoroutineScope,
    lastFocus: MutableState<Pair<Long, CommentControl>?>,
    onUser: (Long) -> Unit,
    voteState: @Composable (AnimeComment, (ReadingVotes) -> Unit) -> AnimeComment,
    back: () -> Unit,
) {
    val feed = current ?: discussion.feed
    val entry = remember(feed) { lastFocus.value }
    ShelfDialog(
        maxPanelWidth = if (current == null) DefaultShelfDialogWidth else 440.dp,
        paneTitle = uiText(if (current == null) R.string.ui_comments else R.string.client_comment_thread),
        onDismissRequest = back,
        confirmButton = null,
        text = {
            Box {
                Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
                    DiscussionHeading(discussion, current != null, entry == null)
                    val header = if (current != null) null else discussionHeader(discussion, rootDraft, scope)
                    CommentList(
                        feed, uiText(R.string.client_comment_empty),
                        Modifier.discussionListBounds(feed, current != null),
                        paged = current == null, header = header,
                        footer = if (current == null || discussion.canPost) null else ({
                            HorizontalDivider()
                            Text(
                                uiText(R.string.social_guest), Modifier.padding(top = 12.dp),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }),
                    ) { index, comment ->
                        DiscussionRow(
                            discussion, comment, current != null && index > 0, feed, scope,
                            entry, lastFocus, voteState, onUser,
                        )
                    }
                }
                // Keep the focused vote at the same position while the server responds.
                if (discussion.sending) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
    )
}

@Composable
private fun DiscussionHeading(discussion: AnimeDiscussionState, threaded: Boolean, focusSort: Boolean) {
    if (!threaded) DiscussionSortTabs(discussion, focusSelected = focusSort)
    if (threaded && discussion.snapshotFailed) {
        CommunityCaption(uiText(R.string.client_comment_snapshot_failed))
    }
    CommentError(discussion)
}

@Composable
private fun DiscussionRow(
    discussion: AnimeDiscussionState,
    comment: AnimeComment,
    nested: Boolean,
    feed: CommunityFeed<AnimeComment>,
    scope: CoroutineScope,
    entry: Pair<Long, CommentControl>?,
    lastFocus: MutableState<Pair<Long, CommentControl>?>,
    voteState: @Composable (AnimeComment, (ReadingVotes) -> Unit) -> AnimeComment,
    onUser: (Long) -> Unit,
) {
    val row = if (!discussion.canVote(comment)) comment else voteState(comment) { result ->
        discussion.confirmVote(comment.id, result)
    }
    CommentRow(
        row, discussion, nested = nested,
        enabled = !discussion.sending && !feed.loading,
        profile = { onUser(comment.userId) },
        vote = { value -> scope.launch { discussion.vote(comment.id, value, row.vote) } },
        preferred = entry?.takeIf { it.first == comment.id }?.second,
        onOpen = { lastFocus.value = comment.id to it },
    )
}

// The composer scrolls with the feed so a keyboard or a short window cannot hide the rows.
private fun discussionHeader(
    discussion: AnimeDiscussionState, rootDraft: CommentDraft?, scope: CoroutineScope,
): @Composable () -> Unit = {
    if (discussion.canPost) Column {
        DiscussionComposer(discussion, rootDraft, scope, modifier = Modifier.fillMaxWidth())
    } else CommunityCaption(uiText(R.string.client_comment_guest))
}

@Composable
private fun Modifier.discussionListBounds(feed: CommunityFeed<AnimeComment>, threaded: Boolean): Modifier {
    // Retain the last measured height only while reordering a visible list.
    val density = LocalDensity.current
    var previousHeight by remember(density) { mutableStateOf(0.dp) }
    val waiting = !threaded && feed.loading && feed.rows.isEmpty()
    return if (!threaded) heightIn(min = if (waiting) previousHeight else 0.dp, max = 530.dp)
        .onSizeChanged { if (!waiting) previousHeight = with(density) { it.height.toDp().coerceAtMost(530.dp) } }
    else heightIn(max = 540.dp)
}

@Composable
internal fun DiscussionSortTabs(
    discussion: AnimeDiscussionState, focusSelected: Boolean = false, item: ((Int) -> Modifier)? = null,
) {
    val sorts = CommentSort.entries
    val index = sorts.indexOf(discussion.order)
    val motion = rememberTabMotion(index, sorts.size)
    val focus = remember { List(sorts.size) { FocusRequester() } }
    val step: (Int) -> Boolean = { direction ->
        val next = sorts.getOrNull(index + direction)
        if (next != null) discussion.sortBy(next)
        next != null
    }
    Row(
        Modifier.fillMaxWidth().tabSwipe(motion, onStep = step).tabEdge { direction ->
            if (!step(direction)) return@tabEdge false
            focus[index + direction].requestFocusSafely()
            true
        },
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        sorts.forEachIndexed { slot, sort ->
            val selected = slot == index
            val label = when (sort) {
                CommentSort.New -> R.string.client_comment_new
                CommentSort.Popular -> R.string.social_top
                CommentSort.Old -> R.string.client_comment_old
            }
            CatalogListTab(
                uiText(label), selected, { discussion.sortBy(sort) },
                Modifier.weight(1f).then(item?.invoke(slot) ?: Modifier).navigationEntryFocus(focusSelected && selected)
                    .focusRequester(focus[slot]).navigationFocusTarget(),
                motion, slot, compact = true,
            )
        }
    }
}

@Composable
internal fun <T> CommentList(
    feed: CommunityFeed<T>, empty: String, modifier: Modifier = Modifier,
    paged: Boolean = true,
    header: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    row: @Composable (Int, T) -> Unit,
) {
    if (feed.loading) LaunchedEffect(feed) { feed.load() }
    ClientList(feed.scroll, modifier, indicateOverflow = true) {
        if (header != null) item(key = "composer") { header() }
        itemsIndexed(feed.rows, key = { _, value -> feed.id(value) }) { index, item -> row(index, item) }
        if (feed.hasListStatus(paged)) item {
            CommentListStatus(feed, empty, paged)
        }
        if (footer != null) item(key = "guest") { footer() }
    }
}

private fun CommunityFeed<*>.hasListStatus(paged: Boolean) =
    loading || failed || (paged && nextOffset != null) || rows.isEmpty()

@Composable
private fun CommentListStatus(feed: CommunityFeed<*>, empty: String, paged: Boolean) {
    when {
        feed.loading -> LoadingIndicator()
        feed.failed -> Column {
            Text(uiText(R.string.comment_load_failed), color = MaterialTheme.colorScheme.error)
            DialogActionButton(uiText(R.string.ui_retry), { feed.loading = true })
        }
        paged && feed.nextOffset != null -> DialogActionButton(uiText(R.string.social_more), { feed.loading = true })
        feed.rows.isEmpty() -> Text(empty)
    }
}

@Composable
internal fun CommentError(discussion: AnimeDiscussionState) {
    val failure = discussion.error ?: return
    val message = when (failure) {
        CommentFailure.Send -> R.string.client_comment_send_failed
        CommentFailure.Change -> R.string.client_comment_change_failed
        CommentFailure.Vote -> R.string.client_comment_vote_failed
        CommentFailure.Report -> R.string.client_comment_report_failed
        CommentFailure.Captcha -> R.string.desktop_captcha_required
    }
    Text(uiText(message), color = MaterialTheme.colorScheme.error)
}
