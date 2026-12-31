package me.yummydroid.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.screenPath

class DetailsScreenTest {
    @Test
    fun eachVisitRestoresItsOwnScrollAndFocusWhileTheEditorStaysWithTheTitle() {
        val visits = DetailsVisits()
        val a = YummyDroidUiState().screenPath().openTitle(7)
        val b = a.openTitle(8)
        val later = b.openTitle(7)
        val first = visits.visible(a.titleVisits, a.keys.toSet()).getValue(AppScreenKey.Details(7))
        first.scrollState.dispatchRawDelta(185f)
        first.relatedExpanded = true
        first.retainedFocusKey = "similar-8"
        val middle = visits.visible(b.titleVisits, b.keys.toSet()).getValue(AppScreenKey.Details(8))
        middle.scrollState.dispatchRawDelta(52f)
        val revisit = visits.visible(later.titleVisits, later.keys.toSet()).getValue(AppScreenKey.Details(7))
        assertNotSame(first, revisit)
        assertSame(first.comments, revisit.comments)
        assertFalse(revisit.relatedExpanded)
        assertNull(revisit.retainedFocusKey)
        assertEquals(0, revisit.scrollState.value)
        revisit.scrollState.dispatchRawDelta(11f)
        revisit.retainedFocusKey = "hero"

        val back = visits.visible(b.titleVisits, b.keys.toSet()).getValue(AppScreenKey.Details(8))
        assertSame(middle, back)
        assertEquals(52, back.scrollState.value)
        val original = visits.visible(a.titleVisits, a.keys.toSet()).getValue(AppScreenKey.Details(7))
        assertSame(first, original)
        assertEquals(185, original.scrollState.value)
        assertEquals("similar-8", original.retainedFocusKey)
        assertTrue(original.relatedExpanded)
        visits.visible(emptyMap(), setOf(AppScreenKey.Home))
        assertNotSame(first, visits.visible(a.titleVisits, a.keys.toSet()).getValue(AppScreenKey.Details(7)))
    }

    @Test
    fun screenStateStartsAtTheTopWithoutPreloadingComments() {
        val state = DetailsScreenUiState()

        assertEquals(0, state.scrollState.value)
        assertFalse(state.relatedExpanded)
        assertNull(state.comments.discussion)
        assertNull(state.retainedFocusKey)
        assertFalse(state.suppressInitialFocusOnReactivation)
    }

    @Test
    fun screenStateKeepsSectionAndFocusChanges() {
        val state = DetailsScreenUiState()

        state.relatedExpanded = true
        state.retainedFocusKey = "episode-3"
        state.suppressInitialFocusOnReactivation = true

        assertTrue(state.relatedExpanded)
        assertEquals("episode-3", state.retainedFocusKey)
        assertTrue(state.suppressInitialFocusOnReactivation)
    }

    @Test
    fun screenStateInstancesDoNotShareMutableValues() {
        val first = DetailsScreenUiState()
        val second = DetailsScreenUiState()

        first.relatedExpanded = true
        first.retainedFocusKey = 42L

        assertFalse(second.relatedExpanded)
        assertNull(second.retainedFocusKey)
    }
}
