package me.yummydroid.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.widget.ProgressBar
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import me.yummydroid.app.ui.theme.YummyColors

// MediaRouter requires a ProgressBar in its XML chooser.
internal class LoadingIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ProgressBar(context, attrs, 0, android.R.style.Widget_Material_ProgressBar) {
    init {
        isIndeterminate = true
        indeterminateTintList = ColorStateList.valueOf(YummyColors.focus.toArgb())
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val config = resources.configuration
        val diameter = loadingIndicatorDiameter(DpSize(config.screenWidthDp.dp, config.screenHeightDp.dp))
        val pixels = (diameter.value * resources.displayMetrics.density).roundToInt()
        setMeasuredDimension(resolveSize(pixels, widthMeasureSpec), resolveSize(pixels, heightMeasureSpec))
    }
}
