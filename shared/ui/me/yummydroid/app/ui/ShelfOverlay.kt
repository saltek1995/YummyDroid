package me.yummydroid.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import kotlin.math.abs
import kotlin.math.roundToInt

private val NoBars = PaddingValues(0.dp)
internal val LocalShelfOverlayInsets = compositionLocalOf { NoBars }
private enum class ShelfSlot { Header, Footer, Body }

// Keep the fade near the last row of buttons even when the toolbar wraps.
private fun Density.shelfGradient(color: Color, start: Float, end: Float): Brush {
    val height = abs(end - start).coerceAtLeast(1f)
    val fade = (86.dp.toPx() / height).coerceAtMost(1f)
    return Brush.verticalGradient(
        0f to color.copy(alpha = 0.94f),
        (1f - 0.58f * fade) to color.copy(alpha = 0.84f),
        (1f - 0.37f * fade) to color.copy(alpha = 0.70f),
        (1f - 0.14f * fade) to color.copy(alpha = 0.17f),
        1f to color.copy(alpha = 0f),
        startY = start,
        endY = end,
    )
}

// Android's main bars already include the fade in their own measured padding.
@Composable
internal fun Modifier.shelfShade(top: Boolean): Modifier {
    val background = MaterialTheme.colorScheme.background
    return drawWithCache {
        val shade = if (top) shelfGradient(background, 0f, size.height) else shelfGradient(background, size.height, 0f)
        onDrawBehind { drawRect(shade) }
    }
}

// One fade across stacked controls avoids a dark seam between the toolbar and the tab strip.
@Composable
private fun Modifier.shelfShades(insets: PaddingValues, topShadeAlpha: () -> Float): Modifier {
    if (insets == NoBars) return this
    val background = MaterialTheme.colorScheme.background
    return drawWithCache {
        val fade = 22.dp.toPx()
        val top = insets.calculateTopPadding().toPx()
        val bottom = insets.calculateBottomPadding().toPx()
        val upper = if (top > 0) shelfGradient(background, 0f, top + fade) else null
        val lower = if (bottom > 0) shelfGradient(background, size.height, size.height - bottom - fade) else null
        onDrawWithContent {
            drawContent()
            if (upper != null) drawRect(upper, size = size.copy(height = top + fade), alpha = topShadeAlpha())
            if (lower != null) drawRect(lower, Offset(0f, size.height - bottom - fade), size.copy(height = bottom + fade))
        }
    }
}

/** Measure fixed controls first. Nested sections add their bars to the same scroll viewport. */
@Composable
internal fun ShelfOverlay(
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
    footer: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val inherited = LocalShelfOverlayInsets.current
    val foreground = MaterialTheme.colorScheme.onBackground
    SubcomposeLayout(modifier.fillMaxSize()) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val bars = constraints.copy(minHeight = 0)
        val top = subcompose(ShelfSlot.Header) {
            CompositionLocalProvider(LocalContentColor provides foreground) {
                Box(Modifier.fillMaxWidth()) { header() }
            }
        }.single().measure(bars)
        val bottom = subcompose(ShelfSlot.Footer) {
            CompositionLocalProvider(LocalContentColor provides foreground) {
                Box(Modifier.fillMaxWidth()) { footer() }
            }
        }.single().measure(bars.copy(maxHeight = height - top.height))
        val insets = PaddingValues(
            top = inherited.calculateTopPadding() + top.height.toDp(),
            bottom = inherited.calculateBottomPadding() + bottom.height.toDp(),
        )
        val body = subcompose(ShelfSlot.Body) {
            CompositionLocalProvider(LocalShelfOverlayInsets provides insets, LocalContentColor provides foreground) {
                Box(Modifier.fillMaxSize()) { content() }
            }
        }.single().measure(Constraints.fixed(width, height - top.height - bottom.height))
        layout(width, height) {
            body.place(0, top.height)
            top.place(0, 0)
            bottom.place(0, height - bottom.height)
        }
    }
}

// Only the scroll surface and its animation recording extend under the bars.
// The measured insets keep the first and last cards visible at rest.
internal fun Modifier.expandShelfViewport(insets: PaddingValues): Modifier =
    if (insets == NoBars) this else layout { measurable, constraints ->
        val top = insets.calculateTopPadding().roundToPx()
        val extra = top + insets.calculateBottomPadding().roundToPx()
        val child = measurable.measure(constraints.offset(vertical = extra))
        layout(child.width, (child.height - extra).coerceAtLeast(0)) {
            child.place(0, -top)
        }
    }

@OptIn(ExperimentalFoundationApi::class)
private class ShelfFocusScroll(val top: Float, val bottom: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        super.calculateScrollDistance(offset - top, size, (containerSize - top - bottom).coerceAtLeast(1f))
            .roundToInt().toFloat()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShelfScrollViewport(
    modifier: Modifier = Modifier,
    topShadeAlpha: () -> Float = { 1f },
    content: @Composable (PaddingValues) -> Unit,
) {
    val insets = LocalShelfOverlayInsets.current
    Box(modifier.expandShelfViewport(insets).shelfShades(insets, topShadeAlpha), propagateMinConstraints = true) {
        if (insets == NoBars) {
            content(insets)
        } else {
            val density = LocalDensity.current
            val focusScroll = remember(insets, density) {
                with(density) { ShelfFocusScroll(insets.calculateTopPadding().toPx(), insets.calculateBottomPadding().toPx()) }
            }
            CompositionLocalProvider(LocalShelfOverlayInsets provides NoBars, LocalBringIntoViewSpec provides focusScroll) {
                content(insets)
            }
        }
    }
}

internal val BrowseGridTopContentPadding = BrowseGridVerticalGap - ToolbarBottomPadding - ToolbarPlateInset
internal val BrowseFocusedCardBottomGap = 20.dp

internal fun PaddingValues.shelfGridPadding(
    horizontal: Dp, top: Dp = BrowseGridTopContentPadding, bottom: Dp = BrowseFocusedCardBottomGap,
) =
    PaddingValues(start = horizontal, end = horizontal,
        top = calculateTopPadding() + top, bottom = calculateBottomPadding() + bottom)
