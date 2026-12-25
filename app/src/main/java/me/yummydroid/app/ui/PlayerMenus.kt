package me.yummydroid.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import java.util.WeakHashMap
import kotlin.math.ceil
import me.yummydroid.app.InputAction
import me.yummydroid.app.R
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.episodeOrderValue
import me.yummydroid.app.data.isSameEpisodeAs
import me.yummydroid.app.data.matchingEpisodeKey
import me.yummydroid.app.data.matchingVoiceKey
import me.yummydroid.app.data.matchingVoiceTitle
import me.yummydroid.app.data.sourceProviderRank

// PlayerPopupMenus
internal fun <T> PopupMenu.addCheckableItems(
    groupId: Int,
    entries: List<T>,
    itemIdOffset: Int = 0,
    orderOffset: Int = itemIdOffset,
    title: (index: Int, entry: T) -> CharSequence,
    selected: (entry: T) -> Boolean,
) {
    entries.forEachIndexed { index, entry ->
        menu.add(groupId, index + itemIdOffset, index + orderOffset, title(index, entry)).apply {
            isCheckable = true
            isChecked = selected(entry)
        }
    }
    menu.setGroupCheckable(groupId, true, true)
}

internal fun View.rememberPlayerControlFocus(onRememberPlayerControlFocus: (Int) -> Unit) {
    if (!isInTouchMode && id != View.NO_ID) {
        onRememberPlayerControlFocus(id)
    }
}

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

internal data class PlayerPopupPlacement(
    val x: Int,
    val y: Int,
)

internal enum class PlayerPopupKeyAction {
    Click,
    Dismiss,
    Previous,
    Next,
    Ignore,
}

internal class PopupMenu(
    private val context: Context,
    private val anchor: View,
    private val prebuildRows: Boolean = true,
) {
    val menu = PlayerPopupMenu()
    private var itemClickListener: ((PlayerPopupMenuItem) -> Boolean)? = null
    private var preparedPopup: PreparedPlayerPopup? = null

    val isShowing: Boolean get() = preparedPopup?.overlay?.isShown == true
    val highlightedIndex: Int? get() = preparedPopup?.adapter?.selectedIndex

    fun setOnMenuItemClickListener(listener: (PlayerPopupMenuItem) -> Boolean) {
        itemClickListener = listener
    }

    fun updateCheckedItems(selected: (PlayerPopupMenuItem) -> Boolean) {
        var changed = false
        menu.items.forEach { item ->
            val checked = selected(item)
            if (item.isChecked != checked) {
                item.isChecked = checked
                changed = true
            }
        }
        if (changed) preparedPopup?.refreshSelection()
    }

    fun prepare() {
        val items = menu.items
        if (items.isEmpty()) return
        val playerView = anchor.rootView.findViewById<PlayerView>(R.id.yummy_player_view) ?: return
        val layoutKey = context.playerPopupLayoutCacheKey(items, playerView)
        if (preparedPopup?.layoutKey == layoutKey && preparedPopup?.overlay?.playerView === playerView) return
        val restoreOpenMenu = isShowing
        val restoreIndex = highlightedIndex
        dispose()
        val layout = context.playerPopupLayout(items, layoutKey)
        val adapter = PlayerPopupMenuAdapter(items, layout.rowHeight)
        val listView = createListView(adapter)
        val selectionController = createSelectionController(adapter, listView)
        val overlay = PlayerPopupOverlay(
            playerView = playerView,
            anchor = anchor,
            host = playerView.ensurePlayerPopupHost(),
            listView = listView,
            layout = layout,
            selectionController = selectionController,
            refreshLayout = ::prepare,
            placementProvider = { playerPopupViewPlacement(playerView, layout) },
        )
        preparedPopup = PreparedPlayerPopup(items, adapter, listView, overlay, layoutKey).also {
            if (prebuildRows) adapter.prebuildRows(layout.height)
            it.prepareSelection()
            overlay.attachAndPreparePlacement()
        }
        if (restoreOpenMenu) show(restoreIndex)
    }

    fun show(highlightedIndex: Int? = null) {
        prepare()
        val popup = preparedPopup ?: return
        popup.prepareSelection(highlightedIndex)
        val useDpadFocus = !anchor.isInTouchMode
        popup.overlay.show(useDpadFocus)
    }

    // The Cast remote is in a dialog without a PlayerView. Reuse the player's list and rows.
    fun showInDialog(): PopupWindow {
        val items = menu.items
        val layout = context.playerPopupLayout(items, context.playerPopupLayoutCacheKey(items, null))
        val adapter = PlayerPopupMenuAdapter(items, layout.rowHeight)
        val list = createListView(adapter).apply {
            isFocusable = true
            setSelection(adapter.selectedIndex)
        }
        return PopupWindow(list, layout.width, layout.height, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(android.graphics.Color.TRANSPARENT.toDrawable())
            showAsDropDown(anchor, (anchor.width - layout.width) / 2, 0)
        }
    }

    fun dispose() {
        preparedPopup?.overlay?.dispose()
        preparedPopup = null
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
            choiceMode = ListView.CHOICE_MODE_SINGLE
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            scrollBarSize = context.playerMenuDp(4)
            scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
            background = context.playerMenuPanelBackground()
            setPadding(context.playerMenuDp(8), context.playerMenuDp(6), context.playerMenuDp(8), context.playerMenuDp(6))
            clipToOutline = true
            clipToPadding = true
            onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
                val item = adapter.itemAt(position) ?: return@OnItemClickListener
                if (itemClickListener?.invoke(item) != false) {
                    preparedPopup?.overlay?.dismiss()
                }
            }
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    adapter.selectedIndex = position
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
    }

    private fun createSelectionController(
        adapter: PlayerPopupMenuAdapter,
        listView: ListView,
    ): PlayerPopupSelectionController {
        return object : PlayerPopupSelectionController {
            override fun focusSelection(): Boolean {
                val position = currentSelectionIndex(adapter, listView)
                if (position == AdapterView.INVALID_POSITION) return false
                adapter.selectedIndex = position
                listView.selectPlayerPopupItem(position)
                return true
            }

            override fun moveSelection(delta: Int): Boolean {
                return moveSelection(adapter, listView, delta)
            }

            override fun clickSelection(): Boolean {
                val position = currentSelectionIndex(adapter, listView)
                if (position == AdapterView.INVALID_POSITION) return false
                adapter.selectedIndex = position
                listView.selectPlayerPopupItem(position)
                val child = listView.getChildAt(position - listView.firstVisiblePosition)
                return listView.performItemClick(
                    child ?: listView,
                    position,
                    adapter.getItemId(position),
                )
            }
        }
    }

    private fun currentSelectionIndex(
        adapter: PlayerPopupMenuAdapter,
        listView: ListView,
    ): Int {
        val selectedPosition = listView.selectedItemPosition
        return when {
            adapter.selectedIndex in 0 until adapter.count -> adapter.selectedIndex
            selectedPosition in 0 until adapter.count -> selectedPosition
            else -> playerPopupInitialSelectionIndex(adapter.count, checkedIndex = AdapterView.INVALID_POSITION)
        }
    }

    private fun moveSelection(
        adapter: PlayerPopupMenuAdapter,
        listView: ListView,
        delta: Int,
    ): Boolean {
        val next = playerPopupMovedSelectionIndex(
            itemCount = adapter.count,
            selectedIndex = currentSelectionIndex(adapter, listView),
            delta = delta,
        )
        if (next == AdapterView.INVALID_POSITION) return false
        adapter.selectedIndex = next
        listView.selectPlayerPopupItem(next)
        return true
    }

    private fun playerPopupViewPlacement(
        playerView: PlayerView,
        layout: PlayerPopupLayout,
    ): PlayerPopupPlacement {
        val anchorLocation = IntArray(2)
        val playerLocation = IntArray(2)
        val source = anchor.popupSource()
        source.getLocationOnScreen(anchorLocation)
        playerView.getLocationOnScreen(playerLocation)
        val safe = playerView.controlsSafeBounds(layout.screenWidth, layout.screenHeight)
        playerLocation[0] += safe.left
        playerLocation[1] += safe.top
        val anchorBounds = IntRect(
            left = anchorLocation[0] - playerLocation[0],
            top = anchorLocation[1] - playerLocation[1],
            right = anchorLocation[0] - playerLocation[0] + source.width,
            bottom = anchorLocation[1] - playerLocation[1] + source.height,
        )
        val placement = playerPopupPlacement(
            playerSize = IntSize(safe.width, safe.height),
            anchorBounds = anchorBounds,
            popupSize = IntSize(layout.width, layout.height),
            margin = layout.margin,
            gap = context.playerMenuDp(10),
        )
        return PlayerPopupPlacement(placement.x + safe.left, placement.y + safe.top)
    }

    private inner class PlayerPopupMenuAdapter(
        private val items: List<PlayerPopupMenuItem>,
        private val rowHeight: Int,
    ) : BaseAdapter() {
        lateinit var list: ListView
        private val prepared = ArrayDeque<FrameLayout>()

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
            val row = convertView as? FrameLayout ?: prepared.removeFirstOrNull() ?: createRow(rowHeight)
            row.bindRow(getItem(position), active = position == selectedIndex)
            return row
        }

        fun itemAt(position: Int): PlayerPopupMenuItem? = items.getOrNull(position)

        fun prebuildRows(height: Int) {
            // Only prepare a viewport. ListView recycles these rows as the selection moves.
            repeat(minOf(items.size, height / rowHeight + 1)) { prepared.addLast(createRow(rowHeight)) }
        }

        private fun refreshVisibleRow(position: Int) {
            if (position !in items.indices) return
            val row = list.getChildAt(position - list.firstVisiblePosition) as? FrameLayout ?: return
            row.bindRow(getItem(position), active = position == selectedIndex)
        }

        fun refreshRows() {
            repeat(list.childCount) { refreshVisibleRow(list.firstVisiblePosition + it) }
        }
    }

    private inner class PreparedPlayerPopup(
        val items: List<PlayerPopupMenuItem>,
        val adapter: PlayerPopupMenuAdapter,
        val listView: ListView,
        val overlay: PlayerPopupOverlay,
        val layoutKey: PlayerPopupLayoutCacheKey,
    ) {
        fun prepareSelection(highlightedIndex: Int? = null) {
            val selectedIndex = playerPopupInitialSelectionIndex(
                itemCount = items.size,
                checkedIndex = highlightedIndex?.takeIf { it in items.indices }
                    ?: items.indexOfFirst { item -> item.isChecked },
            )
            if (selectedIndex == AdapterView.INVALID_POSITION) return
            adapter.selectedIndex = selectedIndex
            listView.setItemChecked(selectedIndex, true)
            listView.setSelection(selectedIndex)
        }

        fun refreshSelection() {
            val selectedIndex = playerPopupRefreshedSelectionIndex(
                itemCount = items.size,
                checkedIndex = items.indexOfFirst { item -> item.isChecked },
                selectedIndex = adapter.selectedIndex,
                showing = overlay.isShown,
            )
            adapter.selectedIndex = selectedIndex
            // A checked item can change independently of the D-pad highlight.
            adapter.refreshRows()
            if (selectedIndex != AdapterView.INVALID_POSITION) {
                listView.setItemChecked(selectedIndex, true)
                listView.setSelection(selectedIndex)
            }
        }
    }

    private data class PlayerPopupRowViews(
        val marker: View,
        val label: TextView,
    )
}

private interface PlayerPopupSelectionController {
    fun focusSelection(): Boolean
    fun moveSelection(delta: Int): Boolean
    fun clickSelection(): Boolean
}

private class PlayerPopupOverlay(
    val playerView: PlayerView,
    private val anchor: View,
    private val host: PlayerPopupHost,
    private val listView: ListView,
    val layout: PlayerPopupLayout,
    private val selectionController: PlayerPopupSelectionController,
    private val refreshLayout: () -> Unit,
    private val placementProvider: () -> PlayerPopupPlacement,
) {
    private var shown = false
    val isShown: Boolean get() = shown
    private var controlFocusSnapshot: PlayerControlFocusSnapshot? = null
    private var waitingForPlacement = false
    private val placementRunnable = Runnable {
        if (updatePlacement()) stopWaitingForPlacement() else waitForPlacement()
    }
    private val clickListener = View.OnClickListener { dismiss() }
    // Rebuild outside the layout pass, preserving the highlighted choice if the safe area changed.
    private val refreshAfterLayout = Runnable {
        if (shown) {
            refreshLayout()
            if (shown) updatePlacement()
        }
    }
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        playerView.removeCallbacks(refreshAfterLayout)
        playerView.post(refreshAfterLayout)
    }
    private val placementPreDrawListener = android.view.ViewTreeObserver.OnPreDrawListener {
        if (updatePlacement()) stopWaitingForPlacement()
        true
    }

    fun attachAndPreparePlacement() {
        if (listView.parent !== host) {
            (listView.parent as? ViewGroup)?.removeView(listView)
            listView.visibility = View.INVISIBLE
            host.addView(
                listView,
                FrameLayout.LayoutParams(layout.width, layout.height),
            )
        }
        if (!updatePlacement()) {
            anchor.removeCallbacks(placementRunnable)
            anchor.post(placementRunnable)
            waitForPlacement()
        }
    }

    fun show(useDpadFocus: Boolean) {
        updatePlacement()
        playerView.dismissPlayerPopupMenu(restoreControls = false)
        shown = true
        playerView.addOnLayoutChangeListener(layoutListener)
        playerView.setTag(R.id.yummy_player_active_popup, this)
        playerView.removeTaggedRunnable(R.id.yummy_player_controls_auto_hide_runnable)
        controlFocusSnapshot = playerView.suspendPlayerControlFocus()
        host.setOnClickListener(clickListener)
        host.popup = listView
        host.isClickable = true
        host.isFocusable = true
        host.isFocusableInTouchMode = true
        listView.visibility = View.VISIBLE
        if (useDpadFocus) {
            host.requestFocus()
            host.post {
                if (shown && playerView.activePlayerPopup() === this) {
                    playerView.clearPlayerControlFocus()
                    host.requestFocus()
                }
            }
        }
    }

    private fun updatePlacement(): Boolean {
        if (!anchor.popupSource().hasPopupAnchorSize() || !playerView.hasPopupAnchorSize()) return false
        val placement = placementProvider()
        val params = listView.layoutParams as FrameLayout.LayoutParams
        if (params.leftMargin != placement.x || params.topMargin != placement.y) {
            params.leftMargin = placement.x
            params.topMargin = placement.y
            listView.layoutParams = params
        }
        val bounds = Rect(placement.x, placement.y, placement.x + layout.width, placement.y + layout.height)
        val currentBounds = Rect(listView.left, listView.top, listView.right, listView.bottom)
        if (currentBounds != bounds) {
            listView.layout(bounds.left, bounds.top, bounds.right, bounds.bottom)
        }
        return true
    }

    private fun waitForPlacement() {
        if (waitingForPlacement || !playerView.viewTreeObserver.isAlive) return
        waitingForPlacement = true
        playerView.viewTreeObserver.addOnPreDrawListener(placementPreDrawListener)
    }

    private fun stopWaitingForPlacement() {
        if (!waitingForPlacement) return
        waitingForPlacement = false
        if (playerView.viewTreeObserver.isAlive) {
            playerView.viewTreeObserver.removeOnPreDrawListener(placementPreDrawListener)
        }
    }

    fun handleInput(action: InputAction): Boolean {
        return handleKeyAction(playerPopupInputAction(action))
    }

    private fun handleKeyAction(action: PlayerPopupKeyAction): Boolean {
        return when (action) {
            PlayerPopupKeyAction.Click -> selectionController.clickSelection()
            PlayerPopupKeyAction.Dismiss -> dismiss()
            PlayerPopupKeyAction.Previous -> selectionController.moveSelection(delta = -1)
            PlayerPopupKeyAction.Next -> selectionController.moveSelection(delta = 1)
            PlayerPopupKeyAction.Ignore -> {
                selectionController.focusSelection()
                true
            }
        }
    }

    fun dismiss(restoreControls: Boolean = true): Boolean {
        if (!shown || playerView.activePlayerPopup() !== this) return false
        playerView.clearTagValue(R.id.yummy_player_active_popup)
        finishDismiss(restoreControls)
        return true
    }

    private fun finishDismiss(restoreControls: Boolean) {
        if (!shown) return
        shown = false
        playerView.removeOnLayoutChangeListener(layoutListener)
        playerView.removeCallbacks(refreshAfterLayout)
        host.setOnClickListener(null)
        host.popup = null
        host.clearFocus()
        host.isClickable = false
        host.isFocusable = false
        host.isFocusableInTouchMode = false
        listView.visibility = View.INVISIBLE
        controlFocusSnapshot?.restore()
        controlFocusSnapshot = null
        if (restoreControls) {
            playerView.showPlayerControls()
            if (anchor.isAttachedToWindow && !anchor.isInTouchMode) anchor.popupSource().playerFocusableTarget()?.requestFocus()
        }
    }

    fun dispose() {
        if (playerView.activePlayerPopup() === this) {
            playerView.clearTagValue(R.id.yummy_player_active_popup)
            finishDismiss(restoreControls = false)
        }
        anchor.removeCallbacks(placementRunnable)
        stopWaitingForPlacement()
        host.removeView(listView)
    }
}

private fun ListView.selectPlayerPopupItem(selectedIndex: Int) {
    setItemChecked(selectedIndex, true)
    if (playerPopupSelectionRequiresScroll(selectedIndex, firstVisiblePosition, lastVisiblePosition)) {
        setSelection(selectedIndex)
        return
    }
    // ListView includes even a sliver of a row in its visible range.
    val row = getChildAt(selectedIndex - firstVisiblePosition) ?: return
    when {
        row.top < paddingTop -> setSelectionFromTop(selectedIndex, 0)
        row.bottom > height - paddingBottom ->
            setSelectionFromTop(selectedIndex, (height - paddingTop - paddingBottom - row.height).coerceAtLeast(0))
    }
}

internal fun playerPopupSelectionRequiresScroll(
    selectedIndex: Int,
    firstVisiblePosition: Int,
    lastVisiblePosition: Int,
): Boolean {
    return selectedIndex !in firstVisiblePosition..lastVisiblePosition
}

// An action reached through More has no button bounds of its own.
internal fun View.popupSource(): View {
    if (width > 0 || parent !is PlayerBottomControlsLayout) return this
    return (parent as PlayerBottomControlsLayout).findViewById<View>(R.id.yummy_player_more)
        ?.takeIf { it.isVisible } ?: this
}

private fun View.hasPopupAnchorSize(): Boolean = width > 0 && height > 0

private fun PlayerView.activePlayerPopup(): PlayerPopupOverlay? = tagValue(R.id.yummy_player_active_popup)

internal fun playerPopupRefreshedSelectionIndex(
    itemCount: Int,
    checkedIndex: Int,
    selectedIndex: Int,
    showing: Boolean,
): Int {
    if (showing && selectedIndex in 0 until itemCount) return selectedIndex
    return playerPopupInitialSelectionIndex(itemCount, checkedIndex)
}

internal fun PlayerView.dismissPlayerPopupMenu(restoreControls: Boolean = true): Boolean {
    return activePlayerPopup()?.dismiss(restoreControls) == true
}

internal fun PlayerView.handlePlayerPopupInput(action: InputAction): Boolean {
    return activePlayerPopup()?.handleInput(action) == true
}

internal fun PlayerView.hasPlayerPopupMenu(): Boolean {
    return activePlayerPopup() != null
}

internal class PlayerPopupHost(context: Context) : FrameLayout(context) {
    var popup: ListView? = null

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val list = popup ?: return false
        return when (playerPopupTouchAction(
            actionMasked = event.actionMasked,
            touchPosition = Offset(event.x, event.y),
            popupBounds = IntRect(list.left, list.top, list.right, list.bottom),
        )) {
            PlayerPopupTouchAction.PassToPopup -> false
            PlayerPopupTouchAction.ConsumeOutside -> true
            PlayerPopupTouchAction.Dismiss -> {
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                else (parent as? PlayerView)?.dismissPlayerPopupMenu()
                true
            }
        }
    }

    override fun performClick(): Boolean = super.performClick()
}

internal fun PlayerView.ensurePlayerPopupHost(): PlayerPopupHost {
    tagValue<PlayerPopupHost>(R.id.yummy_player_popup_host)?.let { host ->
        return host
    }
    return PlayerPopupHost(context).apply {
        visibility = View.VISIBLE
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        clipChildren = false
        clipToPadding = false
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        this@ensurePlayerPopupHost.addView(this)
        this@ensurePlayerPopupHost.setTag(R.id.yummy_player_popup_host, this)
    }
}

private enum class PlayerPopupMenuKind {
    Episode,
    Quality,
    Source,
    Speed,
    Subtitle,
    Voice,
}

private data class PlayerPopupMenuCacheKey(
    val kind: PlayerPopupMenuKind,
    val entries: List<String>,
)

private data class CachedPlayerPopupMenu(
    val key: PlayerPopupMenuCacheKey,
    val popup: PopupMenu,
)

private fun View.cachedPlayerPopupMenu(
    key: PlayerPopupMenuCacheKey,
    create: () -> PopupMenu,
): PopupMenu {
    var restoreOpenMenu = false
    var highlightedKey: String? = null
    tagValue<CachedPlayerPopupMenu>(R.id.yummy_player_popup_menu_cache)?.let { cached ->
        if (cached.key == key) {
            cached.popup.prepare()
            return cached.popup
        }
        restoreOpenMenu = cached.popup.isShowing
        highlightedKey = cached.popup.highlightedIndex
            ?.let { cached.key.entries.getOrNull(it) }
            ?.substringBefore('\u0000')
        cached.popup.dispose()
    }
    return create().also { popup ->
        popup.prepare()
        setTag(R.id.yummy_player_popup_menu_cache, CachedPlayerPopupMenu(key, popup))
        // Metadata can change labels/order while a TV user is choosing a row.
        // Keep the menu owning Confirm instead of exposing the underlying controls.
        if (restoreOpenMenu) {
            popup.show(key.entries.indexOfFirst { it.substringBefore('\u0000') == highlightedKey })
        }
    }
}

internal fun View.clearCachedPlayerPopupMenu() {
    val popup = tagValue<CachedPlayerPopupMenu>(R.id.yummy_player_popup_menu_cache)?.popup
    val wasShowing = popup?.isShowing == true
    popup?.dispose()
    clearTagValue(R.id.yummy_player_popup_menu_cache)
    if (wasShowing && !isInTouchMode) {
        val playerView = rootView.findViewById<PlayerView>(R.id.yummy_player_view) ?: return
        // If alternatives disappear, the anchor may be disabled by its binder.
        // Keep focus on the player so the next Confirm restores a control instead of clicking Back.
        val previousFocusability = playerView.descendantFocusability
        playerView.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        playerView.requestFocus()
        playerView.descendantFocusability = previousFocusability
    }
}

internal fun playerPopupPlacement(
    playerSize: IntSize,
    anchorBounds: IntRect,
    popupSize: IntSize,
    margin: Int,
    gap: Int,
): PlayerPopupPlacement {
    val maxX = (playerSize.width - popupSize.width - margin).coerceAtLeast(margin)
    val x = (anchorBounds.left + anchorBounds.width / 2 - popupSize.width / 2).coerceIn(margin, maxX)
    val aboveY = anchorBounds.top - popupSize.height - gap
    val belowY = anchorBounds.bottom + gap
    val maxY = (playerSize.height - popupSize.height - margin).coerceAtLeast(margin)
    val y = if (aboveY >= margin) aboveY else belowY.coerceIn(margin, maxY)
    return PlayerPopupPlacement(x = x, y = y)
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

private fun PlayerView.controlsSafeBounds(fallbackWidth: Int, fallbackHeight: Int): IntRect {
    val safe = findViewById<PlayerControlsViewport>(R.id.yummy_player_controls_viewport).popupInsets
    return IntRect(
        left = safe.left,
        top = safe.top,
        right = (width.takeIf { it > 0 } ?: fallbackWidth) - safe.right,
        bottom = (height.takeIf { it > 0 } ?: fallbackHeight) - safe.bottom,
    )
}

private fun Context.playerPopupLayoutCacheKey(
    items: List<PlayerPopupMenuItem>,
    playerView: PlayerView?,
): PlayerPopupLayoutCacheKey {
    val metrics = resources.displayMetrics
    val safe = playerView?.controlsSafeBounds(metrics.widthPixels, metrics.heightPixels)
    return PlayerPopupLayoutCacheKey(
        labels = items.map { item -> item.title.toString() },
        densityDpi = metrics.densityDpi,
        textScaleBits = resources.playerPopupTextScale().toRawBits(),
        screenWidth = safe?.width ?: metrics.widthPixels,
        screenHeight = safe?.height ?: metrics.heightPixels,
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

internal fun playerPopupInputAction(action: InputAction): PlayerPopupKeyAction {
    return when (action) {
        InputAction.Confirm -> PlayerPopupKeyAction.Click
        InputAction.Back -> PlayerPopupKeyAction.Dismiss
        InputAction.Up -> PlayerPopupKeyAction.Previous
        InputAction.Down -> PlayerPopupKeyAction.Next
        InputAction.Left,
        InputAction.Right,
        InputAction.Play,
        InputAction.Pause,
        InputAction.PlayPause,
        InputAction.PreviousEpisode,
        InputAction.NextEpisode -> PlayerPopupKeyAction.Ignore
    }
}

internal fun playerPopupInitialSelectionIndex(itemCount: Int, checkedIndex: Int): Int {
    if (itemCount <= 0) return AdapterView.INVALID_POSITION
    return checkedIndex.takeIf { it in 0 until itemCount } ?: 0
}

internal fun playerPopupMovedSelectionIndex(itemCount: Int, selectedIndex: Int, delta: Int): Int {
    if (itemCount <= 0) return AdapterView.INVALID_POSITION
    val current = selectedIndex.takeIf { it in 0 until itemCount } ?: 0
    return (current + delta).coerceIn(0, itemCount - 1)
}

internal enum class PlayerPopupTouchAction {
    PassToPopup,
    ConsumeOutside,
    Dismiss,
}

internal fun playerPopupTouchAction(
    actionMasked: Int,
    touchPosition: Offset,
    popupBounds: IntRect,
): PlayerPopupTouchAction {
    if (
        touchPosition.x >= popupBounds.left && touchPosition.x < popupBounds.right &&
        touchPosition.y >= popupBounds.top && touchPosition.y < popupBounds.bottom
    ) {
        return PlayerPopupTouchAction.PassToPopup
    }
    return when (actionMasked) {
        MotionEvent.ACTION_UP,
        MotionEvent.ACTION_CANCEL -> PlayerPopupTouchAction.Dismiss
        else -> PlayerPopupTouchAction.ConsumeOutside
    }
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

// PlayerQualityPopupMenu
@OptIn(UnstableApi::class)
internal fun prepareQualityPopup(
    anchor: View,
    player: Player,
    options: List<QualityOption>,
    selectedQualityKey: String?,
    onSelectedQualityKeyChange: (String) -> Unit,
    onSelectLocalQuality: (OfflineVideoFile) -> Unit,
    onSelectPreferredQuality: (PreferredQuality) -> Unit,
    onPlaybackSelectionStarted: () -> Unit = {},
    onRememberPlayerControlFocus: (Int) -> Unit = {},
    selectionPending: Boolean = false,
): PopupMenu {
    val effectiveSelectedQualityKey = anchor.tagValue<String>(R.id.yummy_player_quality).takeUnless { player is YummyPlayer }
        ?: selectedQualityKey
        ?: player.currentQualityKey()
    val popup = anchor.qualityPopupItems(options, effectiveSelectedQualityKey)
    popup.updateCheckedItems { item ->
        options.getOrNull(item.itemId)?.matchesSelectedQualityKey(effectiveSelectedQualityKey) == true
    }
    popup.bindQualitySelection(
        anchor = anchor,
        player = player,
        options = options,
        selectionPending = selectionPending,
        onRememberPlayerControlFocus = onRememberPlayerControlFocus,
        onSelectedQualityKeyChange = onSelectedQualityKeyChange,
        onSelectLocalQuality = onSelectLocalQuality,
        onSelectPreferredQuality = onSelectPreferredQuality,
        onPlaybackSelectionStarted = onPlaybackSelectionStarted,
    )
    return popup
}

private fun View.qualityPopupItems(
    options: List<QualityOption>,
    selectedQualityKey: String?,
): PopupMenu = cachedPlayerPopupMenu(
    PlayerPopupMenuCacheKey(
        kind = PlayerPopupMenuKind.Quality,
        entries = options.map { option -> "${option.qualityOptionIdentity()}\u0000${option.label}" },
    ),
) {
    PopupMenu(context, this).apply {
        addCheckableItems(
            groupId = QUALITY_MENU_GROUP_ID,
            entries = options,
            title = { _, option -> option.label },
            selected = { option -> option.matchesSelectedQualityKey(selectedQualityKey) },
        )
    }
}

@OptIn(UnstableApi::class)
private fun PopupMenu.bindQualitySelection(
    anchor: View,
    player: Player,
    options: List<QualityOption>,
    selectionPending: Boolean,
    onRememberPlayerControlFocus: (Int) -> Unit,
    onSelectedQualityKeyChange: (String) -> Unit,
    onSelectLocalQuality: (OfflineVideoFile) -> Unit,
    onSelectPreferredQuality: (PreferredQuality) -> Unit,
    onPlaybackSelectionStarted: () -> Unit,
) {
    setOnMenuItemClickListener { item ->
        val option = options.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
        anchor.rememberPlayerControlFocus(onRememberPlayerControlFocus)
        // An observed adaptive height is still selectable as a fixed quality.
        val playableOption = player.currentTracks.videoQualityOptions()
            .firstOrNull { it.qualityOptionIdentity() == option.qualityOptionIdentity() }
        if (!selectionPending && option.localFile == null && playableOption != null && player.hasQualityOverride(playableOption)) {
            return@setOnMenuItemClickListener true
        }
        onPlaybackSelectionStarted()
        when {
            selectionPending && option.localFile == null -> onSelectPreferredQuality(
                option.preferredQuality ?: PreferredQuality.fromHeight(option.height) ?: PreferredQuality.Auto,
            )
            option.localFile != null -> anchor.post { onSelectLocalQuality(option.localFile) }
            option.preferredQuality != null -> onSelectPreferredQuality(option.preferredQuality)
            else -> player.selectQuality(option)
        }
        if (option.preferredQuality == null) {
            val stableKey = option.qualityOptionIdentity()
            anchor.setTag(R.id.yummy_player_quality, stableKey)
            onSelectedQualityKeyChange(stableKey)
        }
        true
    }
}

internal fun prepareEpisodePopup(
    anchor: View,
    options: List<VideoVariant>,
    selectedVideo: VideoVariant,
    texts: PlayerControlTexts,
    onRememberPlayerControlFocus: (Int) -> Unit,
    onSelectEpisode: (VideoVariant) -> Unit,
): PopupMenu {
    val labels = options.map { it.episodeTitle(texts.episode, texts.episodeFallback) }
    val popup = anchor.cachedPlayerPopupMenu(
        PlayerPopupMenuCacheKey(
            kind = PlayerPopupMenuKind.Episode,
            entries = options.mapIndexed { index, video -> "${video.matchingEpisodeKey}\u0000${labels[index]}" },
        ),
    ) {
        PopupMenu(anchor.context, anchor, prebuildRows = false).apply {
            addCheckableItems(
                groupId = EPISODE_MENU_GROUP_ID,
                entries = options,
                title = { index, _ -> labels[index] },
                selected = { it.isSameEpisodeAs(selectedVideo) },
            )
        }
    }
    popup.updateCheckedItems { item -> options.getOrNull(item.itemId)?.isSameEpisodeAs(selectedVideo) == true }
    popup.setOnMenuItemClickListener { item ->
        val video = options.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
        anchor.rememberPlayerControlFocus(onRememberPlayerControlFocus)
        if (!video.isSameEpisodeAs(selectedVideo)) anchor.post { onSelectEpisode(video) }
        true
    }
    return popup
}

// PlayerSourcePopupMenu
private fun View.openExternalSelection(video: VideoVariant?, onOpened: () -> Unit): Boolean {
    if (video == null || !video.isExternalYouTube) return false
    post { context.openYouTube(video, onOpened) }
    return true
}

internal fun prepareSourcePopup(
    anchor: View,
    options: List<SourceOption>,
    selectedSourceKey: String?,
    onPlaybackSelectionStarted: () -> Unit = {},
    onRememberPlayerControlFocus: (Int) -> Unit = {},
    onExternalOpened: () -> Unit = {},
    onSelectSource: (VideoVariant) -> Unit,
): PopupMenu {
    val popup = anchor.cachedPlayerPopupMenu(
        PlayerPopupMenuCacheKey(
            kind = PlayerPopupMenuKind.Source,
            entries = options.map { option -> "${option.key}\u0000${option.label}" },
        ),
    ) {
        PopupMenu(anchor.context, anchor).apply {
            addCheckableItems(
                groupId = SOURCE_MENU_GROUP_ID,
                entries = options,
                title = { _, option -> option.label },
                selected = { option -> option.key == selectedSourceKey },
            )
        }
    }
    popup.updateCheckedItems { item -> options.getOrNull(item.itemId)?.key == selectedSourceKey }
    popup.setOnMenuItemClickListener { item ->
        val option = options.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
        anchor.rememberPlayerControlFocus(onRememberPlayerControlFocus)
        if (option.key == selectedSourceKey) return@setOnMenuItemClickListener true
        if (anchor.openExternalSelection(option.video, onExternalOpened)) return@setOnMenuItemClickListener true
        onPlaybackSelectionStarted()
        anchor.post { onSelectSource(option.video) }
        true
    }
    return popup
}

// PlayerSpeedPopupMenu
internal fun prepareSpeedPopup(
    anchor: View,
    selected: PlayerSpeed,
    onRememberPlayerControlFocus: (Int) -> Unit = {},
    onSelected: (PlayerSpeed) -> Unit,
): PopupMenu {
    val speeds = PlayerSpeed.entries
    val popup = anchor.cachedPlayerPopupMenu(
        PlayerPopupMenuCacheKey(
            kind = PlayerPopupMenuKind.Speed,
            entries = speeds.map { speed -> "${speed.name}\u0000${speed.title}" },
        ),
    ) {
        PopupMenu(anchor.context, anchor).apply {
            addCheckableItems(
                groupId = SPEED_MENU_GROUP_ID,
                entries = speeds,
                title = { _, speed -> speed.title },
                selected = { speed -> speed == selected },
            )
        }
    }
    popup.updateCheckedItems { item -> speeds.getOrNull(item.itemId) == selected }
    popup.setOnMenuItemClickListener { item ->
        val speed = speeds.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
        anchor.rememberPlayerControlFocus(onRememberPlayerControlFocus)
        onSelected(speed)
        true
    }
    return popup
}

// PlayerSubtitlePopupMenu
@OptIn(UnstableApi::class)
internal fun prepareSubtitlePopup(
    anchor: View,
    player: Player,
    options: List<SubtitleOption>,
    selectedSubtitleKey: String,
    texts: PlayerControlTexts,
    onRememberPlayerControlFocus: (Int) -> Unit = {},
    retry: (() -> Unit)? = null,
    onSelectedSubtitleKeyChange: (String) -> Unit,
): PopupMenu {
    val retryTitle = retry?.let { anchor.context.getString(R.string.ux_retry_subtitles) }
    val effectiveSelectedSubtitleKey = anchor.tagValue<String>(R.id.yummy_player_subtitles)
        ?: selectedSubtitleKey
    val popup = anchor.subtitlePopupItems(options, texts, retryTitle, effectiveSelectedSubtitleKey)
    popup.updateCheckedItems { item ->
        if (item.itemId == 0) {
            effectiveSelectedSubtitleKey == SUBTITLE_OFF_KEY
        } else {
            options.getOrNull(item.itemId - 1)?.matchesSelectedSubtitleKey(effectiveSelectedSubtitleKey) == true
        }
    }
    popup.bindSubtitleSelection(
        anchor = anchor,
        player = player,
        options = options,
        retry = retry,
        onRememberPlayerControlFocus = onRememberPlayerControlFocus,
        onSelectedSubtitleKeyChange = onSelectedSubtitleKeyChange,
    )
    return popup
}

private fun View.subtitlePopupItems(
    options: List<SubtitleOption>,
    texts: PlayerControlTexts,
    retryTitle: String?,
    selectedSubtitleKey: String,
): PopupMenu = cachedPlayerPopupMenu(
        PlayerPopupMenuCacheKey(
            kind = PlayerPopupMenuKind.Subtitle,
            entries = listOf("$SUBTITLE_OFF_KEY\u0000${texts.subtitlesOff}") + options.map { option ->
                "${option.subtitleOptionIdentity()}\u0000${option.label}"
            } + listOfNotNull(retryTitle),
        ),
    ) {
        PopupMenu(context, this).apply {
            menu.add(SUBTITLE_MENU_GROUP_ID, 0, 0, texts.subtitlesOff).apply {
                isCheckable = true
                isChecked = selectedSubtitleKey == SUBTITLE_OFF_KEY
            }
            addCheckableItems(
                groupId = SUBTITLE_MENU_GROUP_ID,
                entries = options,
                itemIdOffset = 1,
                title = { _, option -> option.label },
                selected = { option -> option.matchesSelectedSubtitleKey(selectedSubtitleKey) },
            )
            if (retryTitle != null) menu.add(0, options.size + 1, options.size + 1, retryTitle)
            menu.setGroupCheckable(SUBTITLE_MENU_GROUP_ID, true, true)
        }
    }

@OptIn(UnstableApi::class)
private fun PopupMenu.bindSubtitleSelection(
    anchor: View,
    player: Player,
    options: List<SubtitleOption>,
    retry: (() -> Unit)?,
    onRememberPlayerControlFocus: (Int) -> Unit,
    onSelectedSubtitleKeyChange: (String) -> Unit,
) {
    setOnMenuItemClickListener { item ->
        anchor.rememberPlayerControlFocus(onRememberPlayerControlFocus)
        if (retry != null && item.itemId == options.size + 1) {
            retry()
            return@setOnMenuItemClickListener true
        }
        if (item.itemId == 0) {
            player.disableSubtitles()
            anchor.setTag(R.id.yummy_player_subtitles, SUBTITLE_OFF_KEY)
            onSelectedSubtitleKeyChange(SUBTITLE_OFF_KEY)
            return@setOnMenuItemClickListener true
        }
        val option = options.getOrNull(item.itemId - 1) ?: return@setOnMenuItemClickListener false
        player.selectSubtitle(option)
        val stableKey = option.subtitleOptionIdentity()
        anchor.setTag(R.id.yummy_player_subtitles, stableKey)
        onSelectedSubtitleKeyChange(stableKey)
        true
    }
}

// PlayerVoicePopupMenu
internal data class PlayerVoiceSelectionOption(
    val key: String,
    val label: String,
    val groupKey: String,
    val replacement: VideoVariant?,
)

internal fun playerVoiceSelectionOptions(
    groups: Map<String, List<VideoVariant>>,
    preferredGroupKey: String?,
    currentVideo: VideoVariant,
    texts: PlayerControlTexts,
): List<PlayerVoiceSelectionOption> {
    val titleEpisodeCount = groups.values.asSequence().flatten().map { it.matchingEpisodeKey }
        .filter { it.isNotBlank() }.distinct().count()
    return groups.entries.mapIndexed { index, entry ->
        val voiceTitle = entry.value.firstOrNull()?.matchingVoiceTitle.orEmpty()
            .ifBlank { "${texts.voice} ${index + 1}" }
        val summary = entry.value.playerVoiceSelectionSummary(
            selectedVoiceKey = entry.key,
            preferredGroupKey = preferredGroupKey,
            currentVideo = currentVideo,
        )
        val downloadedSuffix = if (summary.downloadedEpisodes > 0) {
            " \u2022 ${texts.downloaded}: ${summary.downloadedEpisodes}"
        } else {
            ""
        }
        PlayerVoiceSelectionOption(
            key = entry.key,
            label = "$voiceTitle (${entry.value.availableEpisodeLabel(titleEpisodeCount)})$downloadedSuffix" +
                if (summary.replacement?.isExternalYouTube == true) " · YouTube ↗" else "",
            groupKey = summary.replacement?.groupKey ?: summary.fallbackGroupKey ?: entry.key,
            replacement = summary.replacement,
        )
    }
}

internal data class PlayerVoiceSelectionSummary(
    val availableEpisodes: Int,
    val downloadedEpisodes: Int,
    val fallbackGroupKey: String?,
    val replacement: VideoVariant?,
)

internal fun List<VideoVariant>.playerVoiceSelectionSummary(
    selectedVoiceKey: String?,
    preferredGroupKey: String?,
    currentVideo: VideoVariant,
): PlayerVoiceSelectionSummary {
    val availableEpisodeKeys = mutableSetOf<String>()
    val downloadedEpisodeKeys = mutableSetOf<String>()
    for (video in this) {
        val episodeKey = video.matchingEpisodeKey
        if (episodeKey.isBlank()) continue
        availableEpisodeKeys += episodeKey
        if (video.isOfflineAvailable) {
            downloadedEpisodeKeys += episodeKey
        }
    }
    val scopedVideos = selectedVoiceKey
        ?.takeIf { it.isNotBlank() }
        ?.let { voiceKey -> filter { it.matchingVoiceKey == voiceKey } }
        ?.takeIf { it.isNotEmpty() }
        ?: this
    return PlayerVoiceSelectionSummary(
        availableEpisodes = availableEpisodeKeys.size,
        downloadedEpisodes = downloadedEpisodeKeys.size,
        fallbackGroupKey = firstOrNull()?.groupKey,
        replacement = scopedVideos.preferredVoiceReplacement(
            preferredGroupKey = preferredGroupKey,
            currentVideo = currentVideo,
        ),
    )
}

private fun List<VideoVariant>.preferredVoiceReplacement(
    preferredGroupKey: String?,
    currentVideo: VideoVariant,
): VideoVariant? {
    if (isEmpty()) return null
    val variantComparator = playerVoiceReplacementComparator(preferredGroupKey)
    val bestByEpisode = linkedMapOf<String, VideoVariant>()
    var sameEpisode: VideoVariant? = null
    for (video in this) {
        if (video.isSameEpisodeAs(currentVideo)) {
            val previous = sameEpisode
            if (previous == null || variantComparator.compare(video, previous) < 0) {
                sameEpisode = video
            }
        }

        val episodeKey = video.matchingEpisodeKey
        val previousForEpisode = bestByEpisode[episodeKey]
        if (previousForEpisode == null || variantComparator.compare(video, previousForEpisode) < 0) {
            bestByEpisode[episodeKey] = video
        }
    }
    return sameEpisode ?: bestByEpisode.values.minWithOrNull(playerVoiceEpisodeComparator)
}

private fun playerVoiceReplacementComparator(preferredGroupKey: String?): Comparator<VideoVariant> {
    return compareBy<VideoVariant> { if (it.isOfflineAvailable) 0 else 1 }
        .thenBy { if (it.groupKey == preferredGroupKey) 0 else 1 }
        .thenBy { sourceProviderRank(it.player) }
        .thenBy { it.index }
        .thenBy { it.id }
}

private val playerVoiceEpisodeComparator: Comparator<VideoVariant> =
    compareBy<VideoVariant> { it.episodeOrderValue() ?: Double.MAX_VALUE }
        .thenBy { it.index.takeIf { index -> index > 0 } ?: Int.MAX_VALUE }
        .thenBy { if (it.isOfflineAvailable) 0 else 1 }
        .thenBy { it.id }

internal fun prepareVoicePopup(
    anchor: View,
    options: List<PlayerVoiceSelectionOption>,
    selectedKey: String?,
    onPlaybackSelectionStarted: () -> Unit = {},
    onRememberPlayerControlFocus: (Int) -> Unit = {},
    onExternalOpened: () -> Unit = {},
    onSelectGroup: (String, VideoVariant?) -> Unit,
): PopupMenu {
    val popup = anchor.cachedPlayerPopupMenu(
        PlayerPopupMenuCacheKey(
            kind = PlayerPopupMenuKind.Voice,
            entries = options.map { option -> "${option.key}\u0000${option.groupKey}\u0000${option.label}" },
        ),
    ) {
        PopupMenu(anchor.context, anchor).apply {
            options.forEachIndexed { index, option ->
                menu.add(VOICE_MENU_GROUP_ID, index, index, option.label).apply {
                    isCheckable = true
                    isChecked = option.key == selectedKey
                }
            }
            menu.setGroupCheckable(VOICE_MENU_GROUP_ID, true, true)
        }
    }
    popup.updateCheckedItems { item -> options.getOrNull(item.itemId)?.key == selectedKey }
    popup.setOnMenuItemClickListener { item ->
        val option = options.getOrNull(item.itemId) ?: return@setOnMenuItemClickListener false
        anchor.rememberPlayerControlFocus(onRememberPlayerControlFocus)
        if (option.key == selectedKey) return@setOnMenuItemClickListener true
        if (anchor.openExternalSelection(option.replacement, onExternalOpened)) return@setOnMenuItemClickListener true
        onPlaybackSelectionStarted()
        anchor.post { onSelectGroup(option.groupKey, option.replacement) }
        true
    }
    return popup
}
