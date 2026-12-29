package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals

class InterfaceModeStorageTest {
    @Test
    fun automaticIsTheDefaultAndInvalidModesFallBackToIt() {
        val prefs = InMemoryAppSettingsPreferences()
        val store = AppSettingsStorage(prefs)
        assertEquals(InterfaceMode.Automatic, store.read().interfaceMode)
        for (invalid in listOf("unsupported", 42, true)) {
            prefs.values["interface_mode"] = invalid
            assertEquals(InterfaceMode.Automatic, store.read().interfaceMode)
        }
    }

    @Test
    fun eachModePersistsWithoutChangingLauncherConsentOrScale() {
        val prefs = InMemoryAppSettingsPreferences()
        val settings = AppSettings(interfaceScale = InterfaceScale(110), watchNextEnabled = true)
        for (mode in listOf(InterfaceMode.Television, InterfaceMode.Phone, InterfaceMode.Automatic)) {
            val saved = settings.copy(interfaceMode = mode)
            AppSettingsStorage(prefs).save(saved)
            val restored = AppSettingsStorage(prefs).read()
            assertEquals(mode, restored.interfaceMode)
            assertEquals(saved.interfaceScale, restored.interfaceScale)
            assertEquals(saved.watchNextEnabled, restored.watchNextEnabled)
            assertEquals(saved.tvChannelEnabled, restored.tvChannelEnabled)
        }
    }
}
