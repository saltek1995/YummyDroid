package me.yummydroid.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.R
import me.yummydroid.app.data.ReadingVotes
import me.yummydroid.app.data.VoteKind
import me.yummydroid.app.data.VoteTarget
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing

// The session provides confirmed totals and the latest queued or confirmed choice.
internal class ReadingVoting(
    val choice: () -> Int?,
    val submit: suspend (Int) -> ReadingVotes?,
    val totals: ReadingVotes? = null,
    val status: @Composable () -> Unit = {},
) {
    // A queue replay can confirm the previous tap before this click is dispatched.
    suspend fun vote(direction: Int) = submit(if (choice() == direction) 0 else direction)
}

@Composable
internal fun ReadingVoteBar(
    target: VoteTarget, votes: ReadingVotes?, onConfirmed: (ReadingVotes) -> Unit, voting: ReadingVoting?,
    discuss: (() -> Unit)? = null, edit: (() -> Unit)? = null, delete: (() -> Unit)? = null,
    request: ReadingOperation<Int> = rememberReadingOperation<Int>(),
) {
    val review = target.kind == VoteKind.Review
    fun vote(direction: Int) {
        if (voting == null) return
        request.run(direction) { voting.vote(direction)?.let(onConfirmed) }
    }
    ReadingFooter(
        votes = voting?.totals ?: votes, choice = voting?.choice?.invoke(), pending = request.pending,
        onVote = if (voting == null) null else ::vote,
        onDiscuss = discuss, onEdit = edit, onDelete = delete,
        likeLabel = uiText(R.string.social_like), dislikeLabel = uiText(R.string.social_dislike),
        discussionLabel = uiText(R.string.ui_comments),
        editLabel = uiText(if (review) R.string.reading_edit else R.string.reading_edit_post),
        deleteLabel = uiText(if (review) R.string.reading_delete else R.string.reading_delete_post),
    )
    if (!request.failed) voting?.status?.invoke()
    else ReadingError(uiText(R.string.reading_vote_failed))
}

@Composable
private fun ReadingFooter(
    votes: ReadingVotes?,
    choice: Int?,
    pending: Int?,
    onVote: ((Int) -> Unit)?,
    onDiscuss: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    likeLabel: String,
    dislikeLabel: String,
    discussionLabel: String,
    editLabel: String,
    deleteLabel: String,
) {
    val hasVotes = votes != null || onVote != null
    val buttons = listOfNotNull(onDiscuss, onEdit, onDelete).size
    if (!hasVotes && buttons == 0) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(YummySpacing.sm)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val layout = ReadingFooterLayout(maxWidth, scale, votes, onVote, buttons, onDiscuss)
            val gap = layout.gap
            val icon = YummySizes.actionSize
            @Composable fun Votes() {
                if (!hasVotes) return
                VoteOption(1, votes?.likes, likeLabel, layout.voteWidth, choice, pending, onVote)
                VoteOption(-1, votes?.dislikes, dislikeLabel, layout.voteWidth, choice, pending, onVote)
            }
            @Composable fun RowScope.Actions() {
                if (onDiscuss != null) ReadingControl(
                    Icons.Default.ChatBubbleOutline, discussionLabel, onDiscuss,
                    text = discussionLabel.takeIf { layout.textDiscussion },
                    modifier = when {
                        layout.textDiscussion && layout.twoRows -> Modifier.weight(1f)
                        layout.textDiscussion -> Modifier.widthIn(max = icon + 114.dp * scale)
                        else -> Modifier.width(icon)
                    },
                )
                if (onEdit != null) ReadingControl(Icons.Default.Edit, editLabel, onEdit)
                if (onDelete != null) ReadingControl(Icons.Default.DeleteOutline, deleteLabel, onDelete)
            }
            if (layout.twoRows) {
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) { Votes() }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap, Alignment.End)) { Actions() }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(gap)) {
                    Votes()
                    if (hasVotes && buttons > 0) Spacer(Modifier.weight(1f, fill = true))
                    Actions()
                }
            }
        }
    }
}

private class ReadingFooterLayout(
    maxWidth: Dp, scale: Float, votes: ReadingVotes?, onVote: ((Int) -> Unit)?,
    buttons: Int, onDiscuss: (() -> Unit)?,
) {
    private val hasVotes = votes != null || onVote != null
    val gap = if (maxWidth < 370.dp && onVote != null) 4.dp else 8.dp
    private val icon = YummySizes.actionSize
    private val actionSpace = (icon + gap) * buttons
    private val voteSpace = if (hasVotes) 76.dp * 2 * scale + gap else 0.dp
    private val voteMin = if (onVote != null && votes != null) 44.dp + 44.dp * scale else icon
    val twoRows = hasVotes && buttons > 0 && maxWidth < actionSpace + voteMin * 2 + gap * 2
    val textDiscussion = onDiscuss != null &&
        if (twoRows) maxWidth - (icon + gap) * (buttons - 1) >= 122.dp
        else maxWidth >= actionSpace + 114.dp * scale + voteSpace
    private val spaceForVotes = if (twoRows) maxWidth else maxWidth - actionSpace - (if (buttons == 0) 0.dp else gap) -
        if (textDiscussion) 114.dp * scale else 0.dp
    val voteWidth = ((spaceForVotes - gap) / 2).coerceIn(icon, 100.dp * scale)
}

@Composable
private fun VoteOption(
    direction: Int, count: Long?, label: String, voteWidth: Dp,
    choice: Int?, pending: Int?, onVote: ((Int) -> Unit)?,
) {
    val description = if (count == null) label else "$label · $count"
    val symbol = if (direction == 1) Icons.Default.ThumbUp else Icons.Default.ThumbDown
    if (onVote == null) {
        Row(
            Modifier.widthIn(max = voteWidth).heightIn(min = 32.dp)
                .semantics(mergeDescendants = true) { contentDescription = description },
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(symbol, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                count?.let { localizedViews(it) }.orEmpty(), style = MaterialTheme.typography.labelLarge,
                maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, 14.sp),
                overflow = TextOverflow.Ellipsis,
            )
        }
    } else {
        ReadingControl(
            symbol, description, { onVote(direction) },
            text = count?.let { localizedViews(it) }?.takeIf { voteWidth >= 64.dp },
            modifier = Modifier.width(if (count == null) YummySizes.actionSize else voteWidth),
            active = choice == direction, loading = pending == direction,
            enabled = pending == null || pending == direction,
        )
    }
}

@Composable
private fun ReadingControl(
    icon: ImageVector, label: String, onClick: () -> Unit,
    modifier: Modifier = Modifier, text: String? = null,
    active: Boolean? = null, loading: Boolean = false, enabled: Boolean = true,
) {
    ActionHint(label, modifier, enabled = text != label) {
        ShelfActionSurface(
            modifier = Modifier.height(YummySizes.actionSize).widthIn(min = YummySizes.actionSize)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = label
                    if (active != null) selected = active
                    if (!enabled || loading) disabled()
                },
            primary = active == true, enabled = enabled, loading = loading, onClick = onClick,
        ) { _, _ ->
            Row(
                Modifier.padding(horizontal = if (text == null) 0.dp else 8.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (loading) LoadingIndicator(Modifier.size(20.dp))
                else Icon(icon, null, Modifier.size(20.dp))
                if (text != null) Text(
                    text, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    autoSize = TextAutoSize.StepBased(10.sp, 14.sp), overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
