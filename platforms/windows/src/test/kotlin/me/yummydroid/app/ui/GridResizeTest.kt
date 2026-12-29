package me.yummydroid.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalComposeUiApi::class)
class GridResizeTest {
    @Test fun changingColumnsDoesNotWalkBackThroughTheCatalog() = runBlocking(Dispatchers.Swing) {
        for (lead in 0..1) {
            var grid by mutableStateOf(AdaptiveGrid(0.dp, 6, 200.dp))
            val state = LazyGridState(30 + lead, 54)
            val scene = ImageComposeScene(960, 450, Density(1f), coroutineContext = coroutineContext) {
                ClientGridLayout(state, grid, PaddingValues(0.dp)) {
                    if (lead == 1) item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.height(64.dp))
                    }
                    items(180, key = { it }) { Box(Modifier.height(grid.itemHeight)) }
                }
            }
            var time = 0L
            fun checkRow(columns: Int, height: Int, first: Int, offset: Int) {
                grid = AdaptiveGrid(0.dp, columns, height.dp)
                repeat(3) { scene.render(time).close(); time += 16_000_000L }
                assertEquals(first + lead, state.firstVisibleItemIndex, "columns=$columns lead=$lead")
                assertEquals(offset, state.firstVisibleItemScrollOffset)
            }
            try {
                checkRow(6, 200, 30, 54)
                repeat(3) {
                    checkRow(7, 180, 28, 49)
                    checkRow(6, 200, 30, 54)
                }
                state.requestScrollToItem(48 + lead, 108)
                checkRow(6, 200, 48, 108)
                checkRow(7, 180, 42, 98)
                checkRow(6, 200, 48, 108)
            } finally {
                scene.close()
            }
        }
    }
}
