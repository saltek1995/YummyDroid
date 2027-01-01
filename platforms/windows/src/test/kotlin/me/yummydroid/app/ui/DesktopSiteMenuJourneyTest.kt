package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.R
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
internal class DesktopSiteMenuJourneyTest : DesktopRenderFixture() {
    private suspend fun CoroutineScope.startGuest(connected: () -> Boolean = { true }) =
        startWithCatalog(DesktopCatalog(fixtures.offlineCatalog().api, connected))

    @Test fun failedAboutLinkKeepsTheGuestMenuOpenAndRetryClearsTheError() = runBlocking(Dispatchers.Swing) {
        val state = startGuest()
        state.panel = DesktopPanel.Shortcuts
        val attempts = mutableListOf<URI>()
        val about = URI("${DEFAULT_SITE_BASE_URL}pages/about-yummy")
        val scene = ImageComposeScene(960, 720, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                state.accountNavigation?.let { menu ->
                    DesktopSiteMenu(
                        state, menu,
                        openExternal = { uri ->
                            attempts.add(uri)
                            if (attempts.size == 1) throw IOException("No browser")
                        },
                        close = state::closePanel,
                    )
                }
            }
        }
        try {
            with(RenderSession(scene, 960, 720)) {
                settle()
                chooseMenuItem("О нас")
                val error = russianText(R.string.ui_could_not_open_the_site)
                scene.assertNoDialogHeader("Меню")
                scene.visible(error)
                assertEquals(listOf(about), attempts)
                chooseMenuItem("О нас")
                scene.assertAbsent(error)
                assertEquals(listOf(about, about), attempts)
                assertEquals(DesktopPanel.Shortcuts, state.panel)
                press(Key.Escape)
                assertNull(state.accountNavigation)
            }
        } finally {
            scene.close()
        }
    }

    @Test fun nestedMenuOverPublicCollectionsPreservesTheOriginalMenuScrollAndFocus() = runBlocking(Dispatchers.Swing) {
        val state = startGuest()
        withScene(state, 384, 412) {
            settle()
            scene.click(scene.action("Меню"))
            settle()
            val menu = checkNotNull(state.accountNavigation)
            menu.menuScroll.scrollTo(menu.menuScroll.maxValue)
            settle()
            val offset = menu.menuScroll.value
            assertTrue(offset > 0)
            chooseMenuItem("Коллекции")
            awaitLabel(fixtures.collections.publicTitle, clickable = true)
            scene.assertAbsent("Мои коллекции", "Создать коллекцию", fixtures.collections.title)
            scene.click(scene.action("Меню"))
            settle()
            scene.focused("Главная")
            scene.assertAbsent("Обновить каталог")
            press(Key.Escape)
            scene.action(fixtures.collections.publicTitle)
            press(Key.Escape)
            scene.focused("Коллекции")
            assertSame(menu, state.accountNavigation)
            assertEquals(offset, menu.menuScroll.value)
            press(Key.Escape)
            assertNull(state.accountNavigation)
            scene.action(titles.first())
        }
    }

    @Test fun reconnectRestoresTheMenuAndDismissingRandomFailureDoesNotRetry() = runBlocking(Dispatchers.Swing) {
        var connected = false
        val state = startGuest { connected }
        val foreground = MutableStateFlow(false)
        val monitor = state.monitorConnectivity(this, foreground, emptyFlow(), checkSite = { "https://fixture.invalid" })
        try {
            withScene(state, 960, 640) {
                settle()
                assertEquals(BrowseSection.Downloads, state.section)
                scene.focused("Настройки")
                scene.assertAbsent("Меню", "Случайное", "Поиск")
                connected = true
                foreground.value = true
                awaitLabel(titles.first(), clickable = true)
                openSiteAction("Случайное")
                awaitLabel(russianText(R.string.site_menu_random_failed))
                scene.focused("Повторить")
                assertEquals(1, fixtures.randomRequests)
                val dialog = scene.testNodes().single {
                    it.config.getOrNull(SemanticsProperties.PaneTitle) == "Случайное"
                }
                assertTrue(checkNotNull(dialog.config[SemanticsActions.Dismiss].action).invoke())
                settle()
                scene.focused("Случайное")
                scene.assertAbsent("Повторить")
                press(Key.Escape)
                scene.action(titles.first())
                assertNull(state.selected)
                assertNull(state.accountNavigation)
                assertEquals(1, fixtures.randomRequests)
            }
        } finally {
            monitor.cancelAndJoin()
        }
    }
}
