package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.canHandleRootHomeBackToTop

// Loading, empty and error panes can retain the previous list's scroll offset.
// Only a currently displayed viewport can claim the input. Downloads can use
// their own viewport even when the regular home grid is absent.
internal fun LazyGridState.canHandleBrowseRootBackToTop(section: BrowseSection): Boolean =
    isScrollInProgress || canScrollBackward ||
        canHandleRootHomeBackToTop(true, section, firstVisibleItemIndex, firstVisibleItemScrollOffset)

internal fun rootHomeScroll(
    section: BrowseSection,
    grid: LazyGridState?,
    populated: Boolean,
    registered: Boolean = false,
    scroll: () -> Boolean,
): (() -> Boolean)? = scroll.takeIf {
    registered || populated && grid?.canHandleBrowseRootBackToTop(section) == true
}
