package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics

internal val LocalShelfPrefetchEnabled = compositionLocalOf { true }
internal val LocalCatalogExitDown = compositionLocalOf<(() -> Boolean)?> { null }

@Composable
internal fun <T : Any> RetainedShelfPages(
    active: T, previous: T?, content: @Composable (T, Boolean) -> Unit,
) {
    val retain = LocalClientInput.current.keepAdjacentPages
    val pages = if (retain && previous != null && previous != active) listOf(active, previous) else listOf(active)
    RetainedTabPages(pages, Modifier.fillMaxSize(), content = content)
}

// The first key is current. The rest are previously visited pages with data.
// Only the current page participates in layout, focus, accessibility and paging.
// Keep data loading outside this host or gate it with active, never by visibility alone.
@Composable
internal fun <T> RetainedTabPages(
    pages: List<T>,
    modifier: Modifier = Modifier,
    prefetchEnabled: Boolean = true,
    content: @Composable (T, Boolean) -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            pages.forEachIndexed { index, page ->
                key(page) {
                    val active = index == 0
                    CompositionLocalProvider(
                        LocalUiControlEffectsEnabled provides (active && LocalUiControlEffectsEnabled.current),
                        LocalShelfPrefetchEnabled provides (active && prefetchEnabled && LocalShelfPrefetchEnabled.current),
                    ) {
                        Box(
                            modifier = if (active) Modifier else Modifier.clearAndSetSemantics { },
                            propagateMinConstraints = true,
                        ) { content(page, active) }
                    }
                }
            }
        },
    ) { children, constraints ->
        val shown = children.first().measure(constraints)
        layout(shown.width, shown.height) { shown.place(0, 0) }
    }
}
