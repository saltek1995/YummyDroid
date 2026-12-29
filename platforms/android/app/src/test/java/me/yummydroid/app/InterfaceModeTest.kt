package me.yummydroid.app

import android.app.Application
import android.content.res.Configuration
import android.view.KeyEvent
import android.view.View
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.InterfaceScale
import me.yummydroid.app.ui.initialInputMode
import me.yummydroid.app.ui.useShelfTopTabs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h640dp-port-night-mdpi")
class InterfaceModeTest {
    private fun context(mode: InterfaceMode) = RuntimeEnvironment.getApplication().withAppUiConfiguration(
        InterfaceScale.Default, ContentLanguage.English, mode,
    )

    @Test
    fun tvPresentationOnAPhoneUsesRemoteBackWithoutEnablingTvServices() {
        val automatic = context(InterfaceMode.Automatic)
        val tv = context(InterfaceMode.Television)
        assertFalse(automatic.isTelevisionLayout())
        assertTrue(tv.isTelevisionLayout())
        assertFalse(tv.isTelevisionDevice())
        assertTrue(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK).isTvBack(View(tv)))
        assertEquals(InputMode.Keyboard, InterfaceMode.Television.initialInputMode)
        assertEquals(Configuration.UI_MODE_NIGHT_YES, tv.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
        RuntimeEnvironment.setQualifiers("w640dp-h360dp-land-notnight-mdpi")
        assertTrue(tv.isTelevisionLayout())
        assertEquals(Configuration.ORIENTATION_LANDSCAPE, tv.resources.configuration.orientation)
        assertEquals(Configuration.UI_MODE_NIGHT_NO, tv.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun phonePresentationOnTvLeavesTheLauncherAndDisplayCapabilitiesAlone() {
        val phone = context(InterfaceMode.Phone)
        assertTrue(context(InterfaceMode.Automatic).isTelevisionLayout())
        assertFalse(phone.isTelevisionLayout())
        assertTrue(phone.isTelevisionDevice())
        assertFalse(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK).isTvBack(View(phone)))
        assertEquals(InputMode.Touch, InterfaceMode.Phone.initialInputMode)
        assertFalse(useShelfTopTabs(960.dp, 540.dp, InterfaceMode.Phone))
    }

    @Test
    fun automaticStaysAdaptiveAndNarrowViewsCanAlwaysReachEveryTab() {
        val automatic = AppSettings()
        assertNull(automatic.interfaceMode.initialInputMode)
        assertFalse(useShelfTopTabs(500.dp, 720.dp, automatic.interfaceMode))
        assertTrue(useShelfTopTabs(640.dp, 360.dp, automatic.interfaceMode))
        assertTrue(useShelfTopTabs(500.dp, 720.dp, InterfaceMode.Television))
        assertFalse(useShelfTopTabs(360.dp, 720.dp, InterfaceMode.Television))
        val manual = automatic.copy(interfaceMode = InterfaceMode.Phone)
        assertTrue(manual.requiresActivityRecreation(automatic))
        assertTrue(automatic.requiresActivityRecreation(manual))
        assertFalse(manual.requiresActivityRecreation(manual))
    }
}
