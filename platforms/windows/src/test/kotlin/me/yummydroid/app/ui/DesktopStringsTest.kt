package me.yummydroid.app.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import me.yummydroid.app.R
import me.yummydroid.app.data.Blogger
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.ContentLanguage.English
import me.yummydroid.app.data.ContentLanguage.Russian
import me.yummydroid.app.data.ContentLanguage.Ukrainian

class DesktopStringsTest {
    @Test
    fun identicalDefaultLabelsKeepTheirOwnTranslations() {
        assertEquals("Назад", desktopText(Russian, R.string.ui_back))
        assertEquals("Предыдущая", desktopText(Russian, R.string.open_subtitles_previous))
        assertEquals("Back", desktopText(English, R.string.ui_back))
        assertEquals("Previous", desktopText(English, R.string.open_subtitles_previous))
    }

    @Test
    fun formatsTheSelectedTranslationOnEveryCall() {
        val selected = R.string.client_download_selected
        assertEquals("Вибрано 2 із 7", desktopText(Ukrainian, selected, 2, 7))
        assertEquals("Selected · 3 of 7", desktopText(English, selected, 3, 7))
        assertEquals("Выбрано 4 из 7", desktopText(Russian, selected, 4, 7))
        assertEquals("Вибрано 5 із 7", desktopText(Ukrainian, selected, 5, 7))
        assertEquals("Available · 1 of 3", desktopText(English, R.string.client_download_available, 1, 3))
        assertEquals("Seek by 1 s", desktopText(English, R.string.controls_seek, 1))
        assertEquals("Seek by 15 s", desktopText(English, R.string.controls_seek, 15))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun bloggerStatsInflectEachCountInTheSelectedLanguage() = runBlocking(Dispatchers.Swing) {
        fun checkStats(language: ContentLanguage, videos: Long, followers: Long, expected: String) {
            val author = Blogger(1L, "Author", "", "", videos, followers, false)
            var actual: String? = null
            val scene = ImageComposeScene(100, 100, Density(1f), coroutineContext = coroutineContext) {
                CompositionLocalProvider(LocalUiLanguage provides language) {
                    actual = author.stats()
                }
            }
            try {
                scene.render(0L).close()
                assertEquals(expected, actual)
            } finally {
                scene.close()
            }
        }
        checkStats(English, 1, 0, "1 video · 0 subscribers")
        checkStats(English, 2, 1, "2 videos · 1 subscriber")
        checkStats(English, 0, 21, "0 videos · 21 subscribers")
        checkStats(Russian, 5, 21, "5 видео · 21 подписчик")
        checkStats(Russian, 21, 22, "21 видео · 22 подписчика")
        checkStats(Russian, 1, 111, "1 видео · 111 подписчиков")
        checkStats(Ukrainian, 2, 11, "2 відео · 11 підписників")
        checkStats(Ukrainian, 11, 2, "11 відео · 2 підписники")
    }

    @Test
    fun formatsWindowsMessagesInTheSelectedLanguage() {
        val message = R.string.session_site_section_load_failed
        assertEquals("Не удалось загрузить раздел «ТОП».", desktopText(Russian, message, "ТОП"))
        assertEquals("Could not load the “Top” section.", desktopText(English, message, "Top"))
        assertEquals("Не вдалося завантажити розділ «ТОП».", desktopText(Ukrainian, message, "ТОП"))
    }

    @Test
    fun missingTranslationUsesDefaultEvenWhenAnotherLanguageExists() {
        assertEquals("Назад", DesktopString("Назад", "Back", null).value(Ukrainian))
        assertEquals("Назад", DesktopString("Назад", null, "Повернутися").value(English))
    }
}

internal fun russianText(id: Int) = desktopText(Russian, id)
