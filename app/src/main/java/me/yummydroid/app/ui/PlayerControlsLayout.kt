package me.yummydroid.app.ui

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
    private var cutouts = emptyList<Rect>()
    private val cameras = WindowCutouts(this) { snapshot ->
        ViewCompat.getRootWindowInsets(this)?.let { applyInsets(it, snapshot) }
    }
    internal var popupInsets = Insets.NONE
        private set

    init {
        addOnAttachStateChangeListener(cameras)
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            applyInsets(insets, cameras.snapshot)
            insets
        }
    }

    private fun applyInsets(insets: WindowInsetsCompat, snapshot: CutoutSnapshot) {
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val fallback = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        val bounds = when {
            snapshot.precise -> snapshot.bounds.map { Rect(it.left, it.top, it.right, it.bottom) }
            snapshot.safe != Insets.NONE || snapshot.toolbarFallback > 0 -> emptyList()
            else -> insets.displayCutout?.boundingRects.orEmpty().filterNot { it.isEmpty }
        }
        if (bounds != cutouts) {
            cutouts = bounds.map { Rect(it) }
            requestLayout()
        }
        // Only menus need to avoid the entire edge. Video and controls keep their normal layout.
        val edge = if (snapshot.precise || snapshot.safe != Insets.NONE) snapshot.safe else fallback
        popupInsets = Insets.max(Insets.max(bars, edge), Insets.of(0, snapshot.toolbarFallback, 0, 0))
        val padding = if (cutouts.isEmpty()) popupInsets else bars
        setPadding(padding.left, padding.top, padding.right, padding.bottom)
    }

    private val header by lazy { findViewById<View>(R.id.yummy_player_top_bar) }
    private val footer by lazy { findViewById<View>(Media3R.id.exo_bottom_bar) }
    private val prompt by lazy { findViewById<View>(R.id.yummy_skip_controls) }
    private val title by lazy { findViewById<TextView>(R.id.yummy_player_title) }
    private val subtitle by lazy { findViewById<TextView>(R.id.yummy_player_subtitle) }
    private val timeline by lazy { findViewById<View>(R.id.yummy_player_timeline_row) }
    private val footerTop by lazy { footer.paddingTop }
    private val footerBottom by lazy { footer.paddingBottom }
    private val headerTop by lazy { header.paddingTop }
    private val headerStart by lazy { header.paddingLeft }
    private val headerEnd by lazy { header.paddingRight }
    private val back by lazy { findViewById<View>(R.id.yummy_player_back) }
    private val metadata by lazy { title.parent as View }
    private val transport by lazy { findViewById<View>(R.id.yummy_player_bottom_content) }
    private val timelineEdge by lazy { timeline.paddingLeft }
    private val transportEdge by lazy { transport.paddingRight }

    private fun applyRowInsets(width: Int, height: Int, headerInset: Int, footerInset: Int, bottomInset: Int) {
        val right = width - paddingRight
        val bottom = height - paddingBottom
        val top = paddingTop + headerInset
        val controlTop = bottom - bottomInset - dp(52)
        val timelineBottom = controlTop - (transport.layoutParams as MarginLayoutParams).topMargin
        val timelineTop = timelineBottom - resources.getDimensionPixelSize(R.dimen.yummy_player_progress_height)
        val backWidth = back.layoutParams.width
        val center = (paddingLeft + right) / 2
        val halfTransport = (3 * backWidth + 2 * dp(4)) / 2
        var start = headerStart
        var end = headerEnd
        var titleOffset = 0
        var backOffset = 0
        var timelineLeft = timelineEdge
        var timelineRight = timelineEdge
        var controlsRight = transportEdge
        var bottomSpace = bottomInset
        for (rect in cutouts) {
            if (rect.left >= right || rect.right <= paddingLeft) continue
            if (rect.bottom > top && rect.top < top + maxOf(backWidth, (title.lineHeight + subtitle.lineHeight) * 2)) {
                val coversBack = rect.left < paddingLeft + headerStart + backWidth && rect.right > paddingLeft + headerStart
                when {
                    coversBack && right - rect.right >= backWidth + dp(100) ->
                        start = maxOf(start, rect.right - paddingLeft + dp(4))
                    rect.left >= right - dp(80) -> end = maxOf(end, right - rect.left + dp(4))
                    rect.right > paddingLeft + headerStart -> {
                        titleOffset = maxOf(titleOffset, rect.bottom - top + dp(4))
                        if (coversBack) backOffset = titleOffset
                    }
                }
            }
            if (rect.bottom > controlTop && rect.top < bottom - bottomInset) {
                when {
                    rect.left >= center + halfTransport + backWidth + dp(4) ->
                        controlsRight = maxOf(controlsRight, right - rect.left + dp(4))
                    rect.right > center - halfTransport -> bottomSpace = maxOf(bottomSpace, bottom - rect.top + dp(4))
                }
            }
            if (rect.bottom > timelineTop && rect.top < timelineBottom) {
                if (rect.left <= paddingLeft) timelineLeft = maxOf(timelineLeft, rect.right - paddingLeft + dp(4))
                if (rect.right >= right) timelineRight = maxOf(timelineRight, right - rect.left + dp(4))
            }
        }
        header.setPaddingRelative(start, headerInset, end, headerInset)
        metadata.setPadding(0, titleOffset, 0, 0)
        val backParams = back.layoutParams as LinearLayout.LayoutParams
        if (backParams.topMargin != backOffset) {
            backParams.topMargin = backOffset
            header.forceLayout()
        }
        timeline.setPaddingRelative(timelineLeft, 0, timelineRight, 0)
        transport.setPadding(transport.paddingLeft, 0, controlsRight, 0)
        footer.setPaddingRelative(footer.paddingStart, footerInset, footer.paddingEnd, bottomSpace)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val short = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom < dp(272)
        val compact = short && (prompt.isVisible || timeline.isGone)
        val normalFooter = footerTop
        val normalBottom = footerBottom
        val normalHeader = headerTop
        val headerInset = if (compact) dp(2) else normalHeader
        val compactError = compact && timeline.isGone
        val footerInset = when {
            compactError -> 0
            compact -> dp(4)
            else -> normalFooter
        }
        val bottomInset = if (compactError) 0 else normalBottom
        applyRowInsets(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec), headerInset, footerInset, bottomInset)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Keep the floating Watch slot stable when the ordinary panels are hidden.
        if (footer.isGone) measureChild(footer, widthMeasureSpec, heightMeasureSpec)
        val safeHeight = measuredHeight - paddingTop - paddingBottom
        val reserved = when {
            timeline.isGone -> dp(104) // Error text and Retry
            prompt.isVisible -> prompt.measuredHeight + dp(8)
            else -> 0
        }
        val available = safeHeight - footer.measuredHeight - reserved - metadata.paddingTop
        val twoLines = (title.lineHeight + subtitle.lineHeight) * 2 + dp(18)
        val lines = if (reserved > 0 && available < twoLines) 1 else 2
        if (title.maxLines != lines || subtitle.maxLines != lines) {
            title.maxLines = lines
            subtitle.maxLines = lines
        }
        if (header.isGone || header.isLayoutRequested) measureChild(header, widthMeasureSpec, heightMeasureSpec)
        if (!isFloating() && prompt.isVisible) {
            val limit = safeHeight - footer.measuredHeight - prompt.measuredHeight
            if (header.measuredHeight > limit) {
                header.measure(
                    MeasureSpec.makeMeasureSpec(header.measuredWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(limit.coerceAtLeast(dp(48)), MeasureSpec.AT_MOST),
                )
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Moving the title below a central camera must not pull the Back button down with it.
        if (metadata.paddingTop > 0 && (back.layoutParams as LinearLayout.LayoutParams).topMargin == 0) {
            val y = maxOf(header.paddingTop, (header.height - metadata.paddingTop - back.height) / 2)
            back.offsetTopAndBottom(y - back.top)
        }
        if (prompt.isGone) return
        val y = (height - paddingBottom - footer.measuredHeight - dp(8) - prompt.measuredHeight)
            .coerceAtLeast(paddingTop + if (isFloating()) 0 else header.measuredHeight)
        var x = prompt.left
        for (rect in cutouts) {
            if (rect.intersects(x, y, x + prompt.measuredWidth, y + prompt.measuredHeight)) {
                x = (rect.left - dp(4) - prompt.measuredWidth).coerceAtLeast(paddingLeft)
            }
        }
        prompt.layout(x, y, x + prompt.measuredWidth, y + prompt.measuredHeight)
    }

    private fun isFloating() = footer.isGone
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
