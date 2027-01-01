package me.yummydroid.app

import kotlin.test.Test
import kotlin.test.assertEquals

class AppBackPriorityTest {
    private fun backWhileScrolled(modal: Boolean = false, controls: Boolean = false, parent: Boolean = false) =
        resolveAppBackAction(
            hasModal = modal,
            canHidePlayerControls = controls,
            canNavigateBack = parent,
            canScrollRootHomeToTop = true,
        )

    @Test
    fun modalHasHighestPriority() {
        val action = backWhileScrolled(modal = true, controls = true, parent = true)
        assertEquals(AppBackAction.CloseModal, action)
    }

    @Test
    fun playerControlsBeatNavigation() {
        val action = backWhileScrolled(controls = true, parent = true)
        assertEquals(AppBackAction.HidePlayerControls, action)
    }

    @Test
    fun navigationBeatsRootScroll() {
        assertEquals(AppBackAction.NavigateBack, backWhileScrolled(parent = true))
    }

    @Test
    fun rootScrollRunsOnlyWhenNothingAboveItConsumesBack() {
        assertEquals(AppBackAction.ScrollRootHomeToTop, backWhileScrolled())
    }
}
