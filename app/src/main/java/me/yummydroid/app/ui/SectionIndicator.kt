package me.yummydroid.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.sqrt

internal val SectionDiscSize = 42.dp

// Coordinates are in pages, so reversing a swipe retraces exactly the same shape.
internal data class SectionLiquid(val page: Int, val fraction: Float) {
    val left = page + trail(fraction)
    val right = page + 1f - trail(1f - fraction)
    val leftRadius = sqrt(1f - fraction)
    val rightRadius = sqrt(fraction)

    private fun trail(t: Float) = t * t * t * t
}

internal fun sectionLiquid(position: Float, count: Int): SectionLiquid {
    val bounded = position.coerceIn(0f, (count - 1).coerceAtLeast(0).toFloat())
    return SectionLiquid(bounded.toInt(), bounded - bounded.toInt())
}

internal fun Modifier.sectionBackdrop(position: () -> Float, count: Int, colors: ColorScheme) = drawWithCache {
    val liquid = sectionLiquid(position(), count)
    val step = size.width / count
    val radius = SectionDiscSize.toPx() / 2f
    val y = size.height / 2f
    val border = Stroke(1.dp.toPx())
    val background = colors.surface.copy(alpha = 0.87f)
    val outline = colors.onSurface.copy(alpha = 0.1f)
    val a = (liquid.left + 0.5f) * step
    val b = (liquid.right + 0.5f) * step
    val r1 = radius * liquid.leftRadius
    val r2 = radius * liquid.rightRadius
    val bridge = if (b - a > (r1 + r2) * 0.7071f) liquidBridge(a, b, y, r1, r2) else null
    val direction = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
    val layer = Paint()
    fun DrawScope.drawLiquid(color: Color, mode: BlendMode) {
        scale(direction, 1f) {
            drawCircle(color, r1, Offset(a, y), blendMode = mode)
            if (r2 > 0f) drawCircle(color, r2, Offset(b, y), blendMode = mode)
            if (bridge != null) drawPath(bridge, color, blendMode = mode)
        }
    }
    onDrawWithContent {
        scale(direction, 1f) {
            repeat(count) { index ->
                val center = Offset((index + 0.5f) * step, y)
                drawCircle(background, radius, center)
                drawCircle(outline, radius - border.width / 2f, center, style = border)
            }
        }
        drawLiquid(colors.primary, BlendMode.SrcOver)
        // Tint only the part of each icon actually covered by the moving shape.
        drawContext.canvas.withSaveLayer(size.toRect(), layer) {
            drawContent()
            drawLiquid(colors.onPrimary, BlendMode.SrcAtop)
        }
    }
}

// Join the two round ends along their tangents. The neck thins as the smaller
// drop drains away, then disappears inside the remaining circle.
private fun liquidBridge(a: Float, b: Float, y: Float, r1: Float, r2: Float): Path {
    val start = r1 * 0.7071f
    val end = r2 * 0.7071f
    val x1 = a + start
    val x2 = b - end
    val neck = minOf(r1, r2) * 0.32f
    val mid = (x1 + x2) * 0.5f
    val reach = (x2 - x1) * 0.35f
    val c1 = minOf(start - neck, reach)
    val c2 = minOf(end - neck, reach)
    return Path().apply {
        moveTo(x1, y - start)
        cubicTo(x1 + c1, y - start + c1, mid - reach * 0.5f, y - neck, mid, y - neck)
        cubicTo(mid + reach * 0.5f, y - neck, x2 - c2, y - end + c2, x2, y - end)
        lineTo(x2, y + end)
        cubicTo(x2 - c2, y + end - c2, mid + reach * 0.5f, y + neck, mid, y + neck)
        cubicTo(mid - reach * 0.5f, y + neck, x1 + c1, y + start - c1, x1, y + start)
        close()
    }
}
