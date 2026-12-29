package me.yummydroid.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.skiaCanvas
import com.sun.jna.Memory
import com.sun.jna.Pointer
import me.yummydroid.app.player.VideoEngine
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Pixmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import kotlin.math.roundToInt

@Composable
internal fun WindowsVlcSurface(engine: VideoEngine, modifier: Modifier) {
    Canvas(modifier) {
        drawRect(Color.Black)
        (engine as? WindowsVlcEngine)?.frames?.draw(drawContext.canvas.skiaCanvas, size.width, size.height)
    }
}

/** Each negotiated output owns one aligned RV32 plane. Only a completed Skia snapshot reaches Compose. */
internal class WindowsVlcFrames : AutoCloseable {
    val videoAspect = kotlinx.coroutines.CompletableDeferred<Double>()
    private val outputs = mutableMapOf<Long, WindowsVlcPlane>()
    private val revision = mutableLongStateOf(0L)
    private var frame: Image? = null
    @Volatile var failed = false
        private set
    @Volatile var displayed = false
        private set

    val format = WindowsVlcApi.Format { opaque, chroma, width, height, pitches, lines ->
        runCatching {
            val w = width.getInt(0)
            val h = height.getInt(0)
            require(w > 0 && h > 0)
            val scale = maxOf(1.0, maxOf(w, h) / 3840.0, minOf(w, h) / 2160.0)
            val plane = WindowsVlcPlane((w / scale).roundToInt().coerceAtLeast(1), (h / scale).roundToInt().coerceAtLeast(1))
            chroma.write(0, "RV32".encodeToByteArray(), 0, 4)
            width.setInt(0, plane.width)
            height.setInt(0, plane.height)
            pitches.setInt(0, plane.pitch)
            lines.setInt(0, plane.lines)
            // VLC may renegotiate during a stream. The opaque address pairs each lock with its own cleanup.
            synchronized(outputs) { outputs[Pointer.nativeValue(plane.pixels)] = plane }
            opaque.setPointer(0, plane.pixels)
            1
        }.getOrElse {
            failed = true
            0
        }
    }

    val lock = WindowsVlcApi.Lock { opaque, planes ->
        planes.setPointer(0, opaque)
        opaque
    }

    val display = WindowsVlcApi.Display { opaque, _ ->
        runCatching {
            val next = synchronized(outputs) { outputs[Pointer.nativeValue(opaque)]?.snapshot() }
            if (next != null) synchronized(this) {
                frame?.close()
                frame = next
                if (!videoAspect.isCompleted) videoAspect.complete(next.width.toDouble() / next.height)
                displayed = true
                revision.longValue++
            }
        }.onFailure { failed = true }
    }

    val cleanup = WindowsVlcApi.Cleanup { opaque ->
        synchronized(outputs) { outputs.remove(Pointer.nativeValue(opaque))?.close() }
    }

    @Synchronized
    fun draw(canvas: org.jetbrains.skia.Canvas, width: Float, height: Float) {
        revision.longValue // Invalidate only the draw pass, even when frames arrive faster than the UI.
        val current = frame ?: return
        val scale = minOf(width / current.width, height / current.height)
        if (scale <= 0f) return
        val w = current.width * scale
        val h = current.height * scale
        val target = Rect.makeXYWH((width - w) / 2f, (height - h) / 2f, w, h)
        val source = Rect.makeWH(current.width.toFloat(), current.height.toFloat())
        canvas.drawImageRect(current, source, target, SamplingMode.LINEAR, null, true)
    }

    // Only after libvlc_media_player_release, once no decoder thread can write to a plane.
    override fun close() {
        synchronized(outputs) {
            outputs.values.forEach { it.close() }
            outputs.clear()
        }
        synchronized(this) {
            frame?.close()
            frame = null
            displayed = false
            failed = false
            revision.longValue++
        }
    }
}

private class WindowsVlcPlane(val width: Int, val height: Int) : AutoCloseable {
    val pitch = (width * 4 + 31) and -32
    val lines = (height + 31) and -32
    private val allocation = Memory(pitch.toLong() * lines + 31)
    val pixels: Pointer = allocation.align(32)
    private val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)

    // Skia can retain images beyond drawImageRect. Copy once in native memory before VLC reuses its plane.
    fun snapshot(): Image = Data.makeUninitialized(width * height * 4).use { data ->
        Pixmap.make(info, Pointer.nativeValue(pixels), pitch).use {
            check(it.readPixels(info, data.writableData(), width * 4))
        }
        Image.makeRaster(info, data, width * 4)
    }

    override fun close() = allocation.close()
}
