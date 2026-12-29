package me.yummydroid.app.ui.components

import me.yummydroid.app.ui.showsKeyboardFocus

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SweepGradientShader
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.yummydroid.app.ui.theme.YummyColors

private const val BorderTurnNanos = 4_200_000_000L
private const val BorderFadeNanos = 80_000_000f
private val borderPurple = Color(0xFF5A2A78)
private val borderShadow = Color(0xFF26113A)
private val borderColors = listOf(
    borderShadow, borderPurple, YummyColors.focus, borderPurple,
    borderShadow, YummyColors.focus, borderPurple, borderShadow,
)
private val borderStops = listOf(0f, .16f, .30f, .44f, .58f, .72f, .86f, 1f)

internal fun focusBorderDegrees(frameNanos: Long): Float =
    (frameNanos % BorderTurnNanos) * (360f / BorderTurnNanos)

internal fun focusBorderOpacity(elapsedNanos: Long): Float =
    (elapsedNanos / BorderFadeNanos).coerceIn(0f, 1f)

internal data class FocusBorderGeometry(val origin: Offset, val frame: Size, val radius: CornerRadius)

internal fun focusBorderGeometry(
    widthPx: Float,
    heightPx: Float,
    strokeWidthPx: Float,
    highlightStrokeWidthPx: Float,
    cornerRadiusPx: Float,
): FocusBorderGeometry {
    val inset = maxOf(strokeWidthPx, highlightStrokeWidthPx) / 2f
    val frame = Size((widthPx - 2 * inset).coerceAtLeast(0f), (heightPx - 2 * inset).coerceAtLeast(0f))
    val radius = cornerRadiusPx.coerceIn(0f, frame.minDimension / 2f)
    return FocusBorderGeometry(Offset(inset, inset), frame, CornerRadius(radius))
}

internal fun Modifier.animatedFocusBorder(
    active: Boolean,
    cornerRadius: Dp = 8.dp,
    borderWidth: Dp = 2.dp,
    highlightWidth: Dp = 2.5.dp,
): Modifier = if (!active) this else composed {
    if (!showsKeyboardFocus()) return@composed this

    // Only the fade starts with focus. The frame clock keeps all posters on the same turn.
    var degrees by remember { mutableFloatStateOf(0f) }
    var opacity by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var start = Long.MIN_VALUE
        while (true) withInfiniteAnimationFrameNanos { time ->
            if (start == Long.MIN_VALUE) start = time
            opacity = focusBorderOpacity(time - start)
            degrees = focusBorderDegrees(time)
        }
    }
    drawWithCache {
        val base = Stroke(borderWidth.toPx())
        val highlight = Stroke(highlightWidth.toPx())
        val (origin, frame, radius) = focusBorderGeometry(
            size.width, size.height, base.width, highlight.width, cornerRadius.toPx(),
        )
        val pivot = Offset(size.width / 2f, size.height / 2f)
        // The end stops match. Rotate the shader, keeping the outline fixed.
        val sweep = ShaderBrush(SweepGradientShader(pivot, borderColors, borderStops))
        val matrix = Matrix()
        onDrawWithContent {
            drawContent()
            val alpha = opacity
            if (alpha <= 0f || frame.isEmpty()) return@onDrawWithContent
            matrix.reset()
            matrix.translate(pivot.x, pivot.y)
            matrix.rotateZ(degrees)
            matrix.translate(-pivot.x, -pivot.y)
            sweep.transform = matrix
            drawRoundRect(borderPurple, origin, frame, radius, style = base, alpha = .82f * alpha)
            drawRoundRect(sweep, origin, frame, radius, style = highlight, alpha = .95f * alpha)
        }
    }
}
