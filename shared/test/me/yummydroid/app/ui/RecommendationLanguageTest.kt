package me.yummydroid.app.ui

import me.yummydroid.app.data.ContentLanguage
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationLanguageTest {
    @Test fun changingLanguageDetachesBothTabsAndLateResponsesEvenOnBack() {
        val session = RecommendationSession(null)
        val grid = session.grid
        val first = session.pagesFor(ContentLanguage.Russian)
        first[null] = emptyList()
        first[42] = emptyList()
        assertSame(first, session.pagesFor(ContentLanguage.Russian))

        val translated = session.pagesFor(ContentLanguage.English)
        assertTrue(translated.isEmpty())
        first[43] = emptyList()
        assertTrue(session.pages.isEmpty())
        translated[42] = emptyList()

        val back = session.pagesFor(ContentLanguage.Russian)
        assertNotSame(first, back)
        assertTrue(back.isEmpty())
        assertSame(grid, session.grid)
    }
}
