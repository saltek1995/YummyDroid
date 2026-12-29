package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals

class ReadingContentTest {
    @Test
    fun longFieldsAndManyImagesKeepTheLastParagraphAndLimitImageRequests() {
        val intro = "Длинная строка 📺 ".repeat(5_000).trim()
        val markup = "<p title='" + "a > ".repeat(10_000) + "'>" + intro + "</p>" +
            "<img src='/images/a.webp'>".repeat(1_000) + "<p>Последняя &amp; важная строка</p>"
        val content = markup.readingContent()
        assertEquals(intro + "\nПоследняя & важная строка", content.text)
        assertEquals(32, content.blocks.filterIsInstance<ReadingBlock.Image>().size)
        assertEquals(ReadingBlock.Paragraph("Последняя & важная строка"), content.blocks.last())
    }
}
