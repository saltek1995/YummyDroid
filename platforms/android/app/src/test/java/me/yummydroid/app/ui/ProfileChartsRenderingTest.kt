package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.CommunityUser
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.UserWatchDay
import me.yummydroid.app.data.UserWatchStat
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-port-mdpi")
class ProfileChartsRenderingTest {
    @get:Rule val compose = createComposeRule()

    private val today = LocalDate.now()
    private val formats = listOf(
        UserWatchStat("ТВ-сериалы", 86 * 3600L + 12 * 60),
        UserWatchStat("Фильмы", 31 * 3600L + 45 * 60),
        UserWatchStat("ONA", 14 * 3600L + 30 * 60),
        UserWatchStat("OVA", 7 * 3600L + 15 * 60),
        UserWatchStat("Спецвыпуски", 42 * 60L),
    )
    private val history = (0L..69L).mapNotNull { ago ->
        val episodes = when (ago) {
            0L -> 3L
            1L -> 7L
            else -> (ago * 13 + ago * ago / 3) % 12 - 3
        }
        if (episodes <= 0) return@mapNotNull null
        val timestamp = today.minusDays(ago).atTime(12, 0).atZone(ZoneId.systemDefault()).toEpochSecond()
        UserWatchDay(timestamp, episodes, episodes * 24 * 60)
    }
    private val profile = CommunityUser(
        id = 7, nickname = "Мира", avatarUrl = "", about = "", banned = false, lastOnline = 0, registered = 0,
        daysOnline = 124, watchSeconds = formats.sumOf { it.value }, recentEpisodes = history.sumOf { it.episodes },
        watchByFormat = formats, watchDays = history,
    )
    private val calendar = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)

    @Test
    fun phoneStacksTheLegendAndLetsAccessibilitySelectADay() {
        openProfile()
        capture("phone-activity")
        checkLayout(wide = false)
        assertDay(ago = 0, episodes = 3)
        compose.onNode(calendar).performSemanticsAction(SemanticsActions.SetProgress) { it(68f) }
        assertDay(ago = 1, episodes = 7)
    }

    @Test
    @Config(qualifiers = "w900dp-h800dp-land-mdpi")
    fun widePanelPlacesTheLegendBesideTheRingAndKeepsRemoteFocusOnTheCalendar() {
        openProfile()
        capture("wide-activity")
        checkLayout(wide = true)
        compose.runOnIdle {
            val decor = checkNotNull(frontDialog().window).decorView
            Shadow.extract<ShadowViewRootImpl>(decor.parent).callWindowFocusChanged(true)
            decor.requestFocusFromTouch()
        }
        val chart = compose.onNode(calendar).performSemanticsAction(SemanticsActions.RequestFocus)
        chart.assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
        assertDay(ago = 1, episodes = 7)
        chart.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        assertDay(ago = 0, episodes = 3)
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-port-mdpi", fontScale = 1.4f)
    fun narrowPhoneWrapsLargeTextAndCanScrollToTheLastFormat() {
        openProfile()
        capture("phone-activity-large-text")
        checkLayout(wide = false, scale = 1.4f)
        text("42 мин").performScrollTo().assertIsDisplayed()
        capture("phone-activity-large-text-legend")
    }

    @Test
    fun unavailableHistoryAndFormatTotalsHideTheirOwnPanels() {
        val user = openProfile()
        compose.onNode(calendar).assertExists()
        text("ТВ-сериалы").assertExists()
        compose.runOnIdle { user.value = profile.copy(watchDays = emptyList(), recentEpisodes = null) }
        compose.onNode(calendar).assertDoesNotExist()
        text("ТВ-сериалы").assertExists()
        compose.runOnIdle { user.value = profile.copy(watchByFormat = emptyList(), watchSeconds = null, daysOnline = null) }
        compose.onNode(calendar).assertExists()
        text("Дней подряд онлайн").assertDoesNotExist()
        text("Время просмотра по форматам").assertDoesNotExist()
        compose.runOnIdle { user.value = user.value.copy(watchDays = emptyList(), recentEpisodes = null) }
        compose.onNode(calendar).assertDoesNotExist()
        text("Активность за 70 дней").assertDoesNotExist()
        text("Время просмотра по форматам").assertDoesNotExist()
    }

    @Test
    fun actionsAboveChartsUseBothColumnsOnPhone() = checkActions("phone-profile-actions")

    @Test
    @Config(qualifiers = "w900dp-h800dp-land-mdpi")
    fun actionsAboveChartsUseBothColumnsOnWideScreens() = checkActions("wide-profile-actions")

    @Test
    @Config(qualifiers = "w320dp-h568dp-port-mdpi", fontScale = 1.4f)
    fun longProfileActionsWrapInsideTheirColumns() = checkActions("phone-profile-actions-large-text")

    private fun checkActions(name: String) {
        openProfile(actions = true)
        capture(name)
        val bounds = listOf("Статистика просмотров", "Мои рецензии", "Мои публикации").map { fullLabel(it) }
        val (stats, reviews, posts) = bounds
        assertTrue(maxOf(stats.right, posts.right) <= reviews.left)
        assertTrue(maxOf(stats.bottom, reviews.bottom) <= posts.top)
        val calendarTop = text("Активность за 70 дней").getUnclippedBoundsInRoot().top
        assertTrue(bounds.all { it.bottom <= calendarTop })
    }

    private fun openProfile(actions: Boolean = false) = mutableStateOf(profile).also { user ->
        compose.setContent {
            CompositionLocalProvider(
                LocalUiLanguage provides ContentLanguage.Russian,
                LocalAppNavigationController provides remember { AppNavigationController() },
            ) {
                YummyDroidTheme {
                    AppAppearanceTheme(AppAppearance.Classic) {
                        ShelfDialog(
                            maxPanelWidth = 520.dp, onDismissRequest = {}, scrollBody = true,
                            paneTitle = "Профиль", confirmButton = null,
                            text = {
                                if (actions) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ProfileIdentity(id = profile.id, nickname = profile.nickname, avatarUrl = "")
                                    UserProfileActivity(
                                        user.value, ownPage = true, onMessage = null, onFriends = {}, onStats = {},
                                        work = UserWorkActions(null, {}, {}),
                                    ) {}
                                } else UserActivityCharts(user.value)
                            },
                        )
                    }
                }
            }
        }
    }

    private fun text(label: String) = compose.onNodeWithText(label, useUnmergedTree = true)

    private fun assertDay(ago: Int, episodes: Int) {
        val date = today.minusDays(ago.toLong()).format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))
        val config = compose.onNode(calendar).fetchSemanticsNode().config
        assertEquals(69f - ago, config[SemanticsProperties.ProgressBarRangeInfo].current)
        val caption = config[SemanticsProperties.StateDescription]
        assertTrue(date in caption && "Серий: $episodes" in caption, caption)
        text(caption).assertIsDisplayed()
    }

    private fun fullLabel(label: String, scale: Float? = null) = text(label).run {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        if (scale != null) assertEquals(scale, layout.layoutInput.density.fontScale, 0.01f, label)
        // Native text metrics can exceed the rounded size by a fraction of a pixel.
        assertEquals(label.length, layout.getLineEnd(layout.lineCount - 1), label)
        for (line in 0 until layout.lineCount) {
            assertFalse(layout.isLineEllipsized(line), label)
            val lineWidth = layout.getLineRight(line) - layout.getLineLeft(line)
            assertTrue(lineWidth <= layout.size.width + 1f,
                "$label line $line needs $lineWidth px with width ${layout.size.width}")
        }
        val panel = compose.onNode(hasDialogTitle("Профиль")).getUnclippedBoundsInRoot()
        val bounds = getUnclippedBoundsInRoot()
        assertTrue(bounds.left >= panel.left && bounds.right <= panel.right, "$label $bounds outside $panel")
        bounds
    }

    private fun checkLayout(wide: Boolean, scale: Float = 1f) {
        fun fullLabel(label: String) = fullLabel(label, scale)
        fullLabel("Активность за 70 дней")
        fullLabel("Дней подряд онлайн")
        fullLabel("124")
        fullLabel("Время просмотра по форматам")
        val total = fullLabel("140\u00A0ч 24\u00A0мин")
        val labels = formats.map { fullLabel(it.label) }
        val values = listOf("86 ч 12 мин", "31 ч 45 мин", "14 ч 30 мин", "7 ч 15 мин", "42 мин").map(::fullLabel)
        if (wide) assertTrue(total.right <= labels.first().left) else assertTrue(total.bottom <= labels.first().top)
        labels.zip(values).forEach { (name, value) ->
            assertTrue(name.right <= value.left && name.top < value.bottom && name.bottom > value.top, "$name $value")
        }
        assertTrue(labels.zipWithNext().all { (above, below) -> above.bottom <= below.top })
    }

    private fun capture(name: String) {
        compose.mainClock.advanceTimeBy(600)
        val image = compose.runOnIdle {
            val view = checkNotNull(frontDialog().window).decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val directory = File("build/reports/gui-audit").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
