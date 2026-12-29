package me.yummydroid.app.ui

import android.graphics.Picture
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.roundToInt

// On a software Canvas a GraphicsLayer may replay its live draw callback instead
// of the previous display list. Preserve the actual commands of the old page.
internal fun softwareTabRecording(): TabRecording = object : TabRecording {
    private val picture = Picture()
    override val width: Int get() = picture.width

    override fun record(scope: ContentDrawScope): Boolean = with(scope) {
        val target = drawContext.canvas
        if (target.nativeCanvas.isHardwareAccelerated) return false
        drawContext.canvas = Canvas(picture.beginRecording(size.width.roundToInt(), size.height.roundToInt()))
        try {
            drawContent()
        } finally {
            drawContext.canvas = target
            picture.endRecording()
        }
        true
    }

    override fun draw(scope: DrawScope) = scope.drawContext.canvas.nativeCanvas.drawPicture(picture)
}
