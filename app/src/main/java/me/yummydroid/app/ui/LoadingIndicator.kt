package me.yummydroid.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.widget.ProgressBar
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import me.yummydroid.app.ui.theme.YummyColors

// Use the short edge so rotation preserves the diameter. Leave room inside a 48 dp action.
internal fun loadingIndicatorDiameter(window: DpSize): Dp =
    (minOf(window.width, window.height) * 0.07f).coerceIn(22.dp, 40.dp)

@Composable
internal fun LoadingIndicator(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    val diameter = loadingIndicatorDiameter(currentWindowSizeDp())
    AndroidView(
        factory = { context ->
            LoadingIndicatorView(context).apply {
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        },
        modifier = modifier.size(diameter).progressSemantics(),
        update = { it.setIndicatorColor(color) },
    )
}

// MediaRouter requires a ProgressBar in its XML chooser. Use the same animated
// drawable in Compose so Cast and playback have identical strokes and motion.
internal class LoadingIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ProgressBar(context, attrs, 0, android.R.style.Widget_Material_ProgressBar) {
    init {
        isIndeterminate = true
        setIndicatorColor(YummyColors.focus)
    }

    fun setIndicatorColor(color: Color) {
        val tint = color.toArgb()
        if (indeterminateTintList?.defaultColor != tint) indeterminateTintList = ColorStateList.valueOf(tint)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // The XML chooser uses wrap_content. Compose supplies the exact window-based size.
        val config = resources.configuration
        val diameter = loadingIndicatorDiameter(DpSize(config.screenWidthDp.dp, config.screenHeightDp.dp))
        val pixels = (diameter.value * resources.displayMetrics.density).roundToInt()
        setMeasuredDimension(resolveSize(pixels, widthMeasureSpec), resolveSize(pixels, heightMeasureSpec))
    }
}
