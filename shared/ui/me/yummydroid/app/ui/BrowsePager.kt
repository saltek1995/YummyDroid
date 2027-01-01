package me.yummydroid.app.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import me.yummydroid.app.BrowseSection

internal data class BrowsePagerBinding(
    val runtime: BrowsePagerRuntime,
    val active: Boolean,
    val effectiveSection: BrowseSection,
    val pagerSections: List<BrowseSection>,
    val dpadFocusEnabled: Boolean,
    val pagerPage: Int,
    val usePager: Boolean,
    val pagerSettledAtTarget: Boolean,
    val focusRequestNonce: Long,
    val onSectionSelected: (BrowseSection) -> Unit,
    val onHorizontalExit: (Int, VisualGridDirection) -> Boolean,
) {
    val position: Float get() = if (usePager) {
        runtime.pagerState.currentPage + runtime.pagerState.currentPageOffsetFraction
    } else pagerPage.toFloat()

    fun step(delta: Int): Boolean = active && when (delta) {
        -1 -> onHorizontalExit(pagerPage, VisualGridDirection.Left)
        1 -> onHorizontalExit(pagerPage, VisualGridDirection.Right)
        else -> false
    }
}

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
    LaunchedEffect(runtime, active, usePager) {
        if (active && usePager) runtime.pagerState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) runtime.takeOverWithGesture()
        }
    }
    // The grid needs to know when focus can move, not which page is passing by.
    val settledAtTarget by remember(runtime, effectiveSection, pagerSections, pagerPage, usePager) {
        derivedStateOf {
            if (usePager && runtime.pagerState.isScrollInProgress) false
            else isBrowsePagerSettledAtTarget(effectiveSection, pagerSections, pagerPage, usePager, runtime.alignment())
        }
    }
    BrowsePagerBindingEffects(
        active = active,
        effectiveSection = effectiveSection,
        pagerSections = pagerSections,
        pagerPage = pagerPage,
        usePager = usePager,
        dpadFocusEnabled = dpadFocusEnabled,
        runtime = runtime,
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
    return BrowsePagerBinding(
        runtime = runtime,
        active = active,
        dpadFocusEnabled = dpadFocusEnabled,
        effectiveSection = effectiveSection,
        pagerSections = pagerSections,
        pagerPage = pagerPage,
        usePager = usePager,
        pagerSettledAtTarget = settledAtTarget,
        focusRequestNonce = dpadLayerFocusRequestNonce + runtime.pageFocusRequestNonce,
        onSectionSelected = { section ->
            runtime.gridTabs.cancel()
            selectSection(section, true)
        },
        onHorizontalExit = { page, direction ->
            val targetSection = resolveHorizontalBrowseSection(pagerSections, page, direction)
            if (targetSection == BrowseSection.Downloads) runtime.gridTabs.cancel()
            targetSection != null && selectSection(targetSection, false)
        },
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
            targetContentFocusable = section in focusableContentSections ||
                runtime.gridTabs.entry(pagerSections.indexOf(section)) != null,
            onRequestSectionTabsFocus = onRequestSectionTabsFocus,
            onBrowseSectionChange = latestOnBrowseSectionChange,
        )
    }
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
        // A direct tab press can leave a nested catalog without moving the pager.
        if (keepTabsFocused) onBrowseSectionChange(section)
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

// BrowseHomeFocusPolicy
internal data class PagerAlignmentState(
    val isScrollInProgress: Boolean,
    val settledPage: Int,
    val currentPage: Int,
    val offset: Float,
)

internal fun PagerAlignmentState.isSettledAt(page: Int): Boolean {
    return !isScrollInProgress &&
        settledPage == page &&
        currentPage == page &&
        abs(offset) <= BrowsePagerAlignmentTolerance
}

internal class BrowseFocusTransition(
    private val targetPage: Int,
    private val pagerSettledAtTarget: Boolean,
    private val programmaticScrollTarget: Int?,
    private val transitionFocusSourcePage: Int?,
) {
    fun canReceiveFocus(page: Int, enabled: Boolean, contentFocusSuppressed: Boolean): Boolean {
        if (!enabled || contentFocusSuppressed) return false
        return page.isSettledFocusTarget(targetPage, pagerSettledAtTarget) ||
            page.isProgrammaticFocusTarget(targetPage, programmaticScrollTarget) ||
            page.isTransitionFocusSource(pagerSettledAtTarget, programmaticScrollTarget, transitionFocusSourcePage)
    }
}

private fun Int.isSettledFocusTarget(
    targetPage: Int,
    pagerSettledAtTarget: Boolean,
): Boolean = this == targetPage && pagerSettledAtTarget

private fun Int.isProgrammaticFocusTarget(
    targetPage: Int,
    programmaticScrollTarget: Int?,
): Boolean = programmaticScrollTarget == this && this == targetPage

private fun Int.isTransitionFocusSource(
    pagerSettledAtTarget: Boolean,
    programmaticScrollTarget: Int?,
    transitionFocusSourcePage: Int?,
): Boolean {
    return transitionFocusSourcePage == this &&
        programmaticScrollTarget != null &&
        !pagerSettledAtTarget
}

private const val BrowsePagerAlignmentTolerance = 0.001f

// BrowsePagerRuntime
internal class BrowsePagerRuntime(
    val pagerState: PagerState,
    val pageStateHolder: SaveableStateHolder,
    initialSection: BrowseSection,
) {
    val gridTabs = GridTabFocus()
    var backState = HomeBrowseBackState(initialSection, true)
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

    fun takeOverWithGesture() {
        gridTabs.cancel()
        programmaticScrollTarget = null
        pendingTabsFocusSection = null
        keepTabsFocusedForSectionChange = false
        suppressedContentFocusSection = null
        releaseFocusTransition()
    }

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
    sectionOrder: List<BrowseSection> = emptyList(),
    pageCount: () -> Int,
): BrowsePagerRuntime {
    val pageStateHolder = rememberSaveableStateHolder()
    // A previous page index may now name another section. Preserve the section's content state
    // and start the pager at the new index before settlement can select the old slot.
    val pagerState = key(sectionOrder) {
        rememberPagerState(initialPage = initialPage, pageCount = pageCount)
    }
    return remember(pagerState, pageStateHolder) {
        BrowsePagerRuntime(pagerState, pageStateHolder, initialSection)
    }
}

// BrowseHomeBackStateEffect
@Composable
internal fun BrowseHomeBackStateEffect(
    active: Boolean,
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int,
    usePager: Boolean,
    runtime: BrowsePagerRuntime,
    onHomeBrowseBackStateChange: (HomeBrowseBackState) -> Unit,
) {
    val pagerState = runtime.pagerState
    // Keep midpoint changes local to Back handling, including on multi-page jumps.
    val visiblePage by remember(pagerState, usePager) {
        derivedStateOf {
            if (usePager) (pagerState.currentPage + pagerState.currentPageOffsetFraction).roundToInt() else 0
        }
    }
    val pagerAwayFromTarget by remember(pagerState, pagerPage, usePager) {
        derivedStateOf {
            usePager && (pagerState.currentPage != pagerPage || abs(pagerState.currentPageOffsetFraction) > 0.001f)
        }
    }
    val backState = resolveHomeBrowseBackState(
        effectiveSection = effectiveSection,
        pagerSections = if (usePager) pagerSections else emptyList(),
        pagerPosition = visiblePage.toFloat(),
        settledAtTarget = !pagerState.isScrollInProgress && !pagerAwayFromTarget,
    )
    LaunchedEffect(active, backState) {
        if (active) {
            runtime.backState = backState
            onHomeBrowseBackStateChange(backState)
        }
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
    LaunchedEffect(runtime, active, effectiveSection, pagerSections, pagerPage, usePager, dpadFocusEnabled) {
        val sectionChanged = runtime.pageFocusRequestSection != effectiveSection
        val alignmentRequired = usePager && runtime.programmaticScrollTarget == pagerPage
        if (!shouldRunBrowsePagerControlledTransition(sectionChanged, alignmentRequired, runtime.wasAligned)) {
            return@LaunchedEffect
        }
        val retainTabs = sectionChanged && runtime.keepTabsFocusedForSectionChange
        if (sectionChanged) {
            runtime.beginSectionChange(
                effectiveSection, pagerSections, pagerPage.takeIf { usePager },
                BrowseSectionFocusPlan(retainTabs, canRequestPageFocus(usePager, dpadFocusEnabled, runtime)),
            )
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

private fun BrowsePagerRuntime.beginSectionChange(
    effectiveSection: BrowseSection,
    pagerSections: List<BrowseSection>,
    pagerPage: Int?,
    plan: BrowseSectionFocusPlan,
) {
    // Back changes the model without going through the tab selector. Claim
    // its target before focus work can suspend and settlement sees the old page.
    if (pagerPage != null && effectiveSection in pagerSections && !isSettledAt(pagerPage)) {
        programmaticScrollTarget = pagerPage
    }
    pageFocusRequestSection = effectiveSection
    if (!plan.keepTabsFocused) {
        pendingTabsFocusSection = null
        if (plan.requestContentFocus) {
            pageFocusRequestNonce += 1L
        }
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
    LaunchedEffect(active, runtime, pagerPage, effectiveSection, pagerSections, usePager) {
        if (!usePager) return@LaunchedEffect
        // While active, observe just the scroll flag until the final position is available.
        // Inactive pages still have to snap back immediately, even during a drag.
        snapshotFlow {
            if (active && runtime.pagerState.isScrollInProgress) null else runtime.alignment()
        }.collect { alignment ->
            if (alignment == null) return@collect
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
    // The old page can still be settled before the transition accepts a new target.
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
            TabSlideEasing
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
