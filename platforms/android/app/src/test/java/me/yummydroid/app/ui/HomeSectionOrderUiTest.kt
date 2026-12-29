package me.yummydroid.app.ui

import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.YummyDroidUiState
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w390dp-h844dp-mdpi")
class HomeSectionOrderUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun reorderingAnOpenPhonePagerKeepsTheSameSectionSelected() {
        val selected = BrowseSection.History
        val settings = mutableStateOf(AppSettings())
        val changes = mutableListOf<BrowseSection>()
        lateinit var runtime: BrowsePagerRuntime
        compose.setContent {
            CompositionLocalProvider(LocalAppNavigationController provides remember { AppNavigationController() }) {
                val environment = rememberBrowseScreenEnvironment(
                    YummyDroidUiState(homeSection = selected, settings = settings.value),
                ) { changes += it }
                val sections = environment.pagerSections
                runtime = rememberBrowsePagerRuntime(environment.pagerPage, selected, sections) { sections.size }
                rememberBrowsePagerBinding(
                    active = true, effectiveSection = selected, pagerSections = sections, usePager = true,
                    dpadFocusEnabled = false, dpadLayerFocusRequestNonce = 0, runtime = runtime,
                    focusableContentSections = emptySet(), onBrowseSectionChange = { changes += it },
                    onHomeBrowseBackStateChange = {}, onRequestSectionTabsFocus = { _, _ -> false },
                )
                HorizontalPager(
                    state = runtime.pagerState, modifier = Modifier.requiredSize(320.dp, 180.dp),
                    key = { sections[it] }, beyondViewportPageCount = sections.lastIndex,
                ) { index ->
                    val section = sections[index]
                    runtime.pageStateHolder.SaveableStateProvider(section) { BasicText(section.name) }
                }
            }
        }
        compose.runOnIdle {
            assertEquals(1, runtime.pagerState.currentPage)
            settings.value = settings.value.withHomeSectionOrder(null, homeSectionOrder(null).reversed())
        }
        compose.onNodeWithText(selected.name).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(2, runtime.pagerState.currentPage)
            assertTrue(changes.isEmpty(), "Unexpected section selections: $changes")
        }
    }

    @Test
    fun changingViewerDropsUnappliedChangesEvenWhenBothUseTheDefaultOrder() {
        var saved: AppSettings? = null
        val viewer = mutableStateOf(7L)
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalViewerId provides viewer.value,
            ) {
                ShelfTheme {
                    DetailsSectionOrderDialog(AppSettings(), onSettingsChange = { saved = it }, onDismiss = {})
                }
            }
        }
        compose.onNodeWithText("Episodes").assertDoesNotExist()
        compose.onNodeWithText("Community").assertDoesNotExist()
        compose.onNodeWithText("Subscriptions").assertDoesNotExist()
        compose.onNodeWithContentDescription("Move Similar up").performClick()
        compose.runOnIdle {
            assertEquals(null, saved)
            viewer.value = 8L
        }
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle { assertEquals(AppSettings(), saved) }
    }

    @Test
    fun resetOnlyAppliesToTheSelectedViewerAndKeepsTheHomeOrder() {
        val settings = AppSettings(interfaceMode = me.yummydroid.app.data.InterfaceMode.Phone)
            .withHomeSectionOrder(7, homeSectionOrder(null).reversed())
            .withDetailsSectionOrder(null, defaultDetailsSectionOrder.reversed())
            .withDetailsSectionOrder(7, defaultDetailsSectionOrder.reversed())
            .withDetailsSectionOrder(7, defaultDetailsSectionOrder.reversed(), phone = true)
        var saved: AppSettings? = null
        compose.setContent {
            CompositionLocalProvider(
                LocalAppNavigationController provides remember { AppNavigationController() },
                LocalUiLanguage provides ContentLanguage.English,
                LocalViewerId provides 7L,
            ) {
                ShelfTheme {
                    DetailsSectionOrderDialog(settings, onSettingsChange = { saved = it }, onDismiss = {})
                }
            }
        }
        compose.onNodeWithText("Reset order").performClick()
        compose.runOnIdle { assertEquals(null, saved) }
        compose.onNodeWithText("Apply").performClick()
        compose.runOnIdle { assertEquals(settings.withDetailsSectionOrder(7, defaultDetailsSectionOrder, phone = true), saved) }
    }
}
