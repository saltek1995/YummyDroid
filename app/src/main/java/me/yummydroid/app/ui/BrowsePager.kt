package me.yummydroid.app.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import me.yummydroid.app.BrowseSection

// BrowsePagerBinding
internal data class BrowsePagerBinding(
    val runtime: BrowsePagerRuntime,
    val pagerPage: Int,
    val usePager: Boolean,
    val pagerSettledAtTarget: Boolean,
    val focusRequestNonce: Long,
    val onSectionSelected: (BrowseSection) -> Unit,
    val onHorizontalExit: (Int, VisualGridDirection) -> Boolean,
)

internal data class BrowseSectionFocusPlan(
    val keepTabsFocused: Boolean,
    val requestContentFocus: Boolean,
)

@Composable
internal fun rememberBrowsePagerBinding(
    active: Boolean,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    usePager: Boolean,
    dpadFocusEnabled: Boolean,
    dpadLayerFocusRequestNonce: Long,
    runtime: BrowsePagerRuntime,
    focusableContentSections: Set<BrowseSection>,
    onBrowseSectionChange: (BrowseSection) -> Unit,
    onHomeBrowseBackStateChange: (HomeBrowseBackState) -> Unit,
    onRequestSectionTabsFocus: (BrowseSection, Boolean) -> Boolean,
): BrowsePagerBinding {
    val pagerPage = pagerSections.indexOf(effectiveSection).takeIf { it >= 0 } ?: 0
    val presentation = rememberBrowsePagerPresentation(
        effectiveSection = effectiveSection,
        pagerSections = pagerSections,
        pagerPage = pagerPage,
        usePager = usePager,
        runtime = runtime,
    )
    BrowsePagerBindingEffects(
        active = active,
        effectiveSection = effectiveSection,
        pagerSections = pagerSections,
        pagerPage = pagerPage,
        usePager = usePager,
        dpadFocusEnabled = dpadFocusEnabled,
        runtime = runtime,
        pagerPosition = presentation.visiblePage.toFloat(),
        onBrowseSectionChange = onBrowseSectionChange,
        onHomeBrowseBackStateChange = onHomeBrowseBackStateChange,
        onRequestSectionTabsFocus = onRequestSectionTabsFocus,
    )
    val selectSection = rememberBrowseSectionSelector(
        runtime = runtime,
        effectiveSection = effectiveSection,
        pagerSections = pagerSections,
        pagerPage = pagerPage,
        usePager = usePager,
        dpadFocusEnabled = dpadFocusEnabled,
        focusableContentSections = focusableContentSections,
        onRequestSectionTabsFocus = onRequestSectionTabsFocus,
        onBrowseSectionChange = onBrowseSectionChange,
    )
    return createBrowsePagerBinding(
        runtime = runtime,
        pagerPage = pagerPage,
        usePager = usePager,
        presentation = presentation,
        focusRequestNonce = dpadLayerFocusRequestNonce + runtime.pageFocusRequestNonce,
        pagerSections = pagerSections,
        selectSection = selectSection,
    )
}

@Composable
private fun BrowsePagerBindingEffects(
    active: Boolean,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    usePager: Boolean,
    dpadFocusEnabled: Boolean,
    runtime: BrowsePagerRuntime,
    pagerPosition: Float,
    onBrowseSectionChange: (BrowseSection) -> Unit,
    onHomeBrowseBackStateChange: (HomeBrowseBackState) -> Unit,
    onRequestSectionTabsFocus: (BrowseSection, Boolean) -> Boolean,
) {
    BrowsePagerControlledTransitionEffect(
        active = active,
        effectiveSection = effectiveSection,
        pagerSections = pagerSections,
        pagerPage = pagerPage,
        usePager = usePager,
        dpadFocusEnabled = dpadFocusEnabled,
        runtime = runtime,
        onRequestSectionTabsFocus = onRequestSectionTabsFocus,
    )
    BrowsePagerSettlementEffect(
        active = active,
        effectiveSection = effectiveSection,
        pagerSections = pagerSections,
        pagerPage = pagerPage,
        usePager = usePager,
        runtime = runtime,
        onBrowseSectionChange = onBrowseSectionChange,
    )
    BrowseHomeBackStateEffect(
        active = active,
        effectiveSection = effectiveSection,
        pagerSections = pagerSections,
        pagerPage = pagerPage,
        usePager = usePager,
        runtime = runtime,
        pagerPosition = pagerPosition,
        onHomeBrowseBackStateChange = onHomeBrowseBackStateChange,
    )
}

@Composable
private fun rememberBrowseSectionSelector(
    runtime: BrowsePagerRuntime,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    usePager: Boolean,
    dpadFocusEnabled: Boolean,
    focusableContentSections: Set<BrowseSection>,
    onRequestSectionTabsFocus: (BrowseSection, Boolean) -> Boolean,
    onBrowseSectionChange: (BrowseSection) -> Unit,
): (BrowseSection, Boolean) -> Boolean {
    val latestOnBrowseSectionChange by rememberUpdatedState(onBrowseSectionChange)
    return { section, keepTabsFocused ->
        runtime.selectSection(
            section = section,
            effectiveSection = effectiveSection,
            pagerSections = pagerSections,
            pagerPage = pagerPage,
            usePager = usePager,
            dpadFocusEnabled = dpadFocusEnabled,
            keepTabsFocused = keepTabsFocused,
            targetContentFocusable = section in focusableContentSections,
            onRequestSectionTabsFocus = onRequestSectionTabsFocus,
            onBrowseSectionChange = latestOnBrowseSectionChange,
        )
    }
}

private fun createBrowsePagerBinding(
    runtime: BrowsePagerRuntime,
    pagerPage: Int,
    usePager: Boolean,
    presentation: BrowsePagerPresentation,
    focusRequestNonce: Long,
    pagerSections: List<BrowseSection>,
    selectSection: (BrowseSection, Boolean) -> Boolean,
): BrowsePagerBinding {
    return BrowsePagerBinding(
        runtime = runtime,
        pagerPage = pagerPage,
        usePager = usePager,
        pagerSettledAtTarget = presentation.pagerSettledAtTarget,
        focusRequestNonce = focusRequestNonce,
        onSectionSelected = { section -> selectSection(section, true) },
        onHorizontalExit = { page, direction ->
            val targetSection = resolveHorizontalBrowseSection(pagerSections, page, direction)
            targetSection != null && selectSection(targetSection, false)
        },
    )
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
    return pagerSections.getOrNull(page + pageDelta)
}

private fun BrowsePagerRuntime.selectSection(
    section: BrowseSection,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    usePager: Boolean,
    dpadFocusEnabled: Boolean,
    keepTabsFocused: Boolean,
    targetContentFocusable: Boolean,
    onRequestSectionTabsFocus: (BrowseSection, Boolean) -> Boolean,
    onBrowseSectionChange: (BrowseSection) -> Unit,
): Boolean {
    if (section !in pagerSections) return false
    val focusPlan = resolveBrowseSectionFocusPlan(
        keepTabsFocused = keepTabsFocused,
        dpadFocusEnabled = dpadFocusEnabled,
        targetContentFocusable = targetContentFocusable,
    )
    if (section == effectiveSection) {
        if (focusPlan.keepTabsFocused) onRequestSectionTabsFocus(section, false)
        return true
    }
    applySectionFocusPlan(section, focusPlan, onRequestSectionTabsFocus)
    if (usePager) {
        prepareSectionTransition(
            targetPage = pagerSections.indexOf(section),
            sourcePage = pagerPage,
            requestContentFocus = focusPlan.requestContentFocus,
        )
    }
    onBrowseSectionChange(section)
    return true
}

internal fun resolveBrowseSectionFocusPlan(
    keepTabsFocused: Boolean,
    dpadFocusEnabled: Boolean,
    targetContentFocusable: Boolean = true,
): BrowseSectionFocusPlan {
    val keepSafeFocusOnTabs = dpadFocusEnabled && (keepTabsFocused || !targetContentFocusable)
    return BrowseSectionFocusPlan(
        keepTabsFocused = keepSafeFocusOnTabs,
        requestContentFocus = dpadFocusEnabled && !keepSafeFocusOnTabs,
    )
}

private fun BrowsePagerRuntime.applySectionFocusPlan(
    section: BrowseSection,
    plan: BrowseSectionFocusPlan,
    onRequestSectionTabsFocus: (BrowseSection, Boolean) -> Boolean,
) {
    keepTabsFocusedForSectionChange = plan.keepTabsFocused
    pendingTabsFocusSection = section.takeIf { plan.keepTabsFocused }
    suppressedContentFocusSection = section.takeIf { plan.keepTabsFocused }
    if (plan.keepTabsFocused) onRequestSectionTabsFocus(section, false)
}

private fun BrowsePagerRuntime.prepareSectionTransition(
    targetPage: Int,
    sourcePage: Int,
    requestContentFocus: Boolean,
) {
    programmaticScrollTarget = targetPage
    transitionFocusSourcePage = sourcePage.takeIf { requestContentFocus }
    requestContentFocusOnFinish = requestContentFocus
}

// BrowsePagerPresentation
internal data class BrowsePagerPresentation(
    val visiblePage: Int,
    val pagerSettledAtTarget: Boolean,
)

@Composable
internal fun rememberBrowsePagerPresentation(
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    usePager: Boolean,
    runtime: BrowsePagerRuntime,
): BrowsePagerPresentation {
    // Only the indicator needs sub-page motion. Rebuilding the catalog for every
    // fraction of a swipe can skip the entire transition on a busy first load.
    val presentation by remember(runtime, effectiveSection, pagerSections, pagerPage, usePager) {
        derivedStateOf {
            val alignment = runtime.alignment()
            BrowsePagerPresentation(
                visiblePage = (alignment.currentPage + alignment.offset).roundToInt(),
                pagerSettledAtTarget = isBrowsePagerSettledAtTarget(
                    effectiveSection, pagerSections, pagerPage, usePager, alignment,
                ),
            )
        }
    }
    return presentation
}

internal fun isBrowsePagerSettledAtTarget(
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    usePager: Boolean,
    alignment: PagerAlignmentState,
): Boolean {
    if (effectiveSection !in pagerSections) return false
    return !usePager ||
        (!alignment.isScrollInProgress &&
            alignment.currentPage == pagerPage &&
            abs(alignment.offset) <= PagerEffectAlignmentTolerance)
}

// BrowsePagerRuntime
internal class BrowsePagerRuntime(
    val pagerState: PagerState,
    val pageStateHolder: SaveableStateHolder,
    initialSection: BrowseSection,
) {
    var suppressedContentFocusSection by mutableStateOf<BrowseSection?>(null)
    var transitionFocusSourcePage by mutableStateOf<Int?>(null)
    var requestContentFocusOnFinish by mutableStateOf(false)
    var pageFocusRequestNonce by mutableLongStateOf(0L)
    var pageFocusRequestSection by mutableStateOf(initialSection)
    var keepTabsFocusedForSectionChange by mutableStateOf(false)
    var pendingTabsFocusSection by mutableStateOf<BrowseSection?>(null)
    var programmaticScrollTarget by mutableStateOf<Int?>(null)
    var wasAligned by mutableStateOf(false)

    fun hasPagerTransition(): Boolean {
        return pagerState.isScrollInProgress ||
            programmaticScrollTarget != null ||
            transitionFocusSourcePage != null
    }

    fun alignment(): PagerAlignmentState {
        return PagerAlignmentState(
            isScrollInProgress = pagerState.isScrollInProgress,
            settledPage = pagerState.settledPage,
            currentPage = pagerState.currentPage,
            offset = pagerState.currentPageOffsetFraction,
        )
    }

    fun isSettledAt(page: Int): Boolean = alignment().isSettledAt(page)

    fun releaseFocusTransition() {
        transitionFocusSourcePage = null
        requestContentFocusOnFinish = false
    }

    fun finishProgrammaticTarget(targetPage: Int, currentTargetPage: Int) {
        if (programmaticScrollTarget != targetPage) return
        if (currentTargetPage != targetPage) return
        if (!isSettledAt(targetPage)) return
        val shouldRequestContentFocus = transitionFocusSourcePage != null
        programmaticScrollTarget = null
        transitionFocusSourcePage = null
        val requestContentFocus = requestContentFocusOnFinish && shouldRequestContentFocus
        requestContentFocusOnFinish = false
        if (requestContentFocus) {
            pageFocusRequestNonce += 1L
        }
    }
}

@Composable
internal fun rememberBrowsePagerRuntime(
    initialPage: Int,
    initialSection: BrowseSection,
    pageCount: () -> Int,
): BrowsePagerRuntime {
    val pageStateHolder = rememberSaveableStateHolder()
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = pageCount)
    return remember(pagerState, pageStateHolder) {
        BrowsePagerRuntime(pagerState, pageStateHolder, initialSection)
    }
}

// BrowsePagerControlledTransition
@Composable
internal fun BrowsePagerControlledTransitionEffect(
    active: Boolean,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    usePager: Boolean,
    dpadFocusEnabled: Boolean,
    runtime: BrowsePagerRuntime,
    onRequestSectionTabsFocus: (BrowseSection, Boolean) -> Boolean,
) {
    val sectionChanged = runtime.pageFocusRequestSection != effectiveSection
    val alignmentRequired = usePager && runtime.programmaticScrollTarget == pagerPage
    UiControlEffect(
        active,
        effectiveSection,
        pagerSections,
        pagerPage,
        usePager,
        dpadFocusEnabled,
        operation = UiControlOperation.PageTransitionLatest,
        enabled = shouldRunBrowsePagerControlledTransition(
            sectionChanged = sectionChanged,
            alignmentRequired = alignmentRequired,
            wasAligned = runtime.wasAligned,
        ),
    ) {
        val retainTabs = sectionChanged && runtime.keepTabsFocusedForSectionChange
        if (sectionChanged) {
            val requestPageFocus = canRequestPageFocus(usePager, dpadFocusEnabled, runtime)
            // Back changes the model without going through the tab selector. Claim
            // its target before focus work can suspend and settlement sees the old page.
            if (usePager && effectiveSection in pagerSections && !runtime.isSettledAt(pagerPage)) {
                runtime.programmaticScrollTarget = pagerPage
            }
            runtime.pageFocusRequestSection = effectiveSection
            if (!retainTabs) {
                runtime.pendingTabsFocusSection = null
                if (requestPageFocus) {
                    runtime.pageFocusRequestNonce += 1L
                }
            }
        }
        if (retainTabs) {
            retainSectionTabFocus(
                effectiveSection = effectiveSection,
                dpadFocusEnabled = dpadFocusEnabled,
                runtime = runtime,
                onRequestSectionTabsFocus = onRequestSectionTabsFocus,
            )
        }
        alignBrowsePagerTarget(
            active = active,
            effectiveSection = effectiveSection,
            pagerSections = pagerSections,
            pagerPage = pagerPage,
            usePager = usePager,
            runtime = runtime,
        )
    }
}

internal fun shouldRunBrowsePagerControlledTransition(
    sectionChanged: Boolean,
    alignmentRequired: Boolean,
    wasAligned: Boolean,
): Boolean = sectionChanged || alignmentRequired || !wasAligned

private suspend fun retainSectionTabFocus(
    effectiveSection: BrowseSection,
    dpadFocusEnabled: Boolean,
    runtime: BrowsePagerRuntime,
    onRequestSectionTabsFocus: (BrowseSection, Boolean) -> Boolean,
) {
    val targetFocusSection = runtime.pendingTabsFocusSection ?: effectiveSection
    runtime.pendingTabsFocusSection = null
    runtime.keepTabsFocusedForSectionChange = false
    if (dpadFocusEnabled) {
        withFrameNanos { }
        if (runtime.suppressedContentFocusSection == targetFocusSection) {
            onRequestSectionTabsFocus(targetFocusSection, false)
        }
    }
}

private fun canRequestPageFocus(
    usePager: Boolean,
    dpadFocusEnabled: Boolean,
    runtime: BrowsePagerRuntime,
): Boolean {
    return dpadFocusEnabled &&
        (!usePager ||
            (runtime.programmaticScrollTarget == null && runtime.transitionFocusSourcePage == null))
}

// BrowsePagerSettlementEffect
@Composable
internal fun BrowsePagerSettlementEffect(
    active: Boolean,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    usePager: Boolean,
    runtime: BrowsePagerRuntime,
    onBrowseSectionChange: (BrowseSection) -> Unit,
) {
    val latestOnBrowseSectionChange by rememberUpdatedState(onBrowseSectionChange)
    val latestEffectiveSection by rememberUpdatedState(effectiveSection)
    LaunchedEffect(active, runtime.pagerState, pagerPage, effectiveSection, pagerSections) {
        if (!usePager) return@LaunchedEffect
        snapshotFlow { runtime.alignment() }
            .distinctUntilChanged()
            .collect { alignment ->
                settleBrowsePagerAlignment(
                    active = active,
                    alignment = alignment,
                    effectiveSection = latestEffectiveSection,
                    pagerSections = pagerSections,
                    pagerPage = pagerPage,
                    runtime = runtime,
                    onBrowseSectionChange = latestOnBrowseSectionChange,
                )
            }
    }
}

internal suspend fun settleBrowsePagerAlignment(
    active: Boolean,
    alignment: PagerAlignmentState,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    runtime: BrowsePagerRuntime,
    onBrowseSectionChange: (BrowseSection) -> Unit,
) {
    if (!active) {
        restoreInactivePagerTarget(alignment, pagerPage, runtime)
        return
    }
    // The controlled effect launches its work in another coroutine. Until it
    // accepts the new section, the pager still reports the previous settled page.
    if (runtime.pageFocusRequestSection != effectiveSection || !runtime.wasAligned) return
    if (consumePendingPagerTarget(runtime, pagerPage)) return
    val settledSection = settledBrowseSection(alignment, effectiveSection, pagerSections) ?: return
    if (alignment.currentPage != alignment.settledPage || abs(alignment.offset) > PagerEffectAlignmentTolerance) {
        runtime.pagerState.scrollToPage(alignment.settledPage)
    }
    if (settledSection != effectiveSection) onBrowseSectionChange(settledSection)
}

private suspend fun restoreInactivePagerTarget(
    alignment: PagerAlignmentState,
    pagerPage: Int,
    runtime: BrowsePagerRuntime,
) {
    if (alignment.currentPage != pagerPage || abs(alignment.offset) > PagerEffectAlignmentTolerance) {
        runtime.pagerState.scrollToPage(pagerPage)
    }
}

private fun consumePendingPagerTarget(
    runtime: BrowsePagerRuntime,
    pagerPage: Int,
): Boolean {
    val programmaticTarget = runtime.programmaticScrollTarget
    if (programmaticTarget == null && runtime.transitionFocusSourcePage == null) return false
    if (programmaticTarget != null && runtime.isSettledAt(programmaticTarget)) {
        runtime.finishProgrammaticTarget(programmaticTarget, pagerPage)
    }
    return true
}

private fun settledBrowseSection(
    alignment: PagerAlignmentState,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
): BrowseSection? {
    if (alignment.isScrollInProgress || effectiveSection !in pagerSections) return null
    return pagerSections.getOrNull(alignment.settledPage)
}

private const val PagerEffectAlignmentTolerance = 0.001f

private suspend fun alignBrowsePagerTarget(
    active: Boolean,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    usePager: Boolean,
    runtime: BrowsePagerRuntime,
) {
    if (!usePager) {
        runtime.wasAligned = true
        return
    }
    if (targetNeedsAlignment(effectiveSection, pagerSections, pagerPage, runtime)) {
        alignTargetPage(active, pagerPage, runtime)
    } else if (runtime.programmaticScrollTarget == pagerPage) {
        runtime.finishProgrammaticTarget(pagerPage, pagerPage)
    }
    runtime.wasAligned = true
}

private fun targetNeedsAlignment(
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    runtime: BrowsePagerRuntime,
): Boolean {
    return effectiveSection in pagerSections &&
        (runtime.pagerState.currentPage != pagerPage || runtime.pagerState.currentPageOffsetFraction != 0f)
}

private suspend fun alignTargetPage(
    active: Boolean,
    pagerPage: Int,
    runtime: BrowsePagerRuntime,
) {
    if (active && runtime.wasAligned) {
        if (runtime.programmaticScrollTarget == null) {
            runtime.programmaticScrollTarget = pagerPage
        }
        try {
            runtime.pagerState.animateBrowseSection(pagerPage)
        } finally {
            runtime.finishProgrammaticTarget(pagerPage, pagerPage)
        }
    } else {
        runtime.pagerState.scrollToPage(pagerPage)
        runtime.finishProgrammaticTarget(pagerPage, pagerPage)
    }
}

internal suspend fun PagerState.animateBrowseSection(target: Int) {
    val distance = abs(target - currentPage)
    val longMove = abs(getOffsetDistanceInPages(target)) > 2f
    val spec = tween<Float>(
        durationMillis = 400 + 100 * (distance - 1).coerceAtLeast(0),
        easing = if (longMove) {
            CubicBezierEasing(0.22f, 0f, 0.78f, 1f)
        } else {
            CubicBezierEasing(0.25f, 0f, 0.45f, 1f)
        },
    )
    if (!longMove) {
        animateScrollToPage(target, animationSpec = spec)
        return
    }

    // animateScrollToPage skips the first pages on long moves. The liquid indicator
    // follows the pager position, so it needs one continuous scroll across all tabs.
    scroll {
        updateTargetPage(target)
        val pageStride = layoutInfo.pageSize + layoutInfo.pageSpacing
        val distancePx = getOffsetDistanceInPages(target) * pageStride
        var consumed = 0f
        animate(0f, distancePx, animationSpec = spec) { value, _ ->
            consumed += scrollBy(value - consumed)
        }
    }
}
