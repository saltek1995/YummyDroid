package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.CommentSort
import me.yummydroid.app.ui.theme.YummySpacing

/** Positions are relative to the title section, even when it precedes other sections. */
internal class CommentSectionLayout(canPost: Boolean, rows: Int, retry: Boolean) {
    val input = 1 + CommentSort.entries.size
    val first = input + if (canPost) 3 else 0
    val footer = first + rows
    val size = footer + if (retry) 1 else 0
}

@Composable
internal fun CommentSection(
    discussion: AnimeDiscussionState,
    total: Long,
    active: Boolean,
    directoryOpen: Boolean = false,
    item: (Int, Int) -> Modifier = { _, _ -> Modifier },
    post: ((String) -> Unit)? = null,
    posting: Boolean = false,
    failedText: String? = null,
    thread: @Composable (CommentSession, () -> Unit) -> Unit,
) = key(discussion) {
    val session = rememberCommentSession()
    val feed = discussion.feed
    val scope = rememberCoroutineScope()
    val count = feed.rows.size
    val expanded = discussion.expanded
    val layout = CommentSectionLayout(discussion.canPost, count, feed.failed || discussion.refreshFailed)
    val rendered = rememberRenderedCommentCount(discussion.objectId, expanded, count)
    var near by remember { mutableStateOf(false) }
    val visible = active && expanded && !directoryOpen && discussion.thread == null
    var returning by remember { mutableStateOf(false) }
    if (directoryOpen) SideEffect { returning = true }
    if (visible && near && (feed.loading || returning)) LaunchedEffect(feed) {
        if (feed.loading) feed.load() else discussion.refresh()
        returning = false
    }
    if (discussion.thread != null) thread(session) { discussion.back() }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .onGloballyPositioned {
                val windowHeight = it.findRootCoordinates().size.height
                val top = it.positionInWindow().y
                near = top < windowHeight * 1.5f && top + it.size.height > -windowHeight * .5f
            },
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        val knownTotal = if (post == null && total > 0) total + discussion.posted else total
        val progress = when {
            count == 0 && knownTotal > 0 -> localizedViews(knownTotal)
            count == 0 -> ""
            knownTotal > 0 -> "$count ${uiText(R.string.ui_of)} ${localizedViews(knownTotal)} ${uiText(R.string.ui_loaded)}"
            else -> "$count ${uiText(R.string.ui_loaded)}"
        }
        AccordionHeader(
            uiText(R.string.ui_comments), item(0, 0), progress, expanded, active = false,
            onClick = { discussion.expanded = !expanded }, sectionHeader = true,
        )
        if (!expanded) return@Column
        DiscussionSortTabs(discussion) { index -> item(index + 1, 1) }
        if (discussion.canPost) {
            val editor = if (LocalSocialDrafts.current != null) discussion.commentDraft() else null
            DiscussionComposer(
                discussion, editor, scope, modifier = Modifier.fillMaxWidth(),
                post = post, posting = posting,
                inputModifier = item(layout.input, layout.input),
                spoilerModifier = item(layout.input + 1, layout.input),
                submitModifier = item(layout.input + 2, layout.input),
            )
            var seen by remember { mutableIntStateOf(discussion.posted) }
            if (discussion.posted > seen) {
                CommunityCaption(uiText(R.string.client_comment_sent))
                LaunchedEffect(discussion.posted) {
                    delay(4_000)
                    seen = discussion.posted
                }
            }
            if (discussion.thread == null) CommentError(discussion)
            if (failedText != null && (editor?.text ?: discussion.draft).commentText(discussion.spoiler) == failedText) {
                Text(uiText(R.string.comment_send_failed), color = MaterialTheme.colorScheme.error)
            }
        } else {
            CommunityCaption(uiText(R.string.client_comment_guest))
        }
        repeat(rendered) { index ->
            val comment = feed.rows[index]
            key(comment.id) {
                CommentCard(comment, item(layout.first + index, layout.first), onOpen = { discussion.openRoot(comment) })
            }
        }
        if (rendered < count) return@Column
        when {
            feed.loading || discussion.refreshing -> LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
            feed.failed || discussion.refreshFailed -> Row(
                modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    uiText(R.string.comment_load_failed), modifier = Modifier.weight(1f), maxLines = 2,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    overflow = TextOverflow.Ellipsis,
                )
                DialogActionButton(uiText(R.string.ui_retry), {
                    if (feed.failed) feed.loading = true else scope.launch { discussion.refresh() }
                }, item(layout.footer, layout.footer), primary = true)
            }
            count == 0 && feed.nextOffset == null -> CommunityCaption(uiText(R.string.client_comment_empty))
            visible && !returning && feed.nextOffset != null -> {
                // Use the section's own end. The title can have other sections below comments.
                Spacer(Modifier.fillMaxWidth().height(1.dp).onGloballyPositioned {
                    val windowHeight = it.findRootCoordinates().size.height
                    val y = it.positionInWindow().y
                    if (y in 0f..(windowHeight * 1.4f)) feed.loading = true
                })
            }
        }
    }
}

// Keep a restored scroll position valid immediately. On expansion, lay out the
// first screenful first and spread the remaining text work over subsequent frames.
@Composable
internal fun rememberRenderedCommentCount(animeId: Long, expanded: Boolean, count: Int): Int {
    var prepared by remember(animeId) { mutableIntStateOf(if (expanded) count else 0) }
    val initial = (currentWindowSizeDp().height / 72.dp).toInt() + 1
    val rendered = if (expanded) maxOf(initial, prepared).coerceAtMost(count) else 0
    LaunchedEffect(animeId, expanded, count, initial) {
        prepared = rendered
        while (expanded && prepared < count) {
            withFrameNanos { }
            prepared = minOf(count, prepared + 4)
        }
    }
    return rendered
}
