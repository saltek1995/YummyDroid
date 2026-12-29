package me.yummydroid.app.ui

import androidx.compose.ui.input.InputMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AnimeCardPresentationTest {
    @Test
    fun pointerAndPageRetentionFollowDeviceCapabilities() {
        assertTrue(ClientInput().touchHold)
        assertFalse(ClientInput(mouse = true).touchHold)
        assertFalse(ClientInput(remote = true).touchHold)
        assertFalse(ClientInput().keepAdjacentPages)
        assertFalse(ClientInput(remote = true, lowMemory = true).keepAdjacentPages)
        assertTrue(ClientInput(remote = true).keepAdjacentPages)
    }

    @Test
    fun tappingAfterKeyboardUseDoesNotCreateAPendingFocusReturn() {
        val touchScreen = ClientInput()
        assertTrue(touchScreen.showsFocus(InputMode.Keyboard))
        assertFalse(touchScreen.showsFocus(InputMode.Touch))
        val desktop = ClientInput(mouse = true)
        assertFalse(desktop.showsFocus(InputMode.Keyboard))
        desktop.navigationKeyUsed()
        assertTrue(desktop.showsFocus(InputMode.Touch))
        desktop.pointerUsed()
        assertFalse(desktop.showsFocus(InputMode.Keyboard))
        assertTrue(ClientInput(remote = true).showsFocus(InputMode.Keyboard))
    }

    @Test
    fun expandedStateFollowsFocusAndHold() {
        assertTrue(animeCardExpanded(dpadFocused = true, touchHeld = false))
        assertTrue(animeCardExpanded(dpadFocused = false, touchHeld = true))
        assertFalse(animeCardExpanded(dpadFocused = false, touchHeld = false))
    }

    @Test
    fun historyProgressRequiresAKnownDurationAndStaysInsideTheTrack() {
        assertEquals(null, cardProgressFraction(10, 0))
        assertEquals(null, cardProgressFraction(10, -1))
        assertEquals(0f, cardProgressFraction(-100, 1_000))
        assertEquals(0.25f, cardProgressFraction(250, 1_000))
        assertEquals(1f, cardProgressFraction(1_200, 1_000))
    }

    @Test
    fun cardMetadataHidesRedundantReleaseStatusAndKeepsSparseFields() {
        assertEquals("2026 • ONA", animeCardMetaText(2026, "ONA", "released"))
        assertEquals("2026 • Онгоинг", animeCardMetaText(2026, "", "Онгоинг"))
        assertEquals("Фильм", animeCardMetaText(0, "Фильм", "Вышел"))
        assertEquals("Вышел", animeCardMetaText(null, "", "Вышел"))
        assertEquals("", animeCardMetaText(0, "", " "))
    }
}
