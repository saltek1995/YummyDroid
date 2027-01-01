@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.R
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.InterfaceScale
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.ui.theme.YummyDroidTheme

class DesktopAppearanceActionsTest {
    @Test
    fun scaleKeysChangeOnlyTheDraftUntilApplyAndEscapeDiscardsIt() {
        val page = AppearancePage(SettingsChildDialog.InterfaceScale)
        withSettingsWindow({ page.Content() }) {
            suspend fun changeScale(key: Key) {
                val slider = nodes().single { SemanticsActions.SetProgress in it.config }
                focus(slider)
                press(key)
            }
            changeScale(Key.DirectionRight)
            assertTrue(shows("110%"))
            assertTrue(page.writes.isEmpty())
            press(Key.Escape)
            assertNull(page.navigation.child)
            assertTrue(page.writes.isEmpty())

            page.navigation.open(SettingsChildDialog.InterfaceScale)
            settle()
            assertTrue(shows("100%"))
            changeScale(Key.DirectionLeft)
            assertTrue(shows("90%"))
            assertTrue(page.writes.isEmpty())
            activate(R.string.ui_apply)
            assertEquals(listOf(AppSettings(interfaceScale = InterfaceScale(90))), page.writes)
            assertNull(page.navigation.child)
        }
    }

    @Test
    fun themeAndPosterPickersKeepTheirChoicesIndependent() {
        val page = AppearancePage(SettingsChildDialog.Appearance)
        withSettingsWindow({ page.Content() }) {
            val themes = listOf(R.string.appearance_classic, R.string.appearance_oled,
                R.string.appearance_midnight, R.string.appearance_light, R.string.appearance_system)
            assertEquals(listOf(R.string.appearance_classic), themes.filter { selected(it) })
            focus(action(R.string.appearance_light))
            press(Key.Enter)
            val light = AppSettings(appearance = AppAppearance.Light)
            assertEquals(listOf(light), page.writes)
            assertNull(page.navigation.child)

            page.navigation.open(SettingsChildDialog.CardSize)
            settle()
            val sizes = listOf(R.string.ui_compact, R.string.ui_standard, R.string.ui_large)
            assertEquals(listOf(R.string.ui_standard), sizes.filter { selected(it) })
            activate(R.string.ui_large)
            assertEquals(listOf(light, light.copy(posterCardSize = PosterCardSize.Large)), page.writes)
            assertNull(page.navigation.child)
        }
    }

    private class AppearancePage(initial: SettingsChildDialog) {
        val navigation = SettingsNavigationState(mutableStateOf(false)).also { it.open(initial) }
        val writes = mutableListOf<AppSettings>()
        private val settings = mutableStateOf(AppSettings())

        @Composable
        fun Content() {
            val menu = SettingsMenu(
                client = ClientSettings(settings.value, viewer = null, phone = false) {
                    writes += it
                    settings.value = it
                },
                playback = SettingsMenu.Playback(),
                storage = SettingsMenu.Storage(
                    autoExport = {}, resumeVisibility = { error("Unexpected downloads") },
                    discussions = { error("Unexpected discussions") },
                ),
                application = SettingsMenu.Application(about = { _, _ -> error("Unexpected about dialog") }),
            )
            menu.SettingsChildDialogHost(navigation.child, navigation::open, navigation::dismiss)
        }
    }
}

internal fun withSettingsWindow(
    content: @Composable () -> Unit,
    test: suspend SettingsTestWindow.() -> Unit,
) = runBlocking(Dispatchers.Swing) {
    val input = ClientInput(mouse = true)
    val scene = ImageComposeScene(800, 600, Density(1f), coroutineContext = coroutineContext) {
        YummyDroidTheme { CompositionLocalProvider(LocalClientInput provides input, content = content) }
    }
    try {
        val window = SettingsTestWindow(scene)
        window.settle()
        window.test()
    } finally {
        scene.close()
    }
}

internal class SettingsTestWindow(private val scene: ImageComposeScene) {
    private val frames = DesktopDialogFrames(scene, frames = 12, intervalNanos = 50_000_000L)

    suspend fun settle() = frames.settle()
    suspend fun press(key: Key) = frames.press(key)
    fun nodes() = scene.testNodes().filterNot { it.boundsInRoot.isEmpty }
    fun shows(label: String) = nodes().any { it.hasTestLabel(label) }
    fun shows(id: Int) = shows(russianText(id))
    fun action(id: Int) = nodes().single { it.hasTestLabel(russianText(id)) && SemanticsActions.OnClick in it.config }
    fun selected(id: Int) = action(id).config[SemanticsProperties.Selected]
    fun disabled(id: Int) = nodes().any { it.hasTestLabel(russianText(id)) && SemanticsProperties.Disabled in it.config }

    suspend fun focus(control: SemanticsNode) {
        assertTrue(checkNotNull(control.config[SemanticsActions.RequestFocus].action).invoke())
        settle()
        assertTrue(nodes().any { it.id == control.id && it.config.getOrNull(SemanticsProperties.Focused) == true })
    }

    suspend fun clickLabel(label: String) {
        val row = nodes().single { node ->
            SemanticsActions.OnClick in node.config && SemanticsProperties.Disabled !in node.config &&
                node.testSubtree().any { it.hasTestLabel(label) }
        }
        assertTrue(checkNotNull(row.config[SemanticsActions.OnClick].action).invoke())
        settle()
    }

    suspend fun activate(id: Int) {
        val control = action(id)
        assertFalse(SemanticsProperties.Disabled in control.config)
        assertTrue(checkNotNull(control.config[SemanticsActions.OnClick].action).invoke())
        settle()
    }
}
