package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals

class ClientBackTest {
    private fun dispatch(
        modal: Boolean = false,
        page: Boolean = false,
        title: Boolean = false,
        home: HomeBackAction = HomeBackAction.None,
        repeat: Boolean = false,
        scrolled: Boolean = false,
        source: Boolean = false,
    ): List<String> {
        val calls = mutableListOf<String>()
        dispatchClientBack(
            hasModal = modal, hasPage = page, hasParent = title,
            home = ClientHomeBack(
                if (home == HomeBackAction.ReturnToCatalog) BrowseSection.History else BrowseSection.Catalog, home,
            ), repeated = repeat,
            intercept = { calls.add("input"); false },
            closeModal = { calls.add("modal") },
            leavePage = { calls.add("page") },
            navigateBack = { calls.add("navigate") },
            scrollTitle = if (title) { { scrolled && calls.add("scroll title") } } else null,
            restoreTitleSource = { source && calls.add("restore source") },
            scrollHome = if (scrolled) { { calls.add("scroll home") } } else null,
            exit = { calls.add("exit") },
        )
        return calls
    }

    @Test fun oneInputCannotDismissTheNextLayer() {
        assertEquals(emptyList(), dispatch(repeat = true, modal = true, page = true))
        assertEquals(listOf("input", "modal"), dispatch(modal = true, page = true, title = true))
        assertEquals(listOf("input", "page"), dispatch(page = true, title = true, scrolled = true))
    }

    @Test fun holdingBackAfterHidingPlayerControlsDoesNotLeavePlayback() {
        val events = mutableListOf<String>()
        var visible = true
        val hide: () -> Unit = {
            visible = false
            events += "hide controls"
        }
        fun back(repeated: Boolean = false) = dispatchClientBack(
            hasModal = false, hasPage = false, hasParent = true,
            home = ClientHomeBack(BrowseSection.Downloads, HomeBackAction.None, offline = true),
            closeModal = { error("No modal") },
            leavePage = { error("No page") },
            navigateBack = { events += "return to title" },
            hidePlayerControls = hide.takeIf { visible },
            repeated = repeated,
        )
        assertEquals(true, back())
        assertEquals(true, back(repeated = true))
        assertEquals(listOf("hide controls"), events)
        assertEquals(true, back())
        assertEquals(listOf("hide controls", "return to title"), events)
    }

    @Test fun titleReturnsToTopThenItsListBeforeLeaving() {
        assertEquals(listOf("input", "scroll title"), dispatch(title = true, scrolled = true, source = true))
        assertEquals(listOf("input", "restore source"), dispatch(title = true, source = true))
        assertEquals(listOf("input", "navigate"), dispatch(title = true))
    }

    @Test fun rootSearchPrecedesGridThenTabAndExit() {
        assertEquals(listOf("input", "navigate"), dispatch(home = HomeBackAction.ClearHistorySearch, scrolled = true))
        assertEquals(listOf("input", "scroll home"), dispatch(home = HomeBackAction.ReturnToCatalog, scrolled = true))
        assertEquals(listOf("input", "navigate"), dispatch(home = HomeBackAction.ReturnToCatalog))
        assertEquals(listOf("input", "exit"), dispatch())
    }

    @Test fun pagerTransitionUsesTheVisibleRemoteTabAndTheCommittedTouchTab() {
        for (visual in listOf(BrowseSection.Schedule, BrowseSection.Downloads, BrowseSection.History)) {
            val remote = ClientHomeBack(BrowseSection.Catalog, HomeBackAction.None, visual = visual)
            val touch = ClientHomeBack(BrowseSection.Catalog, HomeBackAction.None, visual = visual, touch = true)
            assertEquals(visual, remote.viewport)
            assertEquals(true, remote.returnToCatalog)
            assertEquals(BrowseSection.Catalog, touch.viewport)
            assertEquals(false, touch.returnToCatalog)
        }
    }

    @Test fun inputsClaimedByADisappearingOverlayOrViewportNeverFallThrough() {
        for (modal in listOf(false, true)) {
            val calls = mutableListOf<String>()
            val consumed = dispatchClientBack(
                hasModal = modal, hasPage = modal, hasParent = false,
                home = ClientHomeBack(BrowseSection.Catalog, HomeBackAction.None),
                closeModal = { calls.add("dialog"); false },
                leavePage = { error("Back reached the covered page") },
                navigateBack = { error("Back reached the underlying stack") },
                scrollHome = { calls.add("scroll"); false },
                exit = { error("Back reached exit") },
            )
            assertEquals(true, consumed)
            assertEquals(listOf(if (modal) "dialog" else "scroll"), calls)
        }
    }

    @Test fun offlineRootCanOnlyExitFromSettledDownloads() {
        for (section in BrowseSection.entries) {
            val home = ClientHomeBack(section, HomeBackAction.None, offline = true)
            assertEquals(false, home.returnToCatalog)
            assertEquals(section == BrowseSection.Downloads, home.canExitAtRoot(false, false))
            assertEquals(false, home.canExitAtRoot(false, true))
        }
    }
}
