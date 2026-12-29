package me.yummydroid.app.ui

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.journeyapps.barcodescanner.CameraPreview
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import me.yummydroid.app.hideAppSystemBars

/** CaptureActivity owns permissions, decoding, timeout, cancellation and result delivery. */
class PairingScannerActivity : CaptureActivity() {
    private lateinit var zoom: ScannerZoom
    private val slop by lazy { ViewConfiguration.get(this).scaledTouchSlop.toFloat() }
    private var span = 0f
    private var pinching = false
    private var restoredPercent = 100

    override fun onCreate(savedInstanceState: Bundle?) {
        restoredPercent = savedInstanceState?.getInt(ZOOM, 100) ?: 100
        super.onCreate(savedInstanceState)
    }

    override fun initializeContent(): DecoratedBarcodeView {
        val scanner = super.initializeContent()
        val margin = (16 * resources.displayMetrics.density).roundToInt()
        scanner.statusView.gravity = Gravity.CENTER
        scanner.statusView.setShadowLayer(resources.displayMetrics.density * 3f, 0f, 1f, Color.BLACK)
        ViewCompat.setOnApplyWindowInsetsListener(scanner.statusView) { prompt, insets ->
            val edges = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            prompt.setPadding(edges.left + margin, 0, edges.right + margin, edges.bottom + margin)
            insets
        }
        zoom = ScannerZoom(scanner, restoredPercent)
        scanner.barcodeView.addStateListener(zoom)
        return scanner
    }

    // ScaleGestureDetector ends a pinch at the system minimum span, even when both fingers
    // are still down. Track their separation down to touch slop so one pinch can reach 1x.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (event.pointerCount != 2 || (action != MotionEvent.ACTION_POINTER_DOWN && action != MotionEvent.ACTION_MOVE)) {
            span = 0f
            pinching = false
            return true
        }
        val next = hypot(event.getX(1) - event.x, event.getY(1) - event.y).coerceAtLeast(slop * 2)
        if (span == 0f || action == MotionEvent.ACTION_POINTER_DOWN) {
            span = next
            pinching = false
        } else if (pinching || abs(next - span) > slop) {
            pinching = true
            zoom.pinch(next / span)
            span = next
        }
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.hideAppSystemBars()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(ZOOM, zoom.percent)
        super.onSaveInstanceState(outState)
    }

    private companion object {
        const val ZOOM = "zoomPercent"
    }
}

@Suppress("DEPRECATION") // ZXing exposes camera1 parameters on its camera thread.
private class ScannerZoom(
    private val scanner: DecoratedBarcodeView,
    initialPercent: Int,
) : CameraPreview.StateListener {
    private var scale: QrZoomScale? = null
    private var generation = 0
    private var pending = false
    private var lastIndex = 0
    var percent = initialPercent
        private set

    override fun previewStarted() {
        clear()
        val session = generation
        scanner.changeCameraParameters { params ->
            val levels = try {
                if (params.isZoomSupported) QrZoomScale.create(params.zoomRatios, params.maxZoom, params.zoom) else null
            } catch (_: RuntimeException) {
                null // Missing vendor metadata should not prevent scanning.
            }
            if (levels != null) scanner.post {
                if (session != generation) return@post
                scale = levels
                lastIndex = levels.index
                pinch(percent.toFloat() / levels.percent)
            }
            params
        }
    }

    fun pinch(factor: Float) {
        val levels = scale ?: return
        levels.scale(factor)
        percent = levels.percent
        applyZoom(levels)
    }

    // Keep only the newest target while a camera update is queued.
    private fun applyZoom(levels: QrZoomScale) {
        val target = levels.index
        if (pending || target == lastIndex) return
        pending = true
        scanner.changeCameraParameters { params ->
            try {
                if (params.isZoomSupported && target <= params.maxZoom) params.zoom = target
            } finally {
                scanner.post {
                    if (scale !== levels) return@post
                    pending = false
                    lastIndex = target
                    applyZoom(levels)
                }
            }
            params
        }
    }

    private fun clear() {
        generation++
        pending = false
        scale = null
    }

    override fun previewStopped() = clear()
    override fun cameraError(error: Exception) = clear()
    override fun previewSized() = Unit
    override fun cameraClosed() = Unit // A previous camera can finish closing after a new preview starts.
}
