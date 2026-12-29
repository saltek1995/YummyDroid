package me.yummydroid.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySpacing

internal val LocalArticleScroll = staticCompositionLocalOf<ScrollableState?> { null }

@Composable
internal fun WithDialogScroll(scroll: LazyListState, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalArticleScroll provides scroll, content = content)

internal fun pageScrollDistance(key: Key, viewport: Int): Float? {
    if (viewport <= 0) return null
    return when (key) {
        Key.PageDown -> viewport * .85f
        Key.PageUp -> -viewport * .85f
        else -> null
    }
}

internal fun Modifier.articlePaging(): Modifier = composed {
    val state = LocalArticleScroll.current
    if (state == null) this else articlePaging(state)
}

@Composable
internal fun Modifier.articlePaging(state: ScrollableState): Modifier {
    val scope = rememberCoroutineScope()
    return navigationKeyPolicy { event ->
        if (!event.unmodified()) return@navigationKeyPolicy false
        val height = when (state) {
            is LazyListState -> state.layoutInfo.viewportSize.height
            is LazyGridState -> state.layoutInfo.viewportSize.height
            else -> return@navigationKeyPolicy false
        }
        val distance = pageScrollDistance(event.key, height) ?: return@navigationKeyPolicy false
        if (event.type == KeyEventType.KeyDown) scope.launch { state.scrollBy(distance) }
        true
    }
}

@Composable
internal fun ClientList(
    scroll: LazyListState,
    modifier: Modifier = Modifier,
    showScrollbar: Boolean = true,
    indicateOverflow: Boolean = false,
    spacing: Dp = YummySpacing.sm,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    rows: LazyListScope.() -> Unit,
) {
    val scrollbar = LocalClientInput.current.scrollbar.takeIf { showScrollbar }
    // A fixed viewport must keep its height when rows give way to a loading indicator.
    Box(Modifier.navigationScrollRegion(scroll).then(modifier).fillMaxWidth(), propagateMinConstraints = true) {
        val show = if (indicateOverflow) scroll.canScrollBackward || scroll.canScrollForward else scrollbar != null
        val end = if (show) 12.dp else 0.dp
        LazyColumn(
            state = scroll,
            modifier = Modifier.fillMaxWidth().padding(end = end),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = rows,
        )
        if (show) Box(Modifier.matchParentSize()) {
            if (scrollbar != null) scrollbar(scroll) else ChoiceScrollIndicator(scroll)
        }
    }
}

// Touch and remote input need a visible position cue without an extra focus target.
@Composable
private fun BoxScope.ChoiceScrollIndicator(scroll: LazyListState) {
    val color = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(4.dp)) {
        val indicator = scroll.scrollIndicatorState ?: return@Canvas
        val extent = indicator.viewportSize
        val content = indicator.contentSize
        if (extent <= 0 || content <= extent) return@Canvas
        val height = (size.height * extent / content).coerceIn(minOf(24.dp.toPx(), size.height), size.height)
        val fraction = when {
            !scroll.canScrollBackward -> 0f
            !scroll.canScrollForward -> 1f
            else -> (indicator.scrollOffset.toFloat() / (content - extent)).coerceIn(0f, 1f)
        }
        val radius = CornerRadius(size.width / 2)
        drawRoundRect(color.copy(alpha = .1f), cornerRadius = radius)
        drawRoundRect(color.copy(alpha = .55f), Offset(0f, (size.height - height) * fraction),
            Size(size.width, height), radius)
    }
}

@Composable
internal fun ReadingScroll(
    scroll: LazyListState, modifier: Modifier, article: Boolean, rows: LazyListScope.() -> Unit,
) {
    val viewport = if (!article) modifier else modifier
        .navigationEntryFocus(true).focusRing(YummyRadii.mediumShape).focusable()
    ClientList(
        scroll, viewport,
        spacing = if (article) YummySpacing.md else YummySpacing.sm,
        contentPadding = PaddingValues(horizontal = if (article) 6.dp else 0.dp, vertical = 6.dp),
        rows = rows,
    )
}
