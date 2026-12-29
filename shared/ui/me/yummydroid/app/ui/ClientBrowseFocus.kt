package me.yummydroid.app.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.withFrameNanos
import me.yummydroid.app.BrowseSection
import kotlin.math.roundToInt

// Hosts supply mounted controls. A section header takes precedence on entry;
// when returning from a title, try its poster before the resume banner.
internal fun <T : Any> requestBrowseFocus(
    section: BrowseSection,
    editQuery: T? = null,
    schedule: T? = null,
    downloadsRefresh: T? = null,
    savedCard: T? = null,
    fromResume: Boolean = false,
    resume: T? = null,
    firstCard: T? = null,
    request: (T) -> Boolean,
    content: () -> Boolean,
): Boolean {
    val header = when (section) {
        BrowseSection.Catalog, BrowseSection.History -> editQuery
        BrowseSection.Schedule -> schedule
        BrowseSection.Downloads -> return downloadsRefresh?.let(request) == true || content()
    }
    return header?.let(request) == true ||
        (!fromResume && savedCard?.let(request) == true) ||
        (section == BrowseSection.Catalog && resume?.let(request) == true) ||
        firstCard?.let(request) == true || content()
}

// A LazyGrid attaches posters during layout, after the surrounding toolbar.
internal suspend fun restoreBrowseFocusAfterLayout(
    attempts: Int = 1,
    active: () -> Boolean = { true },
    request: suspend () -> Boolean,
): Boolean {
    repeat(attempts) {
        withFrameNanos { }
        if (!active()) return false
        if (request()) return true
    }
    return false
}

internal fun preferredBrowseGridRestoreIndex(
    retainedIndexOnOpen: Int,
    currentFocusedIndex: Int,
    itemCount: Int,
): Int? {
    return retainedIndexOnOpen.takeIf { it in 0 until itemCount }
        ?: currentFocusedIndex.takeIf { it in 0 until itemCount }
}

internal suspend fun LazyGridState.restoreBrowseCard(
    retainedIndexOnOpen: Int,
    currentFocusedIndex: Int,
    leadingItems: Int,
    itemCount: Int,
    focus: suspend (Int) -> Boolean,
): Boolean {
    if (itemCount <= 0) return false
    // Capture the selection before layout can send focus events from the outgoing layer.
    val retained = preferredBrowseGridRestoreIndex(retainedIndexOnOpen, currentFocusedIndex, itemCount)
    return restoreBrowseFocusAfterLayout {
        val target = retained ?: layoutInfo.visibleItemsInfo.asSequence()
            .map { it.index - leadingItems }
            .filter { it in 0 until itemCount }
            .minOrNull()
            ?: (firstVisibleItemIndex - leadingItems).coerceIn(0, itemCount - 1)
        focus(target)
    }
}

internal fun adjacentBrowseSection(sections: List<BrowseSection>, page: Int, step: Int): BrowseSection? {
    if (page !in sections.indices || (step != -1 && step != 1)) return null
    return sections.getOrNull(page + step)
}

internal fun resolveHorizontalBrowseSection(
    pagerSections: List<BrowseSection>,
    page: Int,
    direction: VisualGridDirection,
): BrowseSection? {
    val pageDelta = when (direction) {
        VisualGridDirection.Left -> -1
        VisualGridDirection.Right -> 1
        VisualGridDirection.Up,
        VisualGridDirection.Down -> return null
    }
    return adjacentBrowseSection(pagerSections, page, pageDelta)
}

internal fun resolveHomeBrowseBackState(
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPosition: Float,
    settledAtTarget: Boolean,
): HomeBrowseBackState {
    if (pagerSections.isEmpty()) {
        return HomeBrowseBackState(effectiveSection, settledAtStateSection = true)
    }
    val visiblePage = pagerPosition.roundToInt().coerceIn(0, pagerSections.lastIndex)
    return HomeBrowseBackState(
        visualSection = pagerSections[visiblePage],
        settledAtStateSection = settledAtTarget,
    )
}

internal data class HomeBrowseBackState(
    val visualSection: BrowseSection,
    val settledAtStateSection: Boolean,
)

// BrowseHomeFocus
internal data class BrowseFocusFirstRequests(
    val catalog: FocusFirstRequest,
    val schedule: FocusFirstRequest,
    val history: FocusFirstRequest,
)

internal fun resolveBrowseFocusFirstRequests(
    section: BrowseSection,
    persistentCatalogNonce: Long,
    transientNonce: Long,
): BrowseFocusFirstRequests {
    return BrowseFocusFirstRequests(
        catalog = FocusFirstRequest(
            persistentNonce = persistentCatalogNonce,
            transientNonce = transientNonce.takeIf { section == BrowseSection.Catalog } ?: 0L,
        ),
        schedule = FocusFirstRequest(
            transientNonce = transientNonce.takeIf { section == BrowseSection.Schedule } ?: 0L,
        ),
        history = FocusFirstRequest(
            transientNonce = transientNonce.takeIf { section == BrowseSection.History } ?: 0L,
        ),
    )
}
