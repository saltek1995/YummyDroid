package me.yummydroid.app.ui

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.media3.ui.R as Media3R
import kotlin.math.roundToInt
import me.yummydroid.app.R

/** Edge panels and transport keep their dp sizes regardless of the window's aspect ratio. */
internal class PlayerControlsViewport @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Keep the floating Watch slot stable when the ordinary panels are hidden.
        for (id in intArrayOf(R.id.yummy_player_top_bar, Media3R.id.exo_bottom_bar)) {
            findViewById<View>(id)?.takeIf { it.isGone }?.let {
                measureChild(it, widthMeasureSpec, heightMeasureSpec)
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val prompt = findViewById<View>(R.id.yummy_skip_controls)
        if (prompt.isGone) return
        val header = findViewById<View>(R.id.yummy_player_top_bar).measuredHeight
        val footer = findViewById<View>(Media3R.id.exo_bottom_bar).measuredHeight
        val y = (height - footer - dp(8) - prompt.measuredHeight)
            .coerceAtLeast(if (isFloating()) 0 else header)
        prompt.layout(prompt.left, y, prompt.right, y + prompt.measuredHeight)
    }

    private fun isFloating() = findViewById<View>(Media3R.id.exo_bottom_bar).isGone
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}

/** A single row anchored on Play/Pause, with secondary actions at the end. */
internal class PlayerBottomControlsLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private val transport by lazy { findViewById<View>(R.id.yummy_player_episode_controls) }
    private val more by lazy { findViewById<View>(R.id.yummy_player_more) }
    private val actions by lazy { playerActionIds.map { findViewById<View>(it) } }
    private val playSlot by lazy { findViewById<View>(R.id.yummy_play_pause_container) }
    private val previous by lazy { findViewById<View>(R.id.yummy_episode_previous) }
    private val next by lazy { findViewById<View>(R.id.yummy_episode_next) }
    private var inline = emptyList<View>()
    private var endInset = 0
    private var overflow = emptyList<View>()
    private var popup: PopupMenu? = null
    private var gap = 0
    private var transportLeft = 0

    override fun onFinishInflate() {
        super.onFinishInflate()
        more.setOnClickListener { showOverflow() }
    }

    private fun overflowRows() = overflow.filter { it.isClickable || it.id == R.id.yummy_player_subtitles }

    private fun showOverflow(previousId: Int? = null) {
        popup?.dispose()
        val rows = overflowRows()
        if (rows.isEmpty()) {
            popup = null
            transport.requestFocus()
            return
        }
        popup = PopupMenu(context, more).apply {
            rows.forEachIndexed { index, action ->
                menu.add(0, action.id, index, action.contentDescription ?: "")
            }
            setOnMenuItemClickListener { item ->
                val action = overflow.firstOrNull { it.id == item.itemId }
                if (action?.isEnabled == true && action.isVisible && action.isClickable) action.performClick()
                true
            }
            show(rows.indexOfFirst { it.id == previousId }.takeIf { it >= 0 })
        }
    }

    private val refreshOverflow = Runnable {
        val current = popup?.takeIf { it.isShowing } ?: return@Runnable
        val entries = current.menu.items
        val rows = overflowRows()
        if (entries.size != rows.size || entries.indices.any { index ->
                entries[index].itemId != rows[index].id || entries[index].title != (rows[index].contentDescription ?: "")
            }) {
            val previousId = current.highlightedIndex?.let { entries.getOrNull(it)?.itemId }
            showOverflow(previousId)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(refreshOverflow)
        popup?.dispose()
        popup = null
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val available = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        measureChild(more, free, free)
        val size = more.measuredWidth
        // At 240dp keep five 48dp slots: three for transport and one clear slot on either side.
        val spacing = ((width - 5 * size) / 2).coerceIn(0, dp(4))
        val margins = playSlot.layoutParams as LinearLayout.LayoutParams
        // Reserve the missing episode's slot so Play/Pause never shifts between episodes.
        val before = spacing + if (previous.isGone) previous.layoutParams.width else 0
        val after = spacing + if (next.isGone) next.layoutParams.width else 0
        if (margins.leftMargin != before || margins.rightMargin != after) {
            margins.setMargins(before, 0, after, 0)
            transport.forceLayout()
        }
        measureChild(transport, free, free)
        val groupWidth = if (transport.isGone) 0 else transport.measuredWidth
        val side = (width - groupWidth) / 2
        endInset = (side - size).coerceIn(0, paddingRight)
        transportLeft = side
        val right = if (groupWidth == 0) available else (side - endInset - dp(8)).coerceAtLeast(0)
        val buttons = actions.filter { it.isVisible && (it.isEnabled || it.id == R.id.yummy_player_subtitles) }
        gap = if (buttons.size * size <= right && buttons.size * (size + dp(4)) - dp(4) > right) 0 else dp(4)
        val slots = ((right + gap) / (size + gap)).coerceAtLeast(1)
        val capacity = if (width < dp(480)) 1 else slots
        overflow = if (buttons.size > capacity) buttons.drop(capacity - 1) else emptyList()
        more.visibility = if (overflow.isEmpty()) GONE else VISIBLE
        inline = if (overflow.isEmpty()) buttons else buttons.take(capacity - 1) + more
        inline.forEach { measureChild(it, free, free) }
        if (groupWidth > 0 && side < size && inline.size == 1) {
            val action = inline.single()
            action.measure(
                MeasureSpec.makeMeasureSpec(side.coerceAtLeast(0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(action.measuredHeight, MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(width, resolveSize(dp(52), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (transport.visibility != GONE) {
            val y = (height - transport.measuredHeight) / 2
            transport.layout(transportLeft, y, transportLeft + transport.measuredWidth, y + transport.measuredHeight)
        }
        for (action in actions) {
            if (action !in inline) {
                if (action.hasFocus() && more.isVisible) more.requestFocus()
                action.layout(0, 0, 0, 0)
            }
        }
        if (popup?.isShowing == true) {
            removeCallbacks(refreshOverflow)
            post(refreshOverflow)
        }
        var x = width - endInset
        for (action in inline.asReversed()) {
            val y = (height - action.measuredHeight) / 2
            action.layout(x - action.measuredWidth, y, x, y + action.measuredHeight)
            x -= action.measuredWidth + gap
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}

/** Floating actions wrap into a column only when their natural widths cannot fit. */
internal class PlayerSkipControlsLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val skip = findViewById<View>(R.id.yummy_skip_skip)
        val watch = findViewById<View>(R.id.yummy_skip_watch)
        val showWatch = watch.visibility != GONE
        val gap = (8 * resources.displayMetrics.density).roundToInt()
        val unconstrainedWidth = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        measureChild(skip, unconstrainedWidth, heightMeasureSpec)
        if (showWatch) measureChild(watch, unconstrainedWidth, heightMeasureSpec)
        val naturalWidth = paddingLeft + paddingRight + skip.measuredWidth +
            if (showWatch) gap + watch.measuredWidth else 0
        val stack = showWatch && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            naturalWidth > MeasureSpec.getSize(widthMeasureSpec)
        orientation = if (stack) VERTICAL else HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        (skip.layoutParams as LayoutParams).apply {
            marginEnd = if (showWatch && !stack) gap else 0
            bottomMargin = if (stack) gap else 0
            resolveLayoutDirection(layoutDirection)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
