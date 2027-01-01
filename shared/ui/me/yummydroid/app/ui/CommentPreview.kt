package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.formatCommentTimestamp
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

@Composable
internal fun CommentCard(
    comment: AnimeComment,
    modifier: Modifier = Modifier,
    onOpen: (() -> Unit)? = null,
) {
    val shape = YummyRadii.mediumShape
    Surface(
        modifier = modifier.fillMaxWidth()
            .then(if (onOpen == null) Modifier.focusRing(shape).focusable() else Modifier.dpadClickable(shape, onOpen)),
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Row),
        shape = shape,
    ) {
        CommentPreview(comment)
    }
}

@Composable
internal fun AnimeComment.authorName() = userName.ifBlank { uiText(R.string.ui_user) }

@Composable
private fun CommentAuthor(comment: AnimeComment, onAuthor: (() -> Unit)?, enabled: Boolean) {
    val author = comment.authorName()
    val date = remember(comment.createdAtSeconds) { formatCommentTimestamp(comment.createdAtSeconds) }
    val interaction = if (onAuthor != null) remember { MutableInteractionSource() } else null
    val highlighted = enabled && interaction != null &&
        (interaction.collectIsHoveredAsState().value || interaction.collectIsPressedAsState().value)
    val action = if (onAuthor == null) Modifier else {
        val label = uiText(R.string.social_author)
        Modifier.semantics { contentDescription = "$label · $author" }
            .navigationFocusTarget(enabled)
            .focusRing(YummyRadii.smallShape, enabled)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onAuthor)
            .padding(horizontal = 4.dp)
    }
    Row(
        modifier = action.heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CommentAvatar(comment.avatarUrl, author)
        Column(Modifier.weight(1f, fill = false)) {
            Text(
                author, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall,
                color = if (highlighted) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (date.isNotBlank()) Text(
                date, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CommentAvatar(avatarUrl: String, author: String) {
    val avatar = Modifier.size(36.dp).clip(CircleShape)
    if (avatarUrl.isNotBlank()) {
        PosterImage(url = avatarUrl, contentDescription = null, modifier = avatar)
    } else {
        val tint = MaterialTheme.colorScheme.primary
        Box(avatar.background(tint.copy(alpha = 0.14f)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            val name = author.trimStart()
            Text(
                name.take(if (name.firstOrNull()?.isHighSurrogate() == true) 2 else 1).uppercase(),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = tint,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun CommentPreview(
    comment: AnimeComment, reveal: Boolean = false, footer: Boolean = true, onAuthor: (() -> Unit)? = null,
    authorEnabled: Boolean = true,
    inset: Boolean = true,
    menu: @Composable () -> Unit = {},
) {
    Column(
        modifier = if (inset) Modifier.padding(12.dp) else Modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                CommentAuthor(comment, onAuthor, authorEnabled)
            }
            menu()
        }
        CommentPreviewText(comment, reveal, footer, onAuthor != null)
        if (footer && !comment.deleted) CommentPreviewFooter(comment)
    }
}

@Composable
private fun CommentPreviewText(comment: AnimeComment, reveal: Boolean, footer: Boolean, clickableAuthor: Boolean) {
    val text = when {
        comment.deleted -> uiText(R.string.social_removed)
        !comment.spoiler || reveal -> comment.text
        footer -> uiText(R.string.saved_threads_spoiler)
        else -> return
    }
    Text(
        text = text,
        modifier = if (clickableAuthor) Modifier.padding(horizontal = 4.dp) else Modifier,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun CommentPreviewFooter(comment: AnimeComment) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (vote in listOf(1, -1)) {
            val color = if (vote == comment.vote) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            Icon(
                if (vote == 1) Icons.Default.ThumbUp else Icons.Default.ThumbDown,
                uiText(if (vote == 1) R.string.social_like else R.string.social_dislike),
                modifier = Modifier.size(15.dp), tint = color,
            )
            Text(if (vote == 1) comment.likes.toString() else comment.dislikes.toString(),
                style = MaterialTheme.typography.labelMedium, color = color)
        }
        Text(
            if (comment.childrenCount > 0) uiText(R.string.social_replies, comment.childrenCount)
            else uiText(R.string.social_thread),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End, modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun CommentComposer(
    draft: String,
    sending: Boolean,
    onDraftChange: (String) -> Unit,
    onSubmit: () -> Unit,
    spoiler: Boolean,
    toggleSpoiler: () -> Unit,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    spoilerModifier: Modifier = Modifier,
    submitModifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            colors = shelfFieldColors(),
            value = draft,
            onValueChange = onDraftChange,
            label = { Text(uiText(if (spoiler) R.string.client_comment_spoiler else R.string.ui_comment)) },
            minLines = 1, maxLines = 4,
            shape = YummyRadii.actionShape,
            modifier = Modifier.weight(1f).navigationFocusTarget(textInput = true).then(inputModifier),
        )
        SpoilerToggle(spoiler, !sending, spoilerModifier, toggleSpoiler)
        DialogActionIconButton(
            Icons.AutoMirrored.Filled.Send, uiText(R.string.ui_send), onSubmit,
            modifier = submitModifier, enabled = !sending && draft.isNotBlank(), primary = true,
        )
    }
}

@Composable
internal fun DiscussionComposer(
    discussion: AnimeDiscussionState,
    draft: CommentDraft?,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
    post: ((String) -> Unit)? = null,
    posting: Boolean = false,
    inputModifier: Modifier = Modifier,
    spoilerModifier: Modifier = Modifier,
    submitModifier: Modifier = Modifier,
) {
    if (draft?.ready == false) {
        Box(modifier, contentAlignment = Alignment.Center) { LoadingIndicator() }
        return
    }
    val text = draft?.text ?: discussion.draft
    val sending = posting || discussion.sending
    CommentComposer(
        text, sending, { value ->
            discussion.draft = value
            draft?.change?.invoke(value)
        },
        onSubmit = {
            if (post != null) discussion.requestPost(text, post)
            else scope.launch { discussion.send(text) { draft?.submitted?.invoke(it) } }
        },
        spoiler = discussion.spoiler, toggleSpoiler = { discussion.spoiler = !discussion.spoiler },
        modifier = modifier,
        inputModifier = inputModifier, spoilerModifier = spoilerModifier,
        submitModifier = if (sending || text.isBlank()) Modifier else submitModifier,
    )
    if (draft?.error == true) Text(uiText(R.string.social_draft_failed), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun SpoilerToggle(active: Boolean, enabled: Boolean, modifier: Modifier = Modifier, toggle: () -> Unit) {
    DialogActionIconButton(
        Icons.Default.VisibilityOff, uiText(if (active) R.string.client_comment_clear_spoiler else R.string.client_comment_add_spoiler),
        toggle, modifier.semantics { selected = active }, primary = active, enabled = enabled,
    )
}

@Composable
internal fun DiscussionText(text: String, spoiler: Boolean) {
    var revealed by remember(text, spoiler) { mutableStateOf(false) }
    if (!spoiler || revealed) Text(text, style = MaterialTheme.typography.bodyMedium)
    if (spoiler) {
        DialogActionButton(uiText(if (revealed) R.string.social_hide else R.string.social_spoiler),
            { revealed = !revealed }, compact = true)
    }
}
