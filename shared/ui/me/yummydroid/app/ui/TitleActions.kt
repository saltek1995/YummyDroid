package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yummydroid.app.R
import me.yummydroid.app.data.UserAnimeListMark
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.disabledActionText
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor

internal data class TitleAction(
    val icon: ImageVector,
    val label: String,
    val description: String = label,
    val modifier: Modifier = Modifier,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/** These are site actions. A guest has no binding, even when a host has local bookmarks. */
internal class TitleAccountActions(
    val mark: UserAnimeMark?,
    val onStatus: () -> Unit,
    val onFavorite: () -> Unit,
    val onSubscriptions: (() -> Unit)?,
    val favoriteEnabled: Boolean = true,
)

internal enum class TitleToolId(val focus: Int) {
    Status(DetailsHeroFocusIndex.MarkStart),
    Favorite(DetailsHeroFocusIndex.MarkStart + UserAnimeListMark.displayOrder.size),
    Download(DetailsHeroFocusIndex.DownloadAction),
    Subscribe(DetailsHeroFocusIndex.SubscriptionsAction),
    Materials(DetailsHeroFocusIndex.MaterialsAction),
    Share(DetailsHeroFocusIndex.ShareAction),
    Reset(DetailsHeroFocusIndex.ResetAction),
}

internal fun titleTools(
    account: TitleAccountActions?, downloadable: Boolean, materials: Boolean, progress: Boolean,
) = buildList {
    if (account != null) {
        add(TitleToolId.Status)
        add(TitleToolId.Favorite)
    }
    if (downloadable) add(TitleToolId.Download)
    if (account?.onSubscriptions != null) add(TitleToolId.Subscribe)
    if (materials) add(TitleToolId.Materials)
    add(TitleToolId.Share)
    if (progress) add(TitleToolId.Reset)
}

@Composable
private fun TitleAccountActions.statusAction(modifier: Modifier): TitleAction {
    val list = mark?.list
    val status = list?.localizedTitle()
    val description = status ?: uiText(R.string.ux_no_status)
    return TitleAction(
        list?.visual(isLightAppearance())?.icon ?: Icons.Default.BookmarkBorder,
        status ?: uiText(R.string.ui_status), uiText(R.string.ux_choose_status),
        modifier.semantics { stateDescription = description },
        selected = list != null, onClick = onStatus,
    )
}

@Composable
private fun TitleAccountActions.favoriteAction(modifier: Modifier): TitleAction {
    val favorite = mark?.isFavorite == true
    return TitleAction(
        if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
        uiText(R.string.ui_favorites),
        uiText(if (favorite) R.string.title_remove_favorite else R.string.title_add_favorite),
        modifier.semantics { selected = favorite },
        selected = favorite, enabled = favoriteEnabled, onClick = onFavorite,
    )
}

@Composable
internal fun TitleControls(
    fullWidth: Boolean,
    playText: String,
    resume: HeroResumeTarget?,
    onPlay: (() -> Unit)?,
    onEpisodes: (() -> Unit)?,
    account: TitleAccountActions?,
    onDownload: (() -> Unit)?,
    onMaterials: (() -> Unit)?,
    onShare: () -> Unit,
    onReset: (() -> Unit)?,
    target: @Composable (Int) -> Modifier,
    busy: Boolean = false,
    notice: @Composable ColumnScope.() -> Unit = {},
) {
    val tools = titleTools(
        account = account, downloadable = onDownload != null, materials = onMaterials != null, progress = onReset != null,
    )
    val actions = tools.map { tool ->
        val modifier = target(tool.focus)
        when (tool) {
            TitleToolId.Status -> checkNotNull(account).statusAction(modifier)
            TitleToolId.Favorite -> checkNotNull(account).favoriteAction(modifier)
            TitleToolId.Download -> TitleAction(
                Icons.Default.Download, uiText(R.string.ui_download), modifier = modifier, onClick = checkNotNull(onDownload),
            )
            TitleToolId.Subscribe -> TitleAction(
                Icons.Default.Notifications, uiText(R.string.ui_subscriptions), uiText(R.string.title_episode_subscriptions),
                modifier, onClick = checkNotNull(account?.onSubscriptions),
            )
            TitleToolId.Materials -> TitleAction(
                Icons.Default.Forum, uiText(R.string.title_materials_short), uiText(R.string.title_community_directory),
                modifier, onClick = checkNotNull(onMaterials),
            )
            TitleToolId.Share -> TitleAction(
                Icons.Default.Share, uiText(R.string.ui_share_anime_link), modifier = modifier, onClick = onShare,
            )
            TitleToolId.Reset -> TitleAction(
                Icons.Default.RestartAlt, uiText(R.string.ui_reset), uiText(R.string.ui_reset_watch_progress),
                modifier, onClick = checkNotNull(onReset),
            )
        }
    }
    TitleActionPanel(actions.size, fullWidth) {
        TitlePlaybackRow(
            text = playText, onPlay = onPlay,
            episodeLabel = uiText(R.string.ui_episodes), onEpisodes = onEpisodes,
            target = target, resume = resume,
        )
        Box {
            TitleActionStrip(actions)
            if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.align(Alignment.BottomStart).fillMaxWidth())
        }
        notice()
    }
}

@Composable
internal fun ResetWatchProgressDialog(alsoOnSite: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    ShelfDialog(
        maxPanelWidth = 420.dp, scrollBody = true, onDismissRequest = onDismiss,
        messageReturnFocus = cancelFocus,
        paneTitle = uiText(R.string.ui_reset_watch_progress),
        text = {
            Text(uiText(if (alsoOnSite) R.string.reset_title_device_and_site
                else R.string.ui_delete_watch_progress_for_all_episodes_of_this_anime))
        },
        confirmButton = { DialogActionButton(text = uiText(R.string.ui_reset), primary = true, onClick = onConfirm) },
        dismissButton = {
            DialogActionButton(
                uiText(R.string.ui_cancel), onDismiss, Modifier.focusRequester(cancelFocus).navigationEntryFocus(true),
            )
        },
    )
}

/** Keep the playback and action rows aligned, even beside a very wide backdrop. */
@Composable
private fun TitleActionPanel(count: Int, fullWidth: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val limit = if (fullWidth) Modifier else Modifier.widthIn(max = (88.dp * count).coerceIn(300.dp, 500.dp))
    Column(limit.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun TitleActionStrip(actions: List<TitleAction>, modifier: Modifier = Modifier) {
    if (actions.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val shape = YummyRadii.actionShape
    val divider = colors.onSurface.copy(alpha = 0.1f)
    BoxWithConstraints(
        modifier.fillMaxWidth().background(yummySurfaceColor(YummySurfaceRole.Row), shape)
            .border(1.dp, colors.onSurface.copy(alpha = 0.06f), shape),
    ) {
        val density = LocalDensity.current
        val scale = density.fontScale
        val measurer = rememberTextMeasurer()
        val smallest = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
        val longest = actions.maxOf { measurer.measure(it.label, smallest, maxLines = 1).size.width }
        val desired = maxOf(66.dp, 64.dp * scale, with(density) { longest.toDp() + 7.dp })
        val perRow = (maxWidth / desired).toInt().coerceIn(1, actions.size)
        val rows = (actions.size + perRow - 1) / perRow
        val columns = (actions.size + rows - 1) / rows
        Column {
            for ((row, group) in actions.chunked(columns).withIndex()) {
                if (row > 0) Spacer(Modifier.padding(horizontal = 12.dp).fillMaxWidth().height(1.dp).background(divider))
                val inline = group.size <= 2 && this@BoxWithConstraints.maxWidth / group.size >= 38.dp + 80.dp * scale
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    for ((index, action) in group.withIndex()) {
                        if (index > 0) Spacer(Modifier.size(1.dp, 24.dp).background(divider))
                        TitleTool(action, inline, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun TitleTool(action: TitleAction, inline: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val input = remember { MutableInteractionSource() }
    val hovered by input.collectIsHoveredAsState()
    val pressed by input.collectIsPressedAsState()
    val tint = when {
        !action.enabled -> disabledActionText(0.45f)
        action.selected -> colors.primary
        else -> colors.onSurface
    }
    val fill = when {
        pressed -> colors.primary.copy(alpha = 0.19f)
        hovered -> colors.onSurface.copy(alpha = 0.09f)
        else -> Color.Transparent
    }
    val target = modifier.then(action.modifier)
        .heightIn(min = YummySizes.actionSize)
        .focusRing(YummyRadii.actionShape, action.enabled)
        .background(fill)
        .clickable(input, indication = null, enabled = action.enabled, role = Role.Button, onClick = action.onClick)
        .semantics(mergeDescendants = true) {
            contentDescription = action.description
            if (action.selected) selected = true
        }
        .padding(horizontal = 3.dp, vertical = 7.dp)
    val symbol = @Composable { Icon(action.icon, null, Modifier.size(22.dp), tint = tint) }
    val label = @Composable {
        Text(
            action.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
            color = tint, textAlign = TextAlign.Center,
            autoSize = CompactLabelSize(10.sp, if (inline) 13.sp else 12.sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    if (inline) {
        Row(target, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            symbol()
            label()
        }
    } else {
        Column(target, horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
            symbol()
            label()
        }
    }
}
