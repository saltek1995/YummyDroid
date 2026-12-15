package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.InputAction
import me.yummydroid.app.LoadState
import me.yummydroid.app.YummyDroidUiState

class BrowseHomeScreensTest {
    @Test
    fun chromePolicyKeepsWideOfflineUiInTvLayout() {
        assertEquals(
            BrowseChromePolicy(
                pinTopChrome = true,
                showTvSectionTabs = false,
                showBottomChrome = false,
            ),
            resolveBrowseChromePolicy(isWide = true, forcedOfflineMode = true),
        )
        assertEquals(
            BrowseChromePolicy(
                pinTopChrome = false,
                showTvSectionTabs = false,
                showBottomChrome = true,
            ),
            resolveBrowseChromePolicy(isWide = false, forcedOfflineMode = true),
        )
        assertEquals(
            BrowseChromePolicy(
                pinTopChrome = true,
                showTvSectionTabs = true,
                showBottomChrome = false,
            ),
            resolveBrowseChromePolicy(isWide = true, forcedOfflineMode = false),
        )
    }

    @Test
    fun pagerSectionsRespectAuthorizationAndForcedOfflineMode() {
        assertEquals(
            listOf(BrowseSection.Catalog, BrowseSection.History, BrowseSection.Schedule, BrowseSection.Downloads),
            resolveBrowsePagerSections(isAuthorized = false, forcedOfflineMode = false),
        )
        assertEquals(
            listOf(BrowseSection.Catalog, BrowseSection.History, BrowseSection.Schedule, BrowseSection.Downloads),
            resolveBrowsePagerSections(isAuthorized = true, forcedOfflineMode = false),
        )
        assertEquals(
            listOf(BrowseSection.Downloads),
            resolveBrowsePagerSections(isAuthorized = true, forcedOfflineMode = true),
        )
    }

    @Test
    fun effectiveSectionCorrectsUnavailableDestinations() {
        assertEquals(
            BrowseSection.History,
            resolveEffectiveBrowseSection(BrowseSection.History, isAuthorized = false, forcedOfflineMode = false),
        )
        assertEquals(
            BrowseSection.History,
            resolveEffectiveBrowseSection(BrowseSection.History, isAuthorized = true, forcedOfflineMode = false),
        )
        assertEquals(
            BrowseSection.Downloads,
            resolveEffectiveBrowseSection(BrowseSection.Catalog, isAuthorized = true, forcedOfflineMode = true),
        )
        assertNull(
            resolveBrowseSectionCorrection(BrowseSection.Schedule, isAuthorized = false, forcedOfflineMode = false),
        )
        assertNull(
            resolveBrowseSectionCorrection(BrowseSection.History, isAuthorized = false, forcedOfflineMode = false),
        )
    }

    @Test
    fun backStateTracksVisualPageAndPagerSettlement() {
        val sections = listOf(BrowseSection.Catalog, BrowseSection.History, BrowseSection.Schedule)

        assertEquals(
            HomeBrowseBackState(BrowseSection.Schedule, settledAtStateSection = true),
            resolveHomeBrowseBackState(
                effectiveSection = BrowseSection.Schedule,
                pagerSections = emptyList(),
                pagerPosition = 0f,
                settledAtTarget = false,
            ),
        )
        assertEquals(
            HomeBrowseBackState(BrowseSection.Schedule, settledAtStateSection = false),
            resolveHomeBrowseBackState(
                effectiveSection = BrowseSection.Catalog,
                pagerSections = sections,
                pagerPosition = 1.6f,
                settledAtTarget = false,
            ),
        )
    }

    @Test
    fun pagerSettlementRequiresMatchingIdlePageAndSmallOffset() {
        assertTrue(PagerAlignmentState(false, 1, 1, 0.001f).isSettledAt(1))
        assertFalse(PagerAlignmentState(true, 1, 1, 0f).isSettledAt(1))
        assertFalse(PagerAlignmentState(false, 0, 1, 0f).isSettledAt(1))
        assertFalse(PagerAlignmentState(false, 1, 0, 0f).isSettledAt(1))
        assertFalse(PagerAlignmentState(false, 1, 1, 0.0011f).isSettledAt(1))
    }

    @Test
    fun gesturePositionDoesNotStartAControlledPagerTransition() {
        assertFalse(
            shouldRunBrowsePagerControlledTransition(
                sectionChanged = false,
                alignmentRequired = false,
                wasAligned = true,
            ),
        )
        assertTrue(
            shouldRunBrowsePagerControlledTransition(
                sectionChanged = true,
                alignmentRequired = false,
                wasAligned = true,
            ),
        )
        assertTrue(
            shouldRunBrowsePagerControlledTransition(
                sectionChanged = false,
                alignmentRequired = true,
                wasAligned = true,
            ),
        )
        assertTrue(
            shouldRunBrowsePagerControlledTransition(
                sectionChanged = false,
                alignmentRequired = false,
                wasAligned = false,
            ),
        )
    }

    @Test
    fun pagerPresentationRequiresSettledTarget() {
        val sections = listOf(BrowseSection.Catalog, BrowseSection.History)
        assertTrue(
            isBrowsePagerSettledAtTarget(
                BrowseSection.History,
                sections,
                pagerPage = 1,
                usePager = true,
                alignment = PagerAlignmentState(false, settledPage = 0, currentPage = 1, offset = 0.001f),
            ),
        )
        assertFalse(
            isBrowsePagerSettledAtTarget(
                BrowseSection.History,
                sections,
                pagerPage = 1,
                usePager = true,
                alignment = PagerAlignmentState(true, 1, 1, 0f),
            ),
        )
    }

    @Test
    fun downloadsIsTheLastPageAndTracksTheVisiblePageDuringASwipe() {
        val sections = resolveBrowsePagerSections(isAuthorized = false, forcedOfflineMode = false)
        assertEquals(BrowseSection.Downloads, resolveHorizontalBrowseSection(sections, 2, VisualGridDirection.Right))
        assertEquals(BrowseSection.Schedule, resolveHorizontalBrowseSection(sections, 3, VisualGridDirection.Left))
        assertNull(resolveHorizontalBrowseSection(sections, 3, VisualGridDirection.Right))
        assertEquals(
            HomeBrowseBackState(BrowseSection.Schedule, settledAtStateSection = false),
            resolveHomeBrowseBackState(BrowseSection.Downloads, sections, 2.3f, settledAtTarget = false),
        )
    }

    @Test
    fun pagerSectionNavigationSeparatesTabAndContentFocusPolicies() {
        val sections = listOf(BrowseSection.Catalog, BrowseSection.History, BrowseSection.Schedule)

        assertEquals(
            BrowseSectionFocusPlan(keepTabsFocused = true, requestContentFocus = false),
            resolveBrowseSectionFocusPlan(keepTabsFocused = true, dpadFocusEnabled = true),
        )
        assertEquals(
            BrowseSectionFocusPlan(keepTabsFocused = false, requestContentFocus = true),
            resolveBrowseSectionFocusPlan(keepTabsFocused = false, dpadFocusEnabled = true),
        )
        assertEquals(
            BrowseSectionFocusPlan(keepTabsFocused = true, requestContentFocus = false),
            resolveBrowseSectionFocusPlan(
                keepTabsFocused = false,
                dpadFocusEnabled = true,
                targetContentFocusable = false,
            ),
        )
        assertEquals(
            BrowseSection.History,
            resolveHorizontalBrowseSection(
                sections,
                page = 0,
                direction = VisualGridDirection.Right,
            ),
        )
        assertNull(
            resolveHorizontalBrowseSection(
                sections,
                page = 0,
                direction = VisualGridDirection.Left,
            ),
        )
        assertNull(
            resolveHorizontalBrowseSection(
                sections,
                page = 1,
                direction = VisualGridDirection.Up,
            ),
        )
    }

    @Test
    fun emptyHistoryIsNotAContentFocusTarget() {
        val sections = browseFocusableContentSections(
            state = YummyDroidUiState(historyAnime = LoadState.Ready(emptyList())),
            isSearching = false,
        )

        assertFalse(BrowseSection.History in sections)
        assertTrue(BrowseSection.Downloads in sections)
    }

    @Test
    fun pageFocusAllowsOnlySettledTargetOrActiveTransitionParticipants() {
        assertTrue(
            BrowseFocusTransition(1, true, null, null).canReceiveFocus(
                page = 1, enabled = true, contentFocusSuppressed = false,
            ),
        )
        assertTrue(
            BrowseFocusTransition(2, false, 2, 1).canReceiveFocus(
                page = 2, enabled = true, contentFocusSuppressed = false,
            ),
        )
        assertTrue(
            BrowseFocusTransition(2, false, 2, 1).canReceiveFocus(
                page = 1, enabled = true, contentFocusSuppressed = false,
            ),
        )
        assertFalse(
            BrowseFocusTransition(1, true, null, null).canReceiveFocus(
                page = 1, enabled = true, contentFocusSuppressed = true,
            ),
        )
        assertFalse(
            BrowseFocusTransition(1, true, null, null).canReceiveFocus(
                page = 1, enabled = false, contentFocusSuppressed = false,
            ),
        )
    }

    @Test
    fun focusFirstRequestsRouteTransientNonceToActiveSection() {
        assertEquals(
            BrowseFocusFirstRequests(
                catalog = FocusFirstRequest(persistentNonce = 11L),
                schedule = FocusFirstRequest(transientNonce = 7L),
                history = FocusFirstRequest(),
            ),
            resolveBrowseFocusFirstRequests(
                section = BrowseSection.Schedule,
                persistentCatalogNonce = 11L,
                transientNonce = 7L,
            ),
        )
    }

    @Test
    fun searchBackUsesLiveKeyboardVisibilityInsteadOfThePreviousComposition() {
        var keyboardVisible = false
        val runtime = BrowseCatalogDialogRuntime { keyboardVisible }.apply {
            searchDialogOpen = true
            searchKeyboardVisible = true
        }
        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertFalse(runtime.searchDialogOpen)
        assertEquals(0L, runtime.searchKeyboardDismissRequest)

        runtime.openSearch()
        runtime.searchKeyboardVisible = false
        keyboardVisible = true
        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertTrue(runtime.searchDialogOpen)
        assertEquals(1L, runtime.searchKeyboardDismissRequest)
        keyboardVisible = false
        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertFalse(runtime.searchDialogOpen)
    }

    @Test
    fun searchBackDismissesKeyboardBeforeClosingDialog() {
        val runtime = BrowseCatalogDialogRuntime().apply { searchDialogOpen = true; searchKeyboardVisible = true }

        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertTrue(runtime.searchDialogOpen)
        assertEquals(1L, runtime.searchKeyboardDismissRequest)
        runtime.searchKeyboardVisible = false

        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertFalse(runtime.searchDialogOpen)
    }

    @Test
    fun modalInputRoutesNavigationOnlyToOpenCatalogDialog() {
        val runtime = BrowseCatalogDialogRuntime().apply { searchDialogOpen = true }

        assertFalse(runtime.handleInputAction(InputAction.Right))
        assertTrue(runtime.searchDialogOpen)

        runtime.searchDialogOpen = false
        runtime.filtersDialogOpen = true
        assertFalse(runtime.handleInputAction(InputAction.Right))
        assertTrue(runtime.handleInputAction(InputAction.Back))
        assertFalse(runtime.filtersDialogOpen)
    }
}
