package me.yummydroid.app.ui

import me.yummydroid.app.data.AppSettings
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopPlayerOptionsTest {
    @Test
    fun invalidSavedValuesCannotReachTheEngine() {
        val invalid = DesktopPlayerOptions(client = AppSettings(seekSeconds = 12))
        assertEquals(DesktopPlayerOptions(), invalid.normalized())
        val chosen = DesktopPlayerOptions(fullscreen = true, client = AppSettings(seekSeconds = 15))
        assertEquals(chosen, chosen.normalized())
    }
}
