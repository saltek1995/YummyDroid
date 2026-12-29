package me.yummydroid.app.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.formatNotificationTimestamp
import me.yummydroid.app.ui.theme.YummyDroidTheme
import org.jetbrains.skia.EncodedImageFormat

@OptIn(ExperimentalComposeUiApi::class)
class DesktopSavedPeopleTest {
    @Test
    fun signedInViewerSeesTheWebsiteStreakAndFormatBreakdownOnTheirProfile() = runBlocking(Dispatchers.Swing) {
        val today = LocalDate.now()
        val days = (0L until 70).joinToString(",") { ago ->
            val at = today.minusDays(ago).atTime(12, 0).atZone(ZoneId.systemDefault()).toEpochSecond()
            val episodes = (ago * 13 + ago * ago / 3) % 12
            """{"when":$at,"ep_count":$episodes,"duration":${episodes * 1440}}"""
        }
        val api = offlineCommunityApi { request ->
            assertEquals("/users/id7", request.url.encodedPath)
            """{"id":7,"nickname":"Мира","register_date":1600000000,"days_online":3,"watches":{"sum":[
                {"name":"ТВ-сериалы","spent_time":330000},{"name":"Фильмы","spent_time":9600},
                {"name":"OVA","spent_time":2400}],"history":[$days]}}"""
        }
        val person = ClientAccountPage.Person(7)
        val navigation = ClientAccountNavigation(openPage = {
            when (it) {
                is ClientAccountPage.UserTitles -> error("Unexpected list")
                is ClientAccountPage.Library -> error("Unexpected library")
                else -> true
            }
        }).apply { show(person) }
        val scene = ImageComposeScene(960, 640, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme {
                AppAppearanceTheme(AppAppearance.Classic) {
                    DesktopPersonPage(api, "local", 7, person, navigation, openAnime = {}, dismiss = {})
                }
            }
        }
        var time = 0L
        try {
            withTimeout(5_000) {
                while (true) {
                    scene.render(time).close()
                    time += 50_000_000L
                    val text = scene.semanticsOwners.flatMap { labels(it.rootSemanticsNode) }
                    if ("Время просмотра по форматам" in text) {
                        assertTrue(listOf("Мира", "Дней подряд онлайн", "3", "ТВ-сериалы", "Фильмы", "OVA")
                            .all { it in text }, text.toString())
                        assertTrue(text.any { it.replace('\u00A0', ' ') == "95 ч" })
                        assertTrue(listOf("Мои рецензии", "Мои публикации", "Статистика просмотров", "Списки аниме")
                            .all { it in text }, text.toString())
                        assertFalse(text.any { it == "Друзья" || it == "Коллекции" || it == "Мои коллекции" })
                        assertFalse(text.any { it.startsWith("Время просмотра ·") })
                        break
                    }
                    delay(5)
                }
            }
            repeat(10) { scene.render(time).close(); time += 50_000_000L }
            fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)
            val layout = scene.semanticsOwners.flatMap { nodes(it.rootSemanticsNode) }
            fun bounds(text: String) = layout.first {
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { label -> label.text == text }
            }.boundsInRoot
            val stats = bounds("Статистика просмотров")
            val joined = bounds("Дата регистрации · ${formatNotificationTimestamp(1_600_000_000)}")
            val recent = bounds("Серий за последние 180 дней · ${(0L until 70).sumOf { (it * 13 + it * it / 3) % 12 }}")
            assertTrue(joined.bottom <= recent.top && recent.bottom <= stats.top)
            val lists = bounds("Списки аниме")
            val reviews = bounds("Мои рецензии")
            val posts = bounds("Мои публикации")
            assertTrue(stats.right <= lists.left && reviews.right <= posts.left)
            assertTrue(stats.top < lists.bottom && lists.top < stats.bottom)
            assertTrue(reviews.top < posts.bottom && posts.top < reviews.bottom)
            assertTrue(stats.bottom <= reviews.top && lists.bottom <= posts.top)
            assertTrue(maxOf(reviews.bottom, posts.bottom) <= bounds("Активность за 70 дней").top)
            val directory = File("build/reports/gui-audit").apply { mkdirs() }
            scene.render(time).use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { png ->
                    directory.resolve("desktop-960x640-activity.png").writeBytes(png.bytes)
                }
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun guestCanReadPublicProfileStatisticsWithoutSendingCredentials() = runBlocking(Dispatchers.Swing) {
        val requests = AtomicInteger()
        val api = offlineCommunityApi { request ->
            assertEquals("/users/id7", request.url.encodedPath)
            assertNull(request.header("Authorization"))
            requests.incrementAndGet()
            """{"id":7,"nickname":"Анна","about":"Аниме","register_date":1600000000,"days_online":0,
                "last_online":1750000000,"watches":{"sum":[{"spent_time":3900}],"history":[{"ep_count":12}]}}"""
        }
        val scene = ImageComposeScene(960, 600, Density(1f), coroutineContext = coroutineContext) {
            YummyDroidTheme { ProfileDetails(api, 7) }
        }
        var time = 0L
        try {
            withTimeout(5_000) {
                while (true) {
                    scene.render(time).close()
                    time += 50_000_000L
                    val text = scene.semanticsOwners.flatMap { labels(it.rootSemanticsNode) }
                    if ("Анна" in text) {
                        val expected = listOf(
                            "ID 7", "Аниме", "Дата регистрации · ${formatNotificationTimestamp(1_600_000_000)}",
                            "Последний визит ${formatNotificationTimestamp(1_750_000_000)}", "Дней подряд онлайн · 0",
                            "Время просмотра · 1 ч 5 мин", "Серий за последние 180 дней · 12",
                        )
                        assertTrue(text.containsAll(expected), text.toString())
                        break
                    }
                    delay(5)
                }
            }
            assertEquals(1, requests.get())
        } finally {
            scene.close()
        }
    }

    private fun labels(node: SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::labels)
}
