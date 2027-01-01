package me.yummydroid.app.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal fun Modifier.horizontalScrollEdgeContentFade(
    visibility: HorizontalScrollEdgeVisibility,
    edgeWidth: Dp = HorizontalScrollEdgeDefaultOverlayWidth,
    backwardEdgeInset: Dp = 0.dp,
): Modifier = composed {
    val density = LocalDensity.current
    val edgeWidthPx = remember(density, edgeWidth) { with(density) { edgeWidth.toPx() } }
    val backwardEdgeInsetPx = remember(density, backwardEdgeInset) {
        with(density) { backwardEdgeInset.toPx() }
    }
    val backwardProgress by animateFloatAsState(
        targetValue = visibility.backwardFraction.coerceIn(0f, 1f),
        animationSpec = tween(
            durationMillis = HorizontalScrollEdgeAnimationDurationMillis,
            easing = FastOutSlowInEasing,
        ),
        label = "horizontal-scroll-content-backward-edge",
    )
    val forwardProgress by animateFloatAsState(
        targetValue = visibility.forwardFraction.coerceIn(0f, 1f),
        animationSpec = tween(
            durationMillis = HorizontalScrollEdgeAnimationDurationMillis,
            easing = FastOutSlowInEasing,
        ),
        label = "horizontal-scroll-content-forward-edge",
    )
    graphicsLayer {
        // Keep the viewport clipped. Only DstIn needs its own render target.
        clip = true
        compositingStrategy = if (edgeWidthPx > 0f && (backwardProgress > 0.001f || forwardProgress > 0.001f)) {
            CompositingStrategy.Offscreen
        } else {
            CompositingStrategy.Auto
        }
    }.drawWithContent {
        drawContent()
        val width = edgeWidthPx.coerceIn(0f, size.width)
        if (width <= 0f) return@drawWithContent
        if (backwardProgress > 0.001f) {
            val inset = backwardEdgeInsetPx.coerceIn(0f, size.width)
            drawLeftEdgeFade(inset, width, backwardProgress)
        }
        if (forwardProgress > 0.001f) drawRightEdgeFade(size.width, width, forwardProgress)
    }
}

internal fun edgeFadeMaskAlpha(
    baseAlpha: Float,
    visibilityFraction: Float,
): Float {
    val progress = visibilityFraction.coerceIn(0f, 1f)
    val resolvedBase = baseAlpha.coerceIn(0f, 1f)
    return 1f - progress * (1f - resolvedBase)
}

internal fun edgeFadeProgress(
    distanceToEdgePx: Float,
    fadeWidthPx: Float,
): Float {
    val width = fadeWidthPx.coerceAtLeast(1f)
    val linearProgress = ((width - distanceToEdgePx) / width).coerceIn(0f, 1f)
    return smoothEdgeFadeProgress(linearProgress)
}

internal fun smoothEdgeFadeProgress(progress: Float): Float {
    val boundedProgress = progress.coerceIn(0f, 1f)
    return boundedProgress * boundedProgress * (3f - 2f * boundedProgress)
}

internal fun edgeFadeColorStops(
    visibilityFraction: Float,
    fadeFromStart: Boolean,
): Array<Pair<Float, Color>> {
    val stops = arrayOf(
        0f to Color.White.copy(alpha = edgeFadeMaskAlpha(0f, visibilityFraction)),
        0.18f to Color.White.copy(alpha = edgeFadeMaskAlpha(0.18f, visibilityFraction)),
        0.42f to Color.White.copy(alpha = edgeFadeMaskAlpha(0.46f, visibilityFraction)),
        0.70f to Color.White.copy(alpha = edgeFadeMaskAlpha(0.78f, visibilityFraction)),
        1f to Color.White,
    )
    if (fadeFromStart) return stops
    return stops
        .map { stop -> (1f - stop.first) to stop.second }
        .asReversed()
        .toTypedArray()
}

internal val HorizontalScrollEdgeDefaultOverlayWidth = 128.dp
private const val HorizontalScrollEdgeAnimationDurationMillis = 220

// HorizontalScrollEdgeFrame
@Composable
internal fun HorizontalScrollEdgeFrame(
    state: LazyListState,
    modifier: Modifier = Modifier,
    edgeWidth: Dp = HorizontalScrollEdgeDefaultOverlayWidth,
    content: @Composable BoxScope.() -> Unit,
) {
    val edgeVisibility = rememberHorizontalScrollEdgeVisibility(state, edgeWidth)
    Box(
        modifier = modifier
            .horizontalScrollEdgeContentFade(
                visibility = edgeVisibility,
                edgeWidth = edgeWidth,
            ),
        content = content,
    )
}

@Composable
internal fun rememberHorizontalScrollEdgeVisibility(
    state: LazyListState,
    edgeWidth: Dp = HorizontalScrollEdgeDefaultOverlayWidth,
    backwardEdgeInset: Dp = 0.dp,
): HorizontalScrollEdgeVisibility {
    val density = LocalDensity.current
    val edgeWidthPx = remember(density, edgeWidth) { with(density) { edgeWidth.toPx() } }
    val backwardEdgeInsetPx = remember(density, backwardEdgeInset) {
        with(density) { backwardEdgeInset.toPx() }
    }
    val edgeVisibility by remember(state, edgeWidthPx, backwardEdgeInsetPx) {
        derivedStateOf {
            val layoutInfo = state.layoutInfo
            val visibleItems = layoutInfo.visibleItemsInfo
            val first = visibleItems.firstOrNull()
            val last = visibleItems.lastOrNull()
            resolveHorizontalScrollEdgeVisibility(
                canScrollBackward = state.canScrollBackward,
                canScrollForward = state.canScrollForward,
                viewport = HorizontalScrollViewport(
                    totalItemsCount = layoutInfo.totalItemsCount,
                    firstVisibleIndex = first?.index,
                    firstVisibleOffset = first?.offset,
                    lastVisibleIndex = last?.index,
                    lastVisibleEndOffset = last?.let { it.offset + it.size },
                    viewportEndOffset = layoutInfo.viewportSize.width,
                ),
                edgeWidthPx = edgeWidthPx,
                backwardEdgeInsetPx = backwardEdgeInsetPx,
            )
        }
    }
    return edgeVisibility
}

internal data class HorizontalScrollEdgeVisibility(
    val backward: Boolean,
    val forward: Boolean,
    val backwardFraction: Float = if (backward) 1f else 0f,
    val forwardFraction: Float = if (forward) 1f else 0f,
)

internal data class HorizontalScrollViewport(
    val totalItemsCount: Int,
    val firstVisibleIndex: Int?,
    val firstVisibleOffset: Int?,
    val lastVisibleIndex: Int?,
    val lastVisibleEndOffset: Int?,
    val viewportEndOffset: Int,
)

internal fun resolveHorizontalScrollEdgeVisibility(
    canScrollBackward: Boolean,
    canScrollForward: Boolean,
    viewport: HorizontalScrollViewport,
    edgeWidthPx: Float = 0f,
    backwardEdgeInsetPx: Float = 0f,
): HorizontalScrollEdgeVisibility {
    val resolvedFirstOffset = viewport.firstVisibleOffset
    val resolvedLastEndOffset = viewport.lastVisibleEndOffset
    val hasVisibleItems = viewport.totalItemsCount > 0 &&
        viewport.firstVisibleIndex != null &&
        resolvedFirstOffset != null &&
        viewport.lastVisibleIndex != null &&
        resolvedLastEndOffset != null
    if (!hasVisibleItems) return HorizontalScrollEdgeVisibility(backward = false, forward = false)

    val resolvedEdgeWidth = edgeWidthPx.coerceAtLeast(1f)
    val backwardFraction = if (canScrollBackward) {
        edgeFadeProgress(
            distanceToEdgePx = resolvedFirstOffset.toFloat() - backwardEdgeInsetPx.coerceAtLeast(0f),
            fadeWidthPx = resolvedEdgeWidth,
        )
    } else {
        0f
    }
    val forwardFraction = if (canScrollForward) {
        edgeFadeProgress(
            distanceToEdgePx = viewport.viewportEndOffset - resolvedLastEndOffset.toFloat(),
            fadeWidthPx = resolvedEdgeWidth,
        )
    } else {
        0f
    }
    return HorizontalScrollEdgeVisibility(
        backward = backwardFraction > 0.001f,
        forward = forwardFraction > 0.001f,
        backwardFraction = backwardFraction,
        forwardFraction = forwardFraction,
    )
}

internal fun Modifier.physicalEdgeContentFade(
    offsetPx: Float,
    itemWidthPx: Float,
    viewportEndPx: Float,
    fadeWidthPx: Float,
    fadeBeforeLeftEdge: Boolean = true,
    fadeBeforeRightEdge: Boolean = true,
): Modifier {
    val left = PhysicalEdgeFade(
        distanceToEdgePx = offsetPx,
        itemWidthPx = itemWidthPx,
        fadeWidthPx = fadeWidthPx,
        fadeBeforeEdge = fadeBeforeLeftEdge,
    )
    val right = PhysicalEdgeFade(
        distanceToEdgePx = viewportEndPx - (offsetPx + itemWidthPx),
        itemWidthPx = itemWidthPx,
        fadeWidthPx = fadeWidthPx,
        fadeBeforeEdge = fadeBeforeRightEdge,
    )
    if (!left.visible && !right.visible) return this
    return graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
    }.drawWithContent {
        drawContent()
        drawPhysicalEdgeFade(left, right, fadeWidthPx)
    }
}

private class PhysicalEdgeFade(
    distanceToEdgePx: Float,
    itemWidthPx: Float,
    fadeWidthPx: Float,
    fadeBeforeEdge: Boolean,
) {
    val hiddenPx = (-distanceToEdgePx).coerceIn(0f, itemWidthPx)
    val fraction = if (fadeBeforeEdge) {
        edgeFadeProgress(distanceToEdgePx, fadeWidthPx)
    } else {
        (hiddenPx / fadeWidthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
    }
    val visible = fraction > 0.001f
}

private fun DrawScope.drawPhysicalEdgeFade(left: PhysicalEdgeFade, right: PhysicalEdgeFade, fadeWidthPx: Float) {
    val width = size.width
    val resolvedFadeWidth = fadeWidthPx.coerceIn(1f, width)
    val leftHidden = left.hiddenPx.coerceIn(0f, width)
    drawLeftEdgeFade(leftHidden, resolvedFadeWidth, left.fraction)
    val rightVisibleEnd = (width - right.hiddenPx).coerceIn(0f, width)
    if (right.visible && rightVisibleEnd > 0f) {
        drawRightEdgeFade(
            rightVisibleEnd = rightVisibleEnd,
            fadeWidth = resolvedFadeWidth,
            visibilityFraction = right.fraction,
        )
    }
}

private fun DrawScope.drawLeftEdgeFade(
    leftHidden: Float,
    fadeWidth: Float,
    visibilityFraction: Float,
) {
    if (leftHidden > 0f) {
        drawRect(
            color = Color.Transparent,
            topLeft = Offset.Zero,
            size = Size(leftHidden, size.height),
            blendMode = BlendMode.DstIn,
        )
    }
    if (!(leftHidden < size.width && visibilityFraction > 0.001f)) return
    val fadeEnd = (leftHidden + fadeWidth).coerceAtMost(size.width)
    drawRect(
        brush = Brush.horizontalGradient(
            colorStops = edgeFadeColorStops(
                visibilityFraction = visibilityFraction,
                fadeFromStart = true,
            ),
            startX = leftHidden,
            endX = fadeEnd,
        ),
        topLeft = Offset(leftHidden, 0f),
        size = Size(fadeEnd - leftHidden, size.height),
        blendMode = BlendMode.DstIn,
    )
}

private fun DrawScope.drawRightEdgeFade(
    rightVisibleEnd: Float,
    fadeWidth: Float,
    visibilityFraction: Float,
) {
    val fadeStart = (rightVisibleEnd - fadeWidth).coerceAtLeast(0f)
    drawRect(
        brush = Brush.horizontalGradient(
            colorStops = edgeFadeColorStops(
                visibilityFraction = visibilityFraction,
                fadeFromStart = false,
            ),
            startX = fadeStart,
            endX = rightVisibleEnd,
        ),
        topLeft = Offset(fadeStart, 0f),
        size = Size(rightVisibleEnd - fadeStart, size.height),
        blendMode = BlendMode.DstIn,
    )
}

internal val HorizontalScrollEdgeContentPadding = 36.dp
