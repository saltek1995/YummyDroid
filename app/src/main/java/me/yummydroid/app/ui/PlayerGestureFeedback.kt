package me.yummydroid.app.ui

import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.appcompat.widget.AppCompatTextView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.media3.ui.R as Media3R
import kotlin.math.abs
import me.yummydroid.app.R
import me.yummydroid.app.formatPlaybackTime

internal const val GESTURE_FEEDBACK_MS = 750L

@OptIn(UnstableApi::class)
internal class PlayerGestureFeedback(private val view: PlayerView) {
    private val dismiss = Runnable { hide() }
    private var label: GestureLabel? = null

    fun speed(value: Float) {
        show(value.toString().removeSuffix(".0") + "×", fraction = null)
    }

    fun position(startMs: Long, targetMs: Long, durationMs: Long?, edgeTap: Boolean = false) {
        val deltaMs = targetMs - startMs
        val amount = if (edgeTap) {
            view.context.getString(R.string.player_seek_seconds, abs(deltaMs) / 1_000L)
        } else formatPlaybackTime(abs(deltaMs))
        val change = (if (deltaMs < 0L) "−" else "+") + amount
        val fraction = durationMs?.takeIf { it > 0L }?.let { targetMs.toFloat() / it } ?: 0.5f
        show("${formatPlaybackTime(targetMs)} ($change)", fraction.coerceIn(0f, 1f))
    }

    private fun show(value: String, fraction: Float?) {
        view.removeCallbacks(dismiss)
        val overlay = label ?: view.findViewById<GestureLabel>(R.id.yummy_player_gesture_feedback)
            ?: GestureLabel(view).also {
                view.addView(it, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START))
            }
        label = overlay
        overlay.update(value, fraction)
    }

    fun dismissSoon() {
        view.removeCallbacks(dismiss)
        view.postDelayed(dismiss, GESTURE_FEEDBACK_MS)
    }

    fun hide() {
        view.removeCallbacks(dismiss)
        label?.visibility = View.GONE
    }

    private class GestureLabel(private val playerView: PlayerView) : AppCompatTextView(playerView.context) {
        private val bar = playerView.findViewById<View>(Media3R.id.exo_progress)
        private val header = playerView.findViewById<View>(R.id.yummy_player_top_bar)
        private val viewport = playerView.findViewById<PlayerControlsViewport>(R.id.yummy_player_controls_viewport)
        private val rect = Rect()
        private val density = resources.displayMetrics.density
        private var fraction: Float? = null

        init {
            id = R.id.yummy_player_gesture_feedback
            includeFontPadding = false
            isSingleLine = true
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            textSize = 16f
            setTextColor(PLAYER_CONTROL_CONTENT_COLOR)
            setShadowLayer(4 * density, 0f, density, Color.BLACK)
            bar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        }

        fun update(value: String, position: Float?) {
            fraction = position
            if (text != value) {
                text = value
                contentDescription = value
            }
            visibility = VISIBLE
            place()
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            place()
        }

        private fun place() {
            if (visibility != VISIBLE || width == 0) return
            val progress = fraction
            val center: Float
            val top: Float
            if (progress == null) {
                center = (playerView.width + viewport.paddingLeft - viewport.paddingRight) / 2f
                top = viewport.paddingTop + if (header.isShown && playerView.hasVisiblePlayerControls()) {
                    header.height + 6 * density
                } else maxOf(20 * density, (viewport.popupInsets.top - viewport.paddingTop).toFloat())
            } else {
                rect.set(0, 0, bar.width, bar.height)
                playerView.offsetDescendantRectToMyCoords(bar, rect)
                // DefaultTimeBar reserves half the largest thumb at both ends.
                val inset = resources.getDimensionPixelSize(R.dimen.yummy_player_drag_thumb) / 2f
                val track = (rect.width() - bar.paddingLeft - bar.paddingRight - 2 * inset).coerceAtLeast(0f)
                center = rect.left + bar.paddingLeft + inset + track * progress
                top = rect.exactCenterY() - height - 14 * density
            }
            val margin = 8 * density
            val left = viewport.paddingLeft + margin
            val right = playerView.width - viewport.paddingRight - width - margin
            x = (center - width / 2f).coerceIn(left, right.coerceAtLeast(left))
            val bottom = playerView.height - viewport.paddingBottom - height
            y = top.coerceIn(viewport.paddingTop.toFloat(), bottom.coerceAtLeast(viewport.paddingTop).toFloat())
        }
    }
}
