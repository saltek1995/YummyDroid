package me.yummydroid.app.ui

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = ComposeTestApplication::class)
class DetailsCommentRenderingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun expandingStagesRowsButRestoringAnOpenCardPreservesScrollExtent() {
        val expanded = mutableStateOf(false)
        val count = mutableStateOf(80)
        val anime = mutableStateOf(1L)
        val observed = mutableListOf<Int>()
        compose.setContent {
            val rows = rememberRenderedCommentCount(anime.value, expanded.value, count.value)
            SideEffect { observed += rows }
        }
        compose.runOnIdle {
            assertEquals(0, observed.last())
            expanded.value = true
        }
        compose.runOnIdle {
            assertTrue(observed.any { it in 1..79 }, observed.toString())
            assertEquals(80, observed.last())
            count.value = 4
        }
        compose.runOnIdle {
            assertEquals(4, observed.last())
            observed.clear()
            anime.value = 2L
            count.value = 60
        }
        compose.runOnIdle {
            assertEquals(60, observed.first())
            expanded.value = false
        }
        compose.runOnIdle { assertEquals(0, observed.last()) }
    }
}
