package me.yummydroid.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AdapterView
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.drawable.toDrawable
import java.util.WeakHashMap
import kotlin.math.ceil
import me.yummydroid.app.player.PlayerChoices
import me.yummydroid.app.R
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.episodeCoverage
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.matchingVoiceTitle

// PlayerPopupMenuView
private val PLAYER_POPUP_SELECTED_COLOR: Int = 0x33FFBD78
private const val PLAYER_POPUP_LABEL_TEXT_SIZE_SP = 15f
private const val PLAYER_POPUP_LAYOUT_CACHE_SIZE = 16
private const val PLAYER_POPUP_LABEL_WIDTH_CACHE_SIZE = 256
private const val PLAYER_POPUP_MEASURED_LABEL_LIMIT = 24

private data class PlayerPopupLayout(
    val rowHeight: Int,
    val margin: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val width: Int,
    val height: Int,
)

private data class PlayerPopupLayoutCacheKey(
    val labels: List<String>,
    val densityDpi: Int,
    val textScaleBits: Int,
    val screenWidth: Int,
    val screenHeight: Int,
)

private class PlayerPopupLayoutCache :
    LinkedHashMap<PlayerPopupLayoutCacheKey, PlayerPopupLayout>(
        PLAYER_POPUP_LAYOUT_CACHE_SIZE,
        0.75f,
        true,
    ) {
    override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<PlayerPopupLayoutCacheKey, PlayerPopupLayout>?,
    ): Boolean = size > PLAYER_POPUP_LAYOUT_CACHE_SIZE
}

private data class PlayerPopupLabelWidthKey(
    val label: String,
    val textSizePxBits: Int,
)

private class PlayerPopupLabelWidthCache :
    LinkedHashMap<PlayerPopupLabelWidthKey, Int>(
        PLAYER_POPUP_LABEL_WIDTH_CACHE_SIZE,
        0.75f,
        true,
    ) {
    override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<PlayerPopupLabelWidthKey, Int>?,
    ): Boolean = size > PLAYER_POPUP_LABEL_WIDTH_CACHE_SIZE
}

private val PlayerPopupLayoutCaches = WeakHashMap<Context, PlayerPopupLayoutCache>()
private val PlayerPopupLabelWidths = PlayerPopupLabelWidthCache()

internal class CastSelectionMenu(
    private val context: Context,
    private val anchor: View,
) {
    val menu = PlayerPopupMenu()
    private var itemClickListener: ((PlayerPopupMenuItem) -> Boolean)? = null
    fun setOnMenuItemClickListener(listener: (PlayerPopupMenuItem) -> Boolean) {
        itemClickListener = listener
    }

    // The Cast remote lives in a separate Android system dialog.
    fun showInDialog(onDismiss: (PopupWindow) -> Unit): PopupWindow {
        val items = menu.items
        val layout = context.playerPopupLayout(items, context.playerPopupLayoutCacheKey(items))
        val adapter = PlayerPopupMenuAdapter(items, layout.rowHeight)
        val list = createListView(adapter).apply {
            isFocusable = true
            setSelection(adapter.selectedIndex)
        }
        val minHeight = layout.rowHeight + list.paddingTop + list.paddingBottom
        val bounds = popupBounds(layout, minHeight)
        return PopupWindow(list, bounds.width, bounds.height, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(android.graphics.Color.TRANSPARENT.toDrawable())
            // Bounds are physical pixels from the left edge, including in RTL layouts.
            val edge = if (anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL) Gravity.END else Gravity.START
            showAtLocation(anchor, Gravity.getAbsoluteGravity(Gravity.TOP or edge, anchor.layoutDirection), bounds.left, bounds.top)
            val observer = anchor.viewTreeObserver
            val reposition = ViewTreeObserver.OnGlobalLayoutListener {
                if (!anchor.isShown) {
                    dismiss()
                } else {
                    val next = popupBounds(layout, minHeight)
                    update(next.left, next.top, next.width, next.height)
                }
            }
            observer.addOnGlobalLayoutListener(reposition)
            setOnDismissListener {
                if (observer.isAlive) observer.removeOnGlobalLayoutListener(reposition)
                onDismiss(this)
            }
        }
    }

    private fun popupBounds(layout: PlayerPopupLayout, minHeight: Int): IntRect {
        val frame = Rect()
        anchor.getWindowVisibleDisplayFrame(frame)
        if (frame.isEmpty) frame.set(0, 0, layout.screenWidth, layout.screenHeight)
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val button = IntRect(
            IntOffset(location[0] - frame.left, location[1] - frame.top),
            IntSize(anchor.width, anchor.height),
        )
        val bounds = castPopupBounds(
            button, IntSize(frame.width(), frame.height()), IntSize(layout.width, layout.height),
            minHeight, context.playerMenuDp(6),
        )
        // The visible frame is in screen coordinates. PopupWindow uses the floating dialog's origin.
        anchor.getLocationInWindow(location)
        return bounds.translate(IntOffset(location[0] - button.left, location[1] - button.top))
    }

    private fun createRow(rowHeight: Int): FrameLayout {
        val marker = context.createPlayerPopupMarker(checked = false)
        val label = context.createPlayerPopupLabel()
        return FrameLayout(context).apply {
            minimumHeight = rowHeight
            clipToPadding = false
            background = context.playerMenuRowBackground()
            setPadding(context.playerMenuDp(12), 0, context.playerMenuDp(12), 0)
            layoutParams = AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, rowHeight)
            tag = PlayerPopupRowViews(marker, label)
            addView(marker)
            addView(label)
        }
    }

    private fun FrameLayout.bindRow(item: PlayerPopupMenuItem, active: Boolean) {
        val views = tag as? PlayerPopupRowViews ?: return
        val highlighted = active || item.isChecked
        isActivated = active
        isSelected = item.isChecked
        if (contentDescription != item.title) contentDescription = item.title
        views.marker.alpha = if (item.isChecked) 1f else 0f
        views.label.apply {
            if (text != item.title) text = item.title
            val font = if (highlighted) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            if (typeface != font) typeface = font
        }
    }

    private fun createListView(adapter: PlayerPopupMenuAdapter): ListView {
        return ListView(context).apply {
            adapter.list = this
            this.adapter = adapter
            divider = null
            selector = android.graphics.Color.TRANSPARENT.toDrawable()
            cacheColorHint = android.graphics.Color.TRANSPARENT
            isFocusable = false
            isFocusableInTouchMode = false
            itemsCanFocus = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            // The adapter highlights focus separately from the active Cast option.
            // ListView's single-choice mode overwrites row activation during layout.
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            scrollBarSize = context.playerMenuDp(4)
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
            background = context.playerMenuPanelBackground()
            setPadding(context.playerMenuDp(8), context.playerMenuDp(6), context.playerMenuDp(8), context.playerMenuDp(6))
            clipToOutline = true
            clipToPadding = true
            onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
                val item = adapter.itemAt(position) ?: return@OnItemClickListener
                itemClickListener?.invoke(item)
            }
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    adapter.selectedIndex = position
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
    }

    private inner class PlayerPopupMenuAdapter(
        private val items: List<PlayerPopupMenuItem>,
        private val rowHeight: Int,
    ) : BaseAdapter() {
        lateinit var list: ListView

        var selectedIndex: Int = playerPopupInitialSelectionIndex(
            itemCount = items.size,
            checkedIndex = items.indexOfFirst { item -> item.isChecked },
        )
            set(value) {
                if (field == value) return
                val previous = field
                field = value
                refreshVisibleRow(previous)
                refreshVisibleRow(value)
            }

        override fun getCount(): Int = items.size

        override fun getItem(position: Int): PlayerPopupMenuItem = items[position]

        override fun getItemId(position: Int): Long = getItem(position).itemId.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val row = convertView as? FrameLayout ?: createRow(rowHeight)
            row.bindRow(getItem(position), active = position == selectedIndex)
            return row
        }

        fun itemAt(position: Int): PlayerPopupMenuItem? = items.getOrNull(position)

        private fun refreshVisibleRow(position: Int) {
            if (position !in items.indices) return
            val row = list.getChildAt(position - list.firstVisiblePosition) as? FrameLayout ?: return
            row.bindRow(getItem(position), active = position == selectedIndex)
        }

    }

    private data class PlayerPopupRowViews(
        val marker: View,
        val label: TextView,
    )
}

internal fun castPopupBounds(
    button: IntRect, viewport: IntSize, content: IntSize, minHeight: Int, gap: Int,
): IntRect {
    val available = (button.top - 2 * gap).coerceAtLeast(minHeight)
    val size = IntSize(minOf(content.width, viewport.width), minOf(content.height, available, viewport.height))
    val origin = AboveButtonPosition(button, gap).calculatePosition(button, viewport, LayoutDirection.Ltr, size)
    return IntRect(origin, size)
}

private fun Context.playerPopupLayout(
    items: List<PlayerPopupMenuItem>,
    cacheKey: PlayerPopupLayoutCacheKey,
): PlayerPopupLayout {
    synchronized(PlayerPopupLayoutCaches) {
        PlayerPopupLayoutCaches[this]?.get(cacheKey)
    }?.let { return it }
    val layout = computePlayerPopupLayout(items, cacheKey)
    synchronized(PlayerPopupLayoutCaches) {
        val cache = PlayerPopupLayoutCaches.getOrPut(this) { PlayerPopupLayoutCache() }
        cache[cacheKey] = layout
    }
    return layout
}

private fun Context.playerPopupLayoutCacheKey(
    items: List<PlayerPopupMenuItem>,
): PlayerPopupLayoutCacheKey {
    val metrics = resources.displayMetrics
    return PlayerPopupLayoutCacheKey(
        labels = items.map { item -> item.title.toString() },
        densityDpi = metrics.densityDpi,
        textScaleBits = resources.playerPopupTextScale().toRawBits(),
        screenWidth = metrics.widthPixels,
        screenHeight = metrics.heightPixels,
    )
}

private fun Context.computePlayerPopupLayout(
    items: List<PlayerPopupMenuItem>,
    cacheKey: PlayerPopupLayoutCacheKey,
): PlayerPopupLayout {
    val rowHeight = playerMenuDp(48)
    val verticalPadding = playerMenuDp(10)
    val margin = playerMenuDp(14)
    val screenWidth = cacheKey.screenWidth
    val screenHeight = cacheKey.screenHeight
    val maxWidth = (screenWidth - margin * 2).coerceAtLeast(playerMenuDp(120))
    val width = playerMenuContentWidth(items).coerceAtMost(maxWidth)
    val maxHeight = (screenHeight * 0.62f).toInt().coerceAtLeast(rowHeight + verticalPadding * 2)
    val height = (items.size * rowHeight + verticalPadding * 2).coerceAtMost(maxHeight)
    return PlayerPopupLayout(rowHeight, margin, screenWidth, screenHeight, width, height)
}

private fun Context.createPlayerPopupMarker(checked: Boolean): View {
    return View(this).apply {
        alpha = if (checked) 1f else 0f
        isDuplicateParentStateEnabled = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = playerMenuDp(2).toFloat()
            setColor(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf(android.R.attr.state_focused),
                    intArrayOf(android.R.attr.state_activated), intArrayOf()),
                intArrayOf(PLAYER_ACCENT_CONTENT_COLOR, PLAYER_ACCENT_CONTENT_COLOR,
                    PLAYER_ACCENT_CONTENT_COLOR, PLAYER_ACCENT_COLOR),
            ))
        }
        layoutParams = FrameLayout.LayoutParams(playerMenuDp(3), playerMenuDp(24), Gravity.START or Gravity.CENTER_VERTICAL).apply {
            marginStart = -playerMenuDp(8)
        }
    }
}

private fun Context.createPlayerPopupLabel(): TextView {
    return TextView(this).apply {
        setTextColor(playerMenuTextColors())
        textSize = PLAYER_POPUP_LABEL_TEXT_SIZE_SP
        includeFontPadding = false
        isDuplicateParentStateEnabled = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
    }
}

internal fun playerPopupInitialSelectionIndex(itemCount: Int, checkedIndex: Int): Int {
    if (itemCount <= 0) return AdapterView.INVALID_POSITION
    return checkedIndex.takeIf { it in 0 until itemCount } ?: 0
}

internal class PlayerPopupMenu {
    private val mutableItems = mutableListOf<PlayerPopupMenuItem>()
    private var sortedItems: List<PlayerPopupMenuItem>? = null
    val items: List<PlayerPopupMenuItem>
        get() = sortedItems ?: mutableItems.sortedBy { item -> item.order }.also { sortedItems = it }

    fun add(groupId: Int, itemId: Int, order: Int, title: CharSequence): PlayerPopupMenuItem {
        return PlayerPopupMenuItem(
            groupId = groupId,
            itemId = itemId,
            order = order,
            title = title,
        ).also { item ->
            mutableItems += item
            sortedItems = null
        }
    }

    fun setGroupCheckable(groupId: Int, checkable: Boolean, exclusive: Boolean) {
        mutableItems
            .filter { item -> item.groupId == groupId }
            .forEach { item -> item.isCheckable = checkable }
    }
}

internal class PlayerPopupMenuItem(
    val groupId: Int,
    val itemId: Int,
    val order: Int,
    val title: CharSequence,
) {
    var isCheckable: Boolean = false
    var isChecked: Boolean = false
}

private fun Context.playerMenuDp(value: Int): Int {
    return (value * resources.displayMetrics.density).toInt()
}

private fun android.content.res.Resources.playerPopupTextScale(): Float {
    return displayMetrics.density * configuration.fontScale
}

private fun Context.playerMenuContentWidth(
    items: List<PlayerPopupMenuItem>,
): Int {
    val textSizePx = (PLAYER_POPUP_LABEL_TEXT_SIZE_SP * resources.playerPopupTextScale()).coerceAtLeast(1f)
    val probe = TextPaint().apply {
        textSize = textSizePx
        typeface = Typeface.DEFAULT_BOLD
    }
    val longestLabelWidth = playerPopupMeasuredLabels(items.map { item -> item.title.toString() })
        .maxOfOrNull { label -> cachedPlayerPopupLabelWidth(label, textSizePx, probe) }
        ?: 0
    val listHorizontalPadding = playerMenuDp(8) * 2
    val rowHorizontalPadding = playerMenuDp(12) * 2
    val scrollbarInset = playerMenuDp(4)
    return playerMenuContentWidthPx(
        longestLabelWidth = longestLabelWidth,
        listHorizontalPadding = listHorizontalPadding,
        rowHorizontalPadding = rowHorizontalPadding,
        scrollbarInset = scrollbarInset,
    )
}

internal fun playerPopupMeasuredLabels(
    labels: List<String>,
    limit: Int = PLAYER_POPUP_MEASURED_LABEL_LIMIT,
): List<String> {
    if (limit <= 0 || labels.isEmpty()) return emptyList()
    if (labels.size <= limit) return labels.distinct()
    val measuredLabels = LinkedHashSet<String>()
    val prefixLimit = (limit - 1).coerceAtLeast(0)
    labels.forEach { label ->
        if (measuredLabels.size >= prefixLimit) return@forEach
        measuredLabels += label
    }
    labels.maxByOrNull(String::length)?.let { longestLabel ->
        measuredLabels += longestLabel
    }
    return measuredLabels.take(limit)
}

private fun cachedPlayerPopupLabelWidth(
    label: String,
    textSizePx: Float,
    probe: TextPaint,
): Int {
    val key = PlayerPopupLabelWidthKey(label, textSizePx.toRawBits())
    synchronized(PlayerPopupLabelWidths) {
        PlayerPopupLabelWidths[key]
    }?.let { return it }
    val width = ceil(probe.measureText(label)).toInt()
    synchronized(PlayerPopupLabelWidths) {
        PlayerPopupLabelWidths[key] = width
    }
    return width
}

internal fun playerMenuContentWidthPx(
    longestLabelWidth: Int,
    listHorizontalPadding: Int,
    rowHorizontalPadding: Int,
    scrollbarInset: Int,
): Int = longestLabelWidth + listHorizontalPadding + rowHorizontalPadding + scrollbarInset

private fun Context.playerMenuPanelBackground(): GradientDrawable {
    return GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = playerMenuDp(18).toFloat()
        setColor(getColor(R.color.shelf_panel))
    }
}

private fun Context.playerMenuRowBackground(): StateListDrawable {
    return StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_pressed),
            GradientDrawable().apply {
                cornerRadius = resources.getDimension(R.dimen.yummy_action_corner_radius)
                setColor(PLAYER_ACCENT_COLOR)
            },
        )
        addState(
            intArrayOf(android.R.attr.state_focused),
            GradientDrawable().apply {
                cornerRadius = resources.getDimension(R.dimen.yummy_action_corner_radius)
                setColor(PLAYER_ACCENT_COLOR)
            },
        )
        addState(
            intArrayOf(android.R.attr.state_activated),
            GradientDrawable().apply {
                cornerRadius = resources.getDimension(R.dimen.yummy_action_corner_radius)
                setColor(PLAYER_ACCENT_COLOR)
            },
        )
        addState(
            intArrayOf(android.R.attr.state_selected),
            GradientDrawable().apply {
                cornerRadius = resources.getDimension(R.dimen.yummy_action_corner_radius)
                setColor(PLAYER_POPUP_SELECTED_COLOR)
            },
        )
        addState(
            intArrayOf(),
            GradientDrawable().apply {
                cornerRadius = resources.getDimension(R.dimen.yummy_action_corner_radius)
                setColor(android.graphics.Color.TRANSPARENT)
            },
        )
    }
}

private fun playerMenuTextColors(): ColorStateList {
    return PlayerMenuTextColors
}

private val PlayerMenuTextColors = ColorStateList(
    arrayOf(
        intArrayOf(android.R.attr.state_focused),
        intArrayOf(android.R.attr.state_activated),
        intArrayOf(android.R.attr.state_pressed),
        intArrayOf(android.R.attr.state_selected),
        intArrayOf(),
    ),
    intArrayOf(
        PLAYER_ACCENT_CONTENT_COLOR,
        PLAYER_ACCENT_CONTENT_COLOR,
        PLAYER_ACCENT_CONTENT_COLOR,
        PLAYER_ACCENT_COLOR,
        PLAYER_CONTROL_CONTENT_COLOR,
    ),
)

// Voice selection for platform receivers
internal data class PlayerVoiceSelectionOption(
    val key: String,
    val label: String,
    val groupKey: String,
    val replacement: VideoVariant?,
)

internal fun playerVoiceSelectionOptions(
    groups: Map<String, List<VideoVariant>>,
    currentVideo: VideoVariant,
    texts: PlayerControlTexts,
): List<PlayerVoiceSelectionOption> {
    val videos = groups.values.flatten()
    val titleEpisodeCount = videos.map { it.matchingEpisodeKey }.filter { it.isNotBlank() }.distinct().size
    return PlayerChoices(currentVideo, videos).voices.mapIndexed { index, voice ->
        val episodes = groups[voice.matchingVoiceKey].orEmpty().ifEmpty { listOf(voice) }
        val voiceTitle = voice.matchingVoiceTitle.ifBlank { "${texts.voice} ${index + 1}" }
        val downloaded = episodes.filter { it.isOfflineAvailable }.episodeCoverage()
        val suffix = if (downloaded.count > 0) downloaded.annotate(" • ${texts.downloaded}: ${downloaded.count}") else ""
        PlayerVoiceSelectionOption(
            key = voice.matchingVoiceKey,
            label = "$voiceTitle (${episodes.availableEpisodeLabel(titleEpisodeCount)})$suffix",
            groupKey = voice.groupKey,
            replacement = voice,
        )
    }
}
