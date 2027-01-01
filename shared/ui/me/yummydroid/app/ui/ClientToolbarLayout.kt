package me.yummydroid.app.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import me.yummydroid.app.R
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.ui.theme.YummySizes

internal val ToolbarTarget = YummySizes.actionSize

internal fun toolbarPitch(width: Dp) = if (width >= 740.dp) 62.dp else 52.dp
internal val ToolbarCaptionMinWidth = 60.dp

// Align the visible plate with the posters. The extra space in a slot belongs
// between buttons, while each button retains its entire touch and focus target.
internal fun toolbarEdgePadding(gutter: Dp, pitch: Dp): Dp =
    (gutter - (pitch - SectionButtonSize) / 2).coerceAtLeast(0.dp)

internal data class SectionGap(val before: Int, val width: Dp)

internal val SectionPadding = 10.dp
private const val SectionWidthFraction = 0.94f
internal fun Modifier.shelfBottomTabs() = widthIn(max = 520.dp).fillMaxWidth(SectionWidthFraction)

private fun toolbarPadding(topTabs: Boolean) = if (topTabs) 8.dp else 4.dp
internal val ToolbarBottomPadding = 4.dp
internal val ToolbarPlateInset = (ToolbarTarget - SectionButtonSize) / 2
internal fun windowControlPitch(width: Dp) = if (width < 880.dp) 50.dp else toolbarPitch(width)

internal fun preferShelfTopTabs(width: Dp, height: Dp, wide: Boolean = false) =
    width >= 600.dp || (width >= 456.dp && (wide || height < 420.dp))

internal fun shelfToolCount(offline: Boolean, hasShortcuts: Boolean, hasHistoryRefresh: Boolean = false) =
    (if (offline) 2 else 4) + (if (hasShortcuts) 1 else 0) + (if (hasHistoryRefresh) 1 else 0)

internal fun shelfSectionCaptionsFit(width: Dp, height: Dp, count: Int, fontScale: Float): Boolean =
    count > 1 && height >= 420.dp && width * SectionWidthFraction / count >= 64.dp * fontScale.coerceAtLeast(1f)

internal fun shelfInsets(
    topTabs: Boolean, showSections: Boolean, hasQuery: Boolean, topInset: Dp = 0.dp, bottomInset: Dp = 0.dp,
    captionHeight: Dp = 0.dp,
): PaddingValues =
    PaddingValues(
        top = topInset + ToolbarTarget + toolbarPadding(topTabs) + ToolbarBottomPadding + if (hasQuery) ToolbarTarget else 0.dp,
        bottom = if (showSections && !topTabs) ToolbarTarget + captionHeight + SectionPadding * 2 + bottomInset else 0.dp,
    )

/** Commands belonging to one visit, displayed alongside the common shelf commands. */
internal class ShelfPageAction(
    val onClick: () -> Unit,
    val icon: ImageVector = Icons.Default.Refresh,
    val label: Int = R.string.ui_refresh,
    val focus: FocusRequester? = null,
    val busy: Boolean = false,
)

internal class ShelfPageTools(
    val action: ShelfPageAction,
    val leading: ShelfPageAction? = null,
    val focusOnEntry: Boolean = false,
    val count: Int? = null,
) {
    val slots get() = if (leading == null) 1 else 2
}

internal class ClientToolbarActions(
    val profile: UserProfile?,
    val onSettings: () -> Unit,
    val onProfile: () -> Unit,
    val onShortcuts: (() -> Unit)?,
    val onSearch: () -> Unit = {},
    val onFilters: () -> Unit = {},
    val onRefreshHistory: (() -> Unit)? = null,
    val activeSearch: Boolean = false,
    val filterCount: Int = 0,
    val historyRefreshing: Boolean = false,
    val offline: Boolean = false,
    val catalogEnabled: Boolean = true,
    val settingsFocus: FocusRequester? = null,
    val nestedPage: Boolean = false,
    val pageTools: ShelfPageTools? = null,
    val visible: Boolean = true,
)

/** Window controls share the command pitch. A cutout can split either group, or move the tabs below. */
internal class ClientToolbarLayout(
    width: Dp,
    height: Dp,
    density: Density,
    sectionCount: Int,
    val actions: ClientToolbarActions,
    preferTopTabs: Boolean = true,
    controlCount: Int = 0,
    obstacles: List<DpRect> = emptyList(),
    contentStart: Dp = 0.dp,
    windowWidth: Dp = width,
) {
    val gutter = shelfHorizontalPadding(width)
    val sections = sectionCount.takeIf { actions.visible && it > 1 } ?: 0
    val topTabs: Boolean
    val topInset: Dp
    val bottomInset: Dp
    val captionHeight: Dp
    val split: ToolbarSplit?
    val separateControls: Boolean
    val rowDensity: Density
    val pitch: Dp
    val controlPitch: Dp
    val controlEnd: Dp
    val start: Dp
    val end: Dp
    val vertical: Dp
    val bottomPadding: Dp
    val spacing: Dp
    val scrollWidth: Dp?
    val hideSearch: Boolean
    val expandedSearch: Boolean
    val spacerBefore: Int?
    val captionAfterFirst: Boolean
    val showCaption: Boolean

    init {
        val windowControls = controlCount > 0
        val nested = actions.nestedPage
        val hasMenu = actions.onShortcuts != null
        val content = width - gutter * 2
        fun omitSearch(top: Boolean) = nested || (!top && !actions.catalogEnabled)
        fun tools(top: Boolean) = if (!actions.visible) 0 else shelfToolCount(
            actions.offline || omitSearch(top), hasMenu, actions.onRefreshHistory != null,
        ) + (actions.pageTools?.slots ?: 0)
        // Reserve History's refresh on every primary tab so switching sections never moves the row.
        val reservedTools = if (nested || !actions.visible) tools(true)
            else shelfToolCount(actions.offline, hasMenu, !actions.offline)
        val reserved = sections + reservedTools
        val singleRow = content - ToolbarCaptionMinWidth
        val preferTop = preferTopTabs && (windowControls || singleRow >= ToolbarTarget * reserved)
        val candidates = obstacles.filter { it.right > contentStart + gutter && it.left < contentStart + width - gutter }
        fun camera(top: Boolean) = candidates.forRow(toolbarPadding(top), toolbarPadding(top) + ToolbarTarget)
            ?.let { it.copy(left = it.left - contentStart, right = it.right - contentStart) }
        val first = camera(preferTop)
        // With no tabs in offline mode, put the first action on the opposite edge.
        val leading = preferTop && sections == 0 && !nested && !windowControls && actions.visible
        val tabCount = if (leading) 1 else sections
        val toolCount = tools(preferTop) - if (leading) 1 else 0
        val preferred = with(density) {
            val normal = toolbarPitch(content).roundToPx().toDp()
            if (preferTop && first != null) {
                val edge = toolbarEdgePadding(gutter, ToolbarTarget) + CameraClearance
                minOf(normal, groupPitchLimit(first.left - edge, tabCount),
                    groupPitchLimit(width - first.right - edge, toolCount))
            } else normal
        }
        val phoneInset = toolbarEdgePadding(gutter, ToolbarTarget)
        val plannedInset = if (preferTop) toolbarEdgePadding(gutter, preferred) else phoneInset
        fun TopCutout.plan(top: Boolean, inset: Dp): ToolbarSplit? = when {
            top -> splitToolbar(width, inset, toolCount, tabCount, true, preferred)
            // A nested phone header has a caption before the tools and all tabs in the footer.
            nested -> splitToolbar(width, inset, tools(false), withCaption = true, pitch = ToolbarTarget)
            else -> splitToolbar(width, inset, tools(false))
        }
        val plan = first?.plan(preferTop, plannedInset)
        topTabs = preferTop && (first == null || plan != null || sections == 0)
        val cutout = if (topTabs == preferTop) first else camera(false)
        val normal = if (topTabs == preferTop) plan else cutout?.plan(false, phoneInset)
        // Reclaim the outer margins before moving an entire phone toolbar below the camera.
        split = normal ?: if (nested && !topTabs) cutout?.plan(false, 0.dp) else null
        topInset = if (split == null) cutout?.bottom ?: 0.dp else 0.dp
        captionHeight = if (!topTabs && shelfSectionCaptionsFit(width, height, sections, density.fontScale)) {
            with(density) { 17.sp.toDp() }
        } else 0.dp
        bottomInset = obstacles.filter {
            it.top < height - SectionPadding && it.bottom > height - SectionPadding - ToolbarTarget - captionHeight &&
                it.right > windowWidth * 0.05f && it.left < windowWidth * 0.95f
        }.maxOfOrNull { height - it.top } ?: 0.dp

        // Keep native controls in the command row until the pointer targets would be too small.
        val compactTarget = ToolbarTarget + 1.dp
        val resizable = windowControls && actions.visible
        val singleScale = if (resizable) singleRow / (compactTarget * (reserved + controlCount)) else 1f
        separateControls = resizable && singleScale < 0.75f
        val scale = when {
            !resizable -> 1f
            separateControls -> (content / (compactTarget * reserved)).coerceIn(0.6f, 1f)
            else -> singleScale.coerceAtMost(1f)
        }
        rowDensity = if (scale == 1f) density else Density(density.density * scale, density.fontScale)
        val slots = tools(topTabs) + if (topTabs) sections else 0
        val safeInset = when {
            topTabs -> plannedInset
            normal == null && split != null -> 0.dp
            else -> phoneInset
        }
        val available = if (split == null) content else with(density) {
            width - split.start.roundToPx().toDp() - split.end.roundToPx().toDp() - safeInset * 2
        }
        val gap = if (split == null) ToolbarCaptionMinWidth else ToolbarGroupGap
        // Round once for the tabs, their indicator and all neighbouring buttons.
        val desired = when {
            windowControls -> windowControlPitch(width)
            split != null -> split.compactPitch ?: minOf(preferred, toolbarPitch(available))
            else -> preferred
        }
        val limit = when {
            separateControls -> content / scale / reserved
            resizable -> singleRow / scale / (reserved + controlCount)
            else -> desired
        }
        val rounded = with(rowDensity) { minOf(desired, limit.coerceAtLeast(ToolbarTarget)).roundToPx().toDp() }
        pitch = if (windowControls || (topTabs && available >= rounded * slots + gap)) rounded else ToolbarTarget
        controlPitch = if (separateControls) 50.dp else pitch
        controlEnd = if (separateControls) toolbarEdgePadding(gutter, controlPitch)
            else toolbarEdgePadding(gutter / scale, controlPitch) * scale
        val inset = when {
            split != null -> safeInset
            !actions.visible -> 0.dp
            else -> toolbarEdgePadding(gutter / scale, pitch) * scale
        }
        hideSearch = omitSearch(topTabs)
        expandedSearch = !topTabs && split == null && !hideSearch && !actions.offline &&
            available - (ToolbarTarget + 6.dp) * (slots - 1) >= 92.dp * density.fontScale.coerceAtLeast(1f)
        start = if (expandedSearch) gutter else inset
        end = if (windowControls && !separateControls) controlEnd else inset
        vertical = if (separateControls) 3.dp else toolbarPadding(topTabs)
        // The visible button is inset within its hit target. The gap below it
        // stays constant when a narrow toolbar scales its targets down.
        val buttonInsetPx = with(rowDensity) {
            (ToolbarTarget.roundToPx() - SectionButtonSize.roundToPx()) / 2
        }
        bottomPadding = with(density) {
            (BrowseGridVerticalGap.roundToPx() - BrowseGridTopContentPadding.roundToPx() - buttonInsetPx).toDp()
        }
        spacing = when {
            topTabs || nested || slots == 0 -> 0.dp
            expandedSearch -> 6.dp
            else -> ((available - ToolbarTarget * slots) / slots).coerceIn(0.dp, if (split != null) 4.dp else 6.dp)
        }
        val minimum = ToolbarTarget * slots + if (nested) 40.dp else 0.dp
        scrollWidth = minimum.takeIf { !topTabs && split == null && available + (gutter - inset) * 2 < minimum }
        spacerBefore = if (topTabs || expandedSearch || nested) null else split?.beforeCamera ?: (slots / 2)
        captionAfterFirst = topTabs && leading
        showCaption = topTabs || nested
    }
}

internal fun List<DpRect>.forRow(rowTop: Dp, rowBottom: Dp): TopCutout? {
    val hits = filter { it.top < rowBottom && it.bottom > rowTop }
    if (hits.isEmpty()) return null
    return TopCutout(hits.minOf { it.left }, hits.maxOf { it.right }, hits.maxOf { it.bottom })
}

internal val ToolbarGroupGap = 8.dp
private val CameraClearance = 4.dp

// Fit as many full touch targets as possible before the camera. Only the
// intervals between centres can shrink. Round down so the last target fits.
private fun Density.groupPitchLimit(room: Dp, count: Int): Dp {
    val slots = minOf(count, (room / ToolbarTarget).toInt())
    if (slots < 2) return Dp.Infinity
    val intervals = (room - ToolbarTarget).toPx().toInt()
    return (intervals / (slots - 1)).toDp().coerceAtLeast(ToolbarTarget)
}

internal data class ToolbarSplit(
    val beforeCamera: Int? = null,
    val captionWidth: Dp? = null,
    val captionAtEnd: Boolean = false,
    val start: Dp = 0.dp,
    val end: Dp = 0.dp,
    val toolGap: Dp = 0.dp,
    val sectionGap: SectionGap? = null,
    val compactPitch: Dp? = null,
)

internal fun TopCutout.splitToolbar(
    width: Dp, gutter: Dp, tools: Int, sections: Int = 0,
    withCaption: Boolean = sections > 0, pitch: Dp = toolbarPitch(width - gutter * 2),
): ToolbarSplit? {
    val row = ToolbarCutoutRow(this, width, gutter, tools, sections)
    return if (withCaption) row.withCaption(pitch) else row.toolsOnly()
}

private class ToolbarCutoutRow(
    cutout: TopCutout,
    private val width: Dp,
    private val gutter: Dp,
    private val tools: Int,
    private val sections: Int,
) {
    private val left = cutout.left
    private val right = cutout.right
    private val gap = CameraClearance
    private val slot = YummySizes.actionSize + gap
    private val leading = (left - gutter - gap).coerceAtLeast(0.dp)
    private val trailing = (width - right - gutter - gap).coerceAtLeast(0.dp)

    fun withCaption(pitch: Dp): ToolbarSplit? {
        // Keep both groups at their normal edges. Give up caption space first.
        val buttonInset = (pitch - YummySizes.actionSize) / 2
        val after = ((trailing + buttonInset) / pitch).toInt().coerceIn(0, tools)
        if (leading + buttonInset >= pitch * sections && after == tools) {
            val startRoom = leading - pitch * sections
            val endRoom = trailing - pitch * tools
            return ToolbarSplit(captionWidth = maxOf(startRoom, endRoom), captionAtEnd = endRoom > startRoom)
        }
        // An off-centre inner camera may sit inside the tools. Keep the tabs and
        // rightmost tools anchored, moving only the buttons that need to cross it.
        val before = tools - after
        val room = leading - pitch * (sections + before) - ToolbarGroupGap
        if (after in 1 until tools && room >= 0.dp) {
            return ToolbarSplit(
                beforeCamera = before,
                toolGap = width - gutter - pitch * after - left + gap,
            )
        }
        if (after == tools && sections > 1) {
            splitSections(pitch, buttonInset)?.let { return it }
        }
        return fitWholeRow(pitch)
    }

    // The camera can also be inside the navigation group. Keep all four touch
    // targets and insert a gap between the two neighbours of the cutout.
    private fun splitSections(pitch: Dp, buttonInset: Dp): ToolbarSplit? {
        val afterTabs = ((trailing - pitch * tools - ToolbarGroupGap) / pitch).toInt().coerceAtLeast(0)
        val minBefore = (sections - afterTabs).coerceAtLeast(1)
        val maxBefore = ((leading + buttonInset) / pitch).toInt().coerceAtMost(sections - 1)
        if (maxBefore >= minBefore) {
            val space = right + gap - gutter - pitch * maxBefore
            return ToolbarSplit(sectionGap = SectionGap(maxBefore, space))
        }
        return null
    }

    private fun fitWholeRow(pitch: Dp): ToolbarSplit? {
        val needed = pitch * (sections + tools) + ToolbarGroupGap
        return when {
            trailing >= needed -> ToolbarSplit(start = (right + gap - gutter).coerceAtLeast(0.dp))
            leading >= needed -> ToolbarSplit(end = (width - left + gap - gutter).coerceAtLeast(0.dp))
            pitch > YummySizes.actionSize -> {
                val smaller = if (pitch > slot) slot else YummySizes.actionSize
                withCaption(smaller)?.let {
                    it.copy(compactPitch = it.compactPitch ?: smaller)
                }
            }
            else -> null
        }
    }

    fun toolsOnly(): ToolbarSplit? {
        val needed = slot * tools - gap
        if (leading < YummySizes.actionSize && trailing >= needed) {
            return ToolbarSplit(start = (right + gap - gutter).coerceAtLeast(0.dp))
        }
        if (trailing < YummySizes.actionSize && leading >= needed) {
            return ToolbarSplit(end = (width - left + gap - gutter).coerceAtLeast(0.dp))
        }
        val after = ((trailing + gap) / slot).toInt().coerceIn(0, tools)
        val before = tools - after
        if (slot * before - gap > leading) return null
        return ToolbarSplit(beforeCamera = before)
    }
}
