package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.data.CommentRevision
import me.yummydroid.app.data.CommentTarget
import me.yummydroid.app.data.CommentVoter
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

internal enum class CommentControl { Thread, Reply, Edit, Delete, Actions }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CommentRow(
    comment: AnimeComment, discussion: AnimeDiscussionState, nested: Boolean,
    enabled: Boolean, profile: () -> Unit, vote: (Int) -> Unit,
    preferred: CommentControl?, onOpen: (CommentControl) -> Unit,
) {
    val viewer = discussion.viewer
    fun begin(control: CommentControl, action: DiscussionAction) {
        onOpen(control)
        discussion.begin(action, comment.id)
    }
    var revealed by rememberSaveable(comment.id, comment.text) { mutableStateOf(false) }
    val threaded = discussion.thread != null
    CommentSurface(nested, threaded) {
        CommentRowPreview(comment, revealed, profile, discussion, enabled, preferred, onOpen)
        if (!threaded && comment.childrenCount > 0) {
            DialogActionButton(
                uiText(R.string.social_replies, comment.childrenCount),
                { onOpen(CommentControl.Thread); discussion.openThread(comment.id) }, enabled = enabled,
                modifier = Modifier.padding(top = 8.dp).navigationEntryFocus(preferred == CommentControl.Thread),
            )
        }
        if (comment.deleted) return@CommentSurface
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        ) {
            if (comment.spoiler) CommentSpoilerToggle(revealed) { revealed = !revealed }
            if (viewer != null) {
                CommentEditingActions(viewer == comment.userId, enabled, preferred, ::begin)
            }
            ThreadVotes(comment, enabled, discussion.canVote(comment), vote)
        }
    }
}

@Composable
private fun CommentSurface(nested: Boolean, threaded: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val indent = if (nested) Modifier.replyIndent() else Modifier
    Surface(
        modifier = Modifier.fillMaxWidth().then(indent),
        shape = YummyRadii.mediumShape,
        color = if (threaded) Color.Transparent else yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = if (threaded) MaterialTheme.colorScheme.onSurface else yummySurfaceContentColor(YummySurfaceRole.Row),
    ) {
        Column(if (threaded) Modifier else Modifier.padding(12.dp), content = content)
    }
}

@Composable
private fun Modifier.replyIndent(): Modifier {
    val rule = MaterialTheme.colorScheme.outlineVariant
    return padding(start = 16.dp).drawBehind {
        val x = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width
        drawLine(rule, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
    }.padding(start = 16.dp)
}

@Composable
private fun CommentRowPreview(
    comment: AnimeComment, revealed: Boolean, profile: () -> Unit, discussion: AnimeDiscussionState,
    enabled: Boolean, preferred: CommentControl?, onOpen: (CommentControl) -> Unit,
) {
    CommentPreview(
        comment, reveal = revealed, footer = false, inset = false,
        onAuthor = profile.takeIf { comment.userId > 0 && !comment.deleted },
        authorEnabled = !discussion.sending,
    ) {
        if (!comment.deleted) {
            val label = uiText(R.string.client_comment_actions)
            ActionHint(label) {
                IconButton(
                    onClick = { onOpen(CommentControl.Actions); discussion.openActions(comment.id) },
                    enabled = enabled,
                    modifier = Modifier.navigationEntryFocus(preferred == CommentControl.Actions)
                        .navigationFocusTarget(enabled).focusRing(CircleShape, enabled),
                ) {
                    Icon(Icons.Default.MoreHoriz, label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun CommentSpoilerToggle(revealed: Boolean, toggle: () -> Unit) {
    TextButton(
        onClick = toggle, modifier = Modifier.navigationFocusTarget(),
        contentPadding = PaddingValues(horizontal = 8.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
        ),
    ) {
        Icon(
            if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
            null, modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(uiText(if (revealed) R.string.social_hide else R.string.social_spoiler))
    }
}

@Composable
private fun CommentEditingActions(
    own: Boolean, enabled: Boolean, preferred: CommentControl?, begin: (CommentControl, DiscussionAction) -> Unit,
) {
    TextButton(
        onClick = { begin(CommentControl.Reply, DiscussionAction.Reply) },
        enabled = enabled, modifier = Modifier.navigationEntryFocus(preferred == CommentControl.Reply)
            .navigationFocusTarget(enabled),
    ) {
        Text(uiText(R.string.social_reply))
    }
    if (own) {
        TextButton(
            onClick = { begin(CommentControl.Edit, DiscussionAction.Edit) },
            enabled = enabled, modifier = Modifier.navigationEntryFocus(preferred == CommentControl.Edit)
                .navigationFocusTarget(enabled),
        ) {
            Text(uiText(R.string.social_edit))
        }
        TextButton(
            onClick = { begin(CommentControl.Delete, DiscussionAction.Delete) },
            enabled = enabled, modifier = Modifier.navigationEntryFocus(preferred == CommentControl.Delete)
                .navigationFocusTarget(enabled),
        ) {
            Text(uiText(R.string.ui_delete), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun CommentActions(
    panel: CommentPanel, discussion: AnimeDiscussionState, openAuthor: (Long) -> Unit,
    back: () -> Unit, openUrl: (String) -> Unit, confirmReport: () -> Unit,
) {
    val title = when (panel) {
        is CommentPanel.Menu -> R.string.client_comment_actions
        is CommentPanel.Report -> return CommentReportDialog(panel.comment, discussion, back, openUrl, confirmReport)
        is CommentPanel.Voters -> R.string.comment_voters
        is CommentPanel.History -> R.string.comment_history
    }
    ShelfDialog(
        maxPanelWidth = 540.dp, onDismissRequest = back, paneTitle = uiText(title), confirmButton = null,
        scrollBody = panel is CommentPanel.Menu,
        text = {
            when (panel) {
                is CommentPanel.Menu -> CommentActionMenu(panel, discussion)
                is CommentPanel.Voters -> CommentRecordsList(panel.records, uiText(R.string.comment_no_votes)) { voter ->
                    VoterRow(voter) { openAuthor(voter.userId) }
                }
                is CommentPanel.History -> CommentRecordsList(panel.records, uiText(R.string.comment_no_edits)) { revision ->
                    RevisionRow(revision) { openAuthor(revision.current.userId) }
                }
                is CommentPanel.Report -> Unit
            }
        },
    )
}

@Composable
private fun CommentActionMenu(panel: CommentPanel.Menu, discussion: AnimeDiscussionState) {
    val comment = panel.comment
    Column {
        CommunityCaption(comment.authorName())
        DialogMenuRow(Icons.Default.Groups, uiText(R.string.comment_voters),
            preferred = panel.preferred == CommentMenuAction.Voters,
            onClick = discussion::openVoters)
        if (discussion.viewer != null) {
            DialogMenuRow(Icons.Default.History, uiText(R.string.comment_history),
                preferred = panel.preferred == CommentMenuAction.History, onClick = discussion::openHistory)
        }
        if (discussion.hasReported(comment.id)) CommunityCaption(uiText(R.string.comment_reported))
        else if (discussion.canReport(comment)) {
            DialogMenuRow(Icons.Default.Flag, uiText(R.string.comment_report),
                preferred = panel.preferred == CommentMenuAction.Report, onClick = discussion::requestReport)
        }
    }
}

@Composable
private fun CommentReportDialog(
    comment: AnimeComment, discussion: AnimeDiscussionState,
    back: () -> Unit, openUrl: (String) -> Unit, confirmReport: () -> Unit,
) {
    val unavailable = discussion.error == CommentFailure.Report && discussion.target == CommentTarget.Anime
    var browserFailed by remember { mutableStateOf(false) }
    ShelfDialog(
        maxPanelWidth = 460.dp, scrollBody = true, paneTitle = uiText(R.string.comment_report), onDismissRequest = back,
        text = {
            if (unavailable) {
                val message = if (browserFailed) R.string.ui_could_not_open_the_site else R.string.comment_report_unavailable
                Text(uiText(message), color = MaterialTheme.colorScheme.error)
            } else Column {
                Text(uiText(R.string.comment_report_confirm, comment.authorName()))
                CommentError(discussion)
            }
        },
        dismissButton = if (unavailable) null else ({
            DialogActionButton(
                uiText(R.string.ui_cancel), back, Modifier.navigationEntryFocus(!discussion.sending),
                enabled = !discussion.sending,
            )
        }),
        confirmButton = {
            if (unavailable) {
                DialogActionButton(uiText(R.string.comment_open_title), {
                    try {
                        openUrl("${DEFAULT_SITE_BASE_URL}catalog/item/${discussion.objectId}")
                    } catch (_: Exception) {
                        browserFailed = true
                    }
                }, Modifier.navigationEntryFocus(true))
            } else {
                DialogActionButton(
                    uiText(R.string.comment_report_send), confirmReport, loading = discussion.sending,
                    enabled = !discussion.sending, primary = true,
                )
            }
        },
    )
}

@Composable
private fun <T> CommentRecordsList(records: CommentRecords<T>, empty: String, row: @Composable (T) -> Unit) {
    CommentList(
        records.feed, if (records.unavailable) uiText(R.string.comment_info_unavailable) else empty,
        Modifier.heightIn(max = 480.dp),
    ) { _, record -> row(record.value) }
}

@Composable
private fun VoterRow(voter: CommentVoter, profile: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().navigationFocusTarget()
            .dpadClickable(YummyRadii.smallShape, profile).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (voter.avatarUrl.isBlank()) Icon(Icons.Default.AccountCircle, null, Modifier.size(36.dp))
        else PosterImage(voter.avatarUrl, null, Modifier.size(36.dp), cornerRadius = 8.dp)
        Text(voter.name.ifBlank { "ID ${voter.userId}" }, Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
        voter.vote?.let { vote ->
            Icon(
                if (vote > 0) Icons.Default.ThumbUp else Icons.Default.ThumbDown,
                uiText(if (vote > 0) R.string.social_like else R.string.social_dislike),
                Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun RevisionRow(revision: CommentRevision, profile: () -> Unit) {
    val current = revision.current
    val previous = revision.previous
    val preview = if (previous == null) current else current.copy(
        text = uiText(R.string.comment_revision, previous.text, current.text),
        spoiler = previous.spoiler || current.spoiler,
    )
    var revealed by rememberSaveable { mutableStateOf(false) }
    Surface(shape = YummyRadii.mediumShape, color = yummySurfaceColor(YummySurfaceRole.Panel)) {
        Column {
            CommentPreview(preview, reveal = revealed, footer = false, onAuthor = profile.takeIf { current.userId > 0 })
            if (preview.spoiler) {
                TextButton(onClick = { revealed = !revealed }, modifier = Modifier.navigationFocusTarget()) {
                    Text(uiText(if (revealed) R.string.social_hide else R.string.social_spoiler))
                }
            }
        }
    }
}

@Composable
private fun ThreadVoteCount(comment: AnimeComment, up: Boolean, label: String, color: Color) {
    Icon(
        if (up) Icons.Default.ThumbUp else Icons.Default.ThumbDown,
        label,
        modifier = Modifier.size(18.dp), tint = color,
    )
    Text((if (up) comment.likes else comment.dislikes).toString(),
        Modifier.padding(start = 6.dp), color = color, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun ThreadVotes(
    comment: AnimeComment, enabled: Boolean, canVote: Boolean, vote: (Int) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
        for (value in listOf(1, -1)) {
            val active = comment.vote == value
            val up = value == 1
            val color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            val label = uiText(if (up) R.string.social_like else R.string.social_dislike)
            val content: @Composable () -> Unit = {
                ThreadVoteCount(comment, up, label, color)
            }
            if (canVote) {
                ActionHint(label) {
                    TextButton(
                        onClick = { if (enabled) vote(value) },
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        // A pending vote is temporarily unavailable, but still owns D-pad focus.
                        modifier = Modifier.navigationFocusTarget().semantics {
                            selected = active
                            if (!enabled) disabled()
                        },
                    ) { content() }
                }
            } else {
                Row(Modifier.padding(end = if (up) 12.dp else 0.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) { content() }
            }
        }
    }
}
