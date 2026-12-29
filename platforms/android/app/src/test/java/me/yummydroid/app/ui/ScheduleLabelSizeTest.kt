package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class ScheduleLabelSizeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun calendarAndTitleLabelBoundsMatchComposeAcrossScalesAndNarrowSlots() {
        val sizes = mutableMapOf<Pair<Int, Int>, Int>()
        compose.setContent {
            Box {
                listOf(Density(2f), Density(1.5f), Density(2f, 1.4f)).forEachIndexed { index, density ->
                    CompositionLocalProvider(LocalDensity provides density) {
                        listOf("8", "Сегодня 24", "Декабрь", "Смотрю", "Поделиться", "123 млн").forEachIndexed { slot, label ->
                            val min = listOf(5.sp, 7.sp, 7.sp, 10.sp, 10.sp, 10.sp)[slot]
                            val max = listOf(12.sp, 15.sp, 14.sp, 12.sp, 13.sp, 14.sp)[slot]
                            val width = listOf(17.dp, 41.dp, 72.dp, 92.dp, 54.dp, 86.dp)[slot]
                            listOf(TextAutoSize.StepBased(min, max), CompactLabelSize(min, max)).forEachIndexed { i, size ->
                                BasicText(
                                    text = label, modifier = Modifier.width(width),
                                    style = TextStyle(fontWeight = FontWeight.Bold, lineHeight = 1.2.em),
                                    autoSize = size, maxLines = 1,
                                    onTextLayout = { sizes[(index * 6 + slot) to i] = it.size.height },
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.runOnIdle {
            assertEquals(36, sizes.size)
            repeat(18) { assertEquals("case $it", sizes[it to 0], sizes[it to 1]) }
        }
    }
}
