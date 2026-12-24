package me.yummydroid.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import me.yummydroid.app.AnimeCommentSubmission
import me.yummydroid.app.CommentSubmissionStatus
import me.yummydroid.app.PagingUiState
import me.yummydroid.app.R
import me.yummydroid.app.data.AnimeComment
import me.yummydroid.app.formatCommentTimestamp
import me.yummydroid.app.ui.components.focusRing

// DetailsCommentCard
@Composable
internal fun DetailsCommentCard(
    comment: AnimeComment,
    focusGridState: VisualFocusGridState?,
    focusIndex: Int,
    focusBlockKey: Any?,
    blockEntryIndex: Int,
) {
    val shape = RoundedCornerShape(8.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .visualFocusGridItemIfPresent(
                state = focusGridState,
                index = focusIndex,
                blockKey = focusBlockKey,
                blockEntryIndex = blockEntryIndex,
            )
            .focusRing(shape)
            .focusable(),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.70f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
    ) {
        DetailsCommentCardContent(comment)
    }
}

@Composable
private fun DetailsCommentCardContent(comment: AnimeComment) {
    Column(
        modifier = Modifier.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val commentDate = remember(comment.createdAtSeconds) {
            formatCommentTimestamp(comment.createdAtSeconds)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = comment.userName.ifBlank { uiText(UiStringKey.User) },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (commentDate.isNotBlank()) {
                Text(
                    text = commentDate,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                )
            }
        }
        Text(
            text = comment.text,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
internal fun DetailsCommentsPagingFooter(
    commentsPaging: PagingUiState,
    onRetry: () -> Unit,
    focusGridState: VisualFocusGridState?,
    focusIndex: Int,
    focusBlockKey: Any?,
) {
    when {
        commentsPaging.isLoadingMore -> DetailsCommentsLoadingFooter()
        commentsPaging.error != null -> DetailsCommentsErrorFooter(
            error = commentsPaging.error,
            onRetry = onRetry,
            modifier = Modifier.visualFocusGridItemIfPresent(
                state = focusGridState,
                index = focusIndex,
                blockKey = focusBlockKey,
                blockEntryIndex = focusIndex,
            ),
        )
    }
}

@Composable
private fun DetailsCommentsLoadingFooter() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LoadingIndicator()
    }
}

@Composable
private fun DetailsCommentsErrorFooter(
    error: String,
    onRetry: () -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        DialogActionButton(
            text = uiText(UiStringKey.Retry),
            primary = true,
            onClick = onRetry,
            modifier = modifier,
        )
    }
}

// DetailsCommentComposer
@Composable
internal fun DetailsCommentComposer(
    draft: String,
    sending: Boolean,
    onDraftChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    focusGridState: VisualFocusGridState?,
    inputFocusIndex: Int,
    sendFocusIndex: Int,
    focusBlockKey: Any?,
) {
    var editing by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }
    if (!editing) {
        DialogActionButton(
            text = uiText(R.string.ux_write_comment),
            modifier = Modifier.visualFocusGridItemIfPresent(
                state = focusGridState, index = inputFocusIndex,
                blockKey = focusBlockKey, blockEntryIndex = inputFocusIndex,
            ),
            onClick = { editing = true },
        )
        return
    }
    LaunchedEffect(field) { field.requestFocusSafely() }
    val canSubmit = !sending && draft.isNotBlank()
    OutlinedTextField(
        value = draft,
        onValueChange = onDraftChange,
        label = { Text(uiText(UiStringKey.Comment)) },
        minLines = 2,
        maxLines = 5,
        modifier = Modifier.focusRequester(field).navigationFocusTarget(textInput = true)
            .fillMaxWidth()
            .visualFocusGridItemIfPresent(
                state = focusGridState,
                index = inputFocusIndex,
                blockKey = focusBlockKey,
                blockEntryIndex = inputFocusIndex,
            )
            .padding(1.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DialogActionButton(
            text = uiText(UiStringKey.Send),
            primary = true,
            enabled = canSubmit,
            loading = sending,
            onClick = { onSubmit(draft.trim()) },
            modifier = Modifier.visualFocusGridItemIfPresent(
                state = focusGridState.takeIf { canSubmit },
                index = sendFocusIndex,
                blockKey = focusBlockKey,
                blockEntryIndex = inputFocusIndex,
            ),
        )
    }
}

// DetailsCommentsContent
internal data class DetailsCommentsContentState(
    val comments: List<AnimeComment>,
    val renderedCount: Int,
    val totalComments: Long,
    val commentsPaging: PagingUiState,
    val isAuthorized: Boolean,
    val expanded: Boolean,
    val draft: String,
    val sending: Boolean,
    val entryFocusRequester: FocusRequester?,
    val focusGridState: VisualFocusGridState?,
    val focusIndexOffset: Int,
    val focusIndices: DetailsCommentFocusIndices,
    val focusBlockKey: Any?,
)

internal data class DetailsCommentsContentActions(
    val onDraftChange: (String) -> Unit,
    val onExpandedChange: (Boolean) -> Unit,
    val onAddAnimeComment: (String) -> Unit,
    val onLoadMoreAnimeComments: () -> Unit,
)

@Composable
internal fun DetailsCommentsContent(
    state: DetailsCommentsContentState,
    actions: DetailsCommentsContentActions,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusEntryGroup(state.entryFocusRequester)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DetailsCommentsHeader(
            commentsCount = state.comments.size,
            totalComments = state.totalComments,
            expanded = state.expanded,
            onExpandedChange = actions.onExpandedChange,
            entryFocusRequester = state.entryFocusRequester,
            focusGridState = state.focusGridState,
            focusIndexOffset = state.focusIndexOffset,
            focusBlockKey = state.focusBlockKey,
        )
        if (!state.expanded) return@Column
        if (state.isAuthorized) {
            DetailsCommentComposer(
                draft = state.draft,
                sending = state.sending,
                onDraftChange = actions.onDraftChange,
                onSubmit = actions.onAddAnimeComment,
                focusGridState = state.focusGridState,
                inputFocusIndex = state.focusIndices.input,
                sendFocusIndex = state.focusIndices.send,
                focusBlockKey = state.focusBlockKey,
            )
        }
        repeat(state.renderedCount) { index ->
            DetailsCommentCard(
                comment = state.comments[index],
                focusGridState = state.focusGridState,
                focusIndex = state.focusIndices.commentsStart + index,
                focusBlockKey = state.focusBlockKey,
                blockEntryIndex = state.focusIndices.commentsStart,
            )
        }
        if (state.renderedCount < state.comments.size) return@Column
        DetailsCommentsPagingFooter(
            commentsPaging = state.commentsPaging,
            onRetry = actions.onLoadMoreAnimeComments,
            focusGridState = state.focusGridState,
            focusIndex = state.focusIndices.retry,
            focusBlockKey = state.focusBlockKey,
        )
    }
}

@Composable
private fun DetailsCommentsHeader(
    commentsCount: Int,
    totalComments: Long,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    entryFocusRequester: FocusRequester?,
    focusGridState: VisualFocusGridState?,
    focusIndexOffset: Int,
    focusBlockKey: Any?,
) {
    val progressText = when {
        commentsCount == 0 -> null
        totalComments > 0L -> {
            "$commentsCount ${uiText(UiStringKey.Of)} ${localizedViews(totalComments)} ${uiText(UiStringKey.Loaded)}"
        }
        else -> "$commentsCount ${uiText(UiStringKey.Loaded)}"
    }
    val focusModifier = when {
        focusGridState != null -> Modifier.visualFocusGridItem(
            state = focusGridState,
            index = focusIndexOffset,
            horizontal = true,
            vertical = true,
            blockKey = focusBlockKey,
            blockEntryIndex = focusIndexOffset,
        )
        entryFocusRequester != null -> Modifier.focusRequester(entryFocusRequester)
        else -> Modifier
    }
    AccordionHeader(
        title = uiText(UiStringKey.Comments),
        summary = progressText.orEmpty(),
        expanded = expanded,
        active = false,
        onClick = { onExpandedChange(!expanded) },
        sectionHeader = true,
        modifier = focusModifier,
    )
}

// DetailsCommentsSection
internal data class DetailsCommentFocusIndices(
    val input: Int,
    val send: Int,
    val commentsStart: Int,
    val retry: Int,
)

@Composable
internal fun DetailsCommentsSection(
    animeId: Long,
    profileId: Long?,
    submission: AnimeCommentSubmission?,
    comments: List<AnimeComment>,
    totalComments: Long,
    commentsPaging: PagingUiState,
    isAuthorized: Boolean,
    scrollState: ScrollState,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onAddAnimeComment: (String) -> Unit,
    onLoadMoreAnimeComments: () -> Unit,
    entryFocusRequester: FocusRequester? = null,
    focusGridState: VisualFocusGridState? = null,
    focusIndexOffset: Int = 0,
    focusBlockKey: Any? = null,
) {
    if (comments.isEmpty() && !isAuthorized) return
    var draft by remember(animeId, profileId) { mutableStateOf("") }
    LaunchedEffect(submission, animeId, profileId) {
        if (submission?.animeId == animeId && submission.profileId == profileId) {
            draft = submission.confirmedDraft(draft)
        }
    }
    val focusIndices = DetailsCommentFocusIndices(
        input = focusIndexOffset + 1,
        send = focusIndexOffset + 2,
        commentsStart = focusIndexOffset + if (isAuthorized) 3 else 1,
        retry = focusIndexOffset + (if (isAuthorized) 3 else 1) + comments.size,
    )
    val renderedCount = rememberRenderedCommentCount(animeId, expanded, comments.size)
    DetailsCommentsPagingEffect(
        expanded = expanded && renderedCount == comments.size,
        commentsCount = comments.size,
        commentsPaging = commentsPaging,
        scrollState = scrollState,
        onLoadMore = onLoadMoreAnimeComments,
    )
    DetailsCommentsContent(
        state = DetailsCommentsContentState(
            comments = comments,
            renderedCount = renderedCount,
            totalComments = totalComments,
            commentsPaging = commentsPaging,
            isAuthorized = isAuthorized,
            expanded = expanded,
            draft = draft,
            sending = submission?.status == CommentSubmissionStatus.Sending,
            entryFocusRequester = entryFocusRequester,
            focusGridState = focusGridState,
            focusIndexOffset = focusIndexOffset,
            focusIndices = focusIndices,
            focusBlockKey = focusBlockKey,
        ),
        actions = DetailsCommentsContentActions(
            onDraftChange = { draft = it },
            onExpandedChange = onExpandedChange,
            onAddAnimeComment = onAddAnimeComment,
            onLoadMoreAnimeComments = onLoadMoreAnimeComments,
        ),
    )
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

@Composable
private fun DetailsCommentsPagingEffect(
    expanded: Boolean,
    commentsCount: Int,
    commentsPaging: PagingUiState,
    scrollState: ScrollState,
    onLoadMore: () -> Unit,
) {
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(
        expanded,
        commentsCount,
        commentsPaging.canLoadMore,
        commentsPaging.isLoadingMore,
        commentsPaging.error,
    ) {
        if (!expanded || commentsPaging.error != null || !commentsPaging.canLoadMore ||
            commentsPaging.isLoadingMore) return@LaunchedEffect
        snapshotFlow { scrollState.maxValue - scrollState.value < 720 }
            .collectLatest { nearBottom -> if (nearBottom) currentOnLoadMore() }
    }
}
