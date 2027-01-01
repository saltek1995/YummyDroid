package me.yummydroid.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.sqrt
import me.yummydroid.app.ui.theme.YummyRadii

internal val SectionButtonSize = 42.dp

// Coordinates are in pages, so reversing a swipe retraces exactly the same shape.
internal data class SectionLiquid(val page: Int, val fraction: Float) {
    val left = page + trail(fraction)
    val right = page + 1f - trail(1f - fraction)
    val leftRadius = sqrt(1f - fraction)
    val rightRadius = sqrt(fraction)
    // Round the moving ends into drops and settle into the same outline as every toolbar button.
    val roundness = 4f * fraction * (1f - fraction)

    private fun trail(t: Float) = t * t * t * t
}

internal fun sectionLiquid(position: Float, count: Int): SectionLiquid {
    val bounded = position.coerceIn(0f, (count - 1).coerceAtLeast(0).toFloat())
    return SectionLiquid(bounded.toInt(), bounded - bounded.toInt())
}

internal fun Modifier.sectionBackdrop(
    position: () -> Float, count: Int, colors: ColorScheme, gap: SectionGap? = null,
    alignIconsToTop: Boolean = false,
    highlight: Boolean = true,
) = graphicsLayer().drawWithCache {
    val space = gap?.width?.roundToPx()?.toFloat() ?: 0f
    val step = (size.width - space) / count
    fun center(index: Float): Float = (index + 0.5f) * step +
        if (gap == null) 0f else space * (index - gap.before + 1f).coerceIn(0f, 1f)
    val radius = SectionButtonSize.toPx() / 2f
    val corner = YummyRadii.action.toPx()
    val y = if (alignIconsToTop) ToolbarTarget.roundToPx() / 2f else size.height / 2f
    val border = Stroke(1.dp.toPx())
    val background = colors.surface.copy(alpha = 0.87f)
    val outline = colors.onSurface.copy(alpha = 0.1f)
    val direction = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
    val layer = Paint()
    val bounds = size.toRect()
    val bridge = Path()
    onDrawWithContent {
        // Reading the offset here keeps the drawing cache alive across pager frames.
        val liquid = sectionLiquid(position(), count)
        val curve = (corner + (radius - corner) * liquid.roundness) / radius
        val left = SectionDrop(center(liquid.left), radius * liquid.leftRadius)
        val right = SectionDrop(center(liquid.right), radius * liquid.rightRadius)
        val tangent = 1f - curve * (1f - 0.7071f)
        val connected = right.x - left.x > (left.radius + right.radius) * tangent
        if (connected) bridge.liquidBridge(left, right, y, tangent)
        fun DrawScope.drop(drop: SectionDrop, color: Color, mode: BlendMode) {
            val r = drop.radius
            drawRoundRect(color, Offset(drop.x - r, y - r), Size(r * 2, r * 2), CornerRadius(r * curve), blendMode = mode)
        }
        fun DrawScope.drawLiquid(color: Color, mode: BlendMode) {
            scale(direction, 1f) {
                drop(left, color, mode)
                if (right.radius > 0f) drop(right, color, mode)
                if (connected) drawPath(bridge, color, blendMode = mode)
            }
        }
        scale(direction, 1f) {
            repeat(count) { index ->
                val origin = Offset(center(index.toFloat()) - radius, y - radius)
                val side = 2 * radius
                val inset = border.width / 2f
                drawRoundRect(background, origin, Size(side, side), CornerRadius(corner))
                drawRoundRect(outline, origin + Offset(inset, inset), Size(side - border.width, side - border.width),
                    CornerRadius(corner - inset), style = border)
            }
        }
        if (!highlight) {
            drawContent()
            return@onDrawWithContent
        }
        drawLiquid(colors.primary, BlendMode.SrcOver)
        // Tint only the part of each icon actually covered by the moving shape.
        drawContext.canvas.withSaveLayer(bounds, layer) {
            drawContent()
            drawLiquid(colors.onPrimary, BlendMode.SrcAtop)
        }
    }
}

private class SectionDrop(val x: Float, val radius: Float)

// The 45-degree tangent moves with the corner radius during the transition.
private fun Path.liquidBridge(left: SectionDrop, right: SectionDrop, y: Float, tangent: Float) {
    val start = left.radius * tangent
    val end = right.radius * tangent
    val x1 = left.x + start
    val x2 = right.x - end
    val neck = minOf(left.radius, right.radius) * 0.32f
    val mid = (x1 + x2) * 0.5f
    val reach = (x2 - x1) * 0.35f
    val c1 = minOf(start - neck, reach)
    val c2 = minOf(end - neck, reach)
    rewind()
    moveTo(x1, y - start)
    cubicTo(x1 + c1, y - start + c1, mid - reach * 0.5f, y - neck, mid, y - neck)
    cubicTo(mid + reach * 0.5f, y - neck, x2 - c2, y - end + c2, x2, y - end)
    lineTo(x2, y + end)
    cubicTo(x2 - c2, y + end - c2, mid + reach * 0.5f, y + neck, mid, y + neck)
    cubicTo(mid - reach * 0.5f, y + neck, x1 + c1, y + start - c1, x1, y + start)
    close()
}
