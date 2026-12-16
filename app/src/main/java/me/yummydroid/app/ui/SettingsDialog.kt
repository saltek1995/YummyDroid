package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import me.yummydroid.app.BuildConfig
import me.yummydroid.app.InputAction
import me.yummydroid.app.isTelevisionDevice
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.UpdateDownloadService
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppUpdateInfo
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.INTERFACE_SCALE_STEP_PERCENT
import me.yummydroid.app.data.InterfaceScale
import me.yummydroid.app.data.MAX_DOWNLOAD_PARALLELISM
import me.yummydroid.app.data.MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND
import me.yummydroid.app.data.MAX_INTERFACE_SCALE_PERCENT
import me.yummydroid.app.data.MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND
import me.yummydroid.app.data.MIN_INTERFACE_SCALE_PERCENT
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.PlayerBufferPreset
import me.yummydroid.app.data.PlayerDecoderMode
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.isNewerThanVersion
import me.yummydroid.app.data.normalizeSiteBaseUrl
import me.yummydroid.app.data.normalizedSiteBaseUrls
import me.yummydroid.app.readyDataOrNull
import me.yummydroid.app.ui.components.dpadClickable
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummyActionBorder
import me.yummydroid.app.ui.theme.yummyActionContentColor
import me.yummydroid.app.ui.theme.yummyActionSurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

// SettingsDialogComponents
@Composable
internal fun SettingsSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
internal fun SettingsGroup(
    title: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        SettingsSectionTitle(title)
        Column(
            modifier = Modifier.fillMaxWidth()
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.045f), RoundedCornerShape(14.dp)),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            content = content,
        )
    }
}

@Composable
internal fun SettingsActionRow(
    title: String,
    value: String,
    onClick: () -> Unit,
    isPicker: Boolean = false,
) {
    val shape = YummyRadii.smallShape
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(shape),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = YummySpacing.md, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        ) {
            BoxWithConstraints(Modifier.weight(1f)) {
                val inline = maxWidth >= 400.dp
                val label: @Composable (Modifier) -> Unit = {
                    Text(title, modifier = it, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                val current: @Composable (Modifier) -> Unit = {
                    Text(
                        text = value,
                        modifier = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (inline) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 30.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        label(Modifier.weight(1f))
                        current(Modifier.widthIn(max = this@BoxWithConstraints.maxWidth * 0.48f))
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(YummySpacing.xxs)) {
                        label(Modifier)
                        current(Modifier)
                    }
                }
            }
            Icon(
                imageVector = if (isPicker) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
            )
        }
    }
}

@Composable
internal fun SettingsSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val shape = YummyRadii.smallShape
    Surface(
        onClick = { onCheckedChange(!checked) },
        modifier = Modifier.semantics(mergeDescendants = true) {
            role = Role.Switch
            toggleableState = ToggleableState(checked)
        }
            .fillMaxWidth()
            .focusRing(shape),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = checked,
                onCheckedChange = null,
            )
        }
    }
}

// SettingsDialogRows
@Composable
internal fun DialogRadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    downloadedCount: Int = 0,
) {
    val shape = YummyRadii.smallShape
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(
                if (selected) {
                    Modifier.background(yummyActionSurfaceColor(selected = true), shape)
                } else {
                    Modifier
                },
            )
            .semantics { role = Role.RadioButton; this.selected = selected }
            .navigationEntryFocus(selected, title)
            .dpadClickable(shape, onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (downloadedCount > 0) {
            DownloadedVoiceBadge(downloadedCount)
        }
    }
}

@Composable
internal fun DownloadedVoiceBadge(count: Int) {
    Surface(
        color = yummyActionSurfaceColor(selected = true),
        contentColor = yummyActionContentColor(selected = true),
        border = yummyActionBorder(selected = true),
        shape = RoundedCornerShape(999.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Download,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

// SettingsDialogSections
internal enum class SettingsChildDialog {
    ClearCache,
    Update,
    Quality,
    Decoder,
    Buffer,
    CardSize,
    InterfaceScale,
    Language,
    Domains,
    OfflineDownloads,
}

internal fun shouldCloseSettingsChildDialog(
    action: InputAction,
    childDialog: SettingsChildDialog?,
): Boolean = action == InputAction.Back && childDialog != null

@Composable
internal fun SettingsDialogContent(
    settings: AppSettings,
    offlineEntries: LoadState<List<OfflineAnimeEntry>>,
    appContentCacheSizeText: String,
    displayModeMatchingAvailable: Boolean,
    onSettingsChange: (AppSettings) -> Unit,
    onOpenChildDialog: (SettingsChildDialog) -> Unit,
    onCheckForUpdates: () -> Unit,
    sectionsRequest: Int = 0,
) {
    val sections = listOf(
        UiStringKey.SettingsInterfaceAndCatalog,
        UiStringKey.SettingsPlayer,
        UiStringKey.SettingsDownloadsAndStorage,
        UiStringKey.SettingsViewingStatuses,
        UiStringKey.Notifications,
        UiStringKey.SettingsNetworkAndUpdates,
    )
    val targets = remember { List(sections.size) { FocusRequester() } }
    val offsets = remember { IntArray(sections.size) }
    val scroll = rememberScrollState()
    var choosing by remember(sectionsRequest) { mutableStateOf(sectionsRequest > 0) }
    var jump by remember { mutableStateOf<Int?>(null) }
    if (choosing) SettingsPickerDialog(
        title = uiText(R.string.ux_sections),
        options = sections,
        selected = sections[sections.indices.lastOrNull { offsets[it] <= scroll.value } ?: 0],
        optionTitle = { uiText(it) },
        onSelected = { jump = sections.indexOf(it) },
        onDismiss = { choosing = false },
    )
    LaunchedEffect(jump) {
        val index = jump ?: return@LaunchedEffect
        withFrameNanos { }
        scroll.scrollTo(offsets[index])
        targets[index].requestFocusSafely()
        jump = null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 500.dp)
            .navigationVerticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.fillMaxWidth().focusRequester(targets[0]).onGloballyPositioned {
            offsets[0] = it.positionInParent().y.toInt()
        }) {
            InterfaceAndCatalogSettings(
                settings = settings,
                onOpenChildDialog = onOpenChildDialog,
            )
        }
        Box(Modifier.fillMaxWidth().focusRequester(targets[1]).onGloballyPositioned {
            offsets[1] = it.positionInParent().y.toInt()
        }) {
            PlayerSettings(
                settings = settings,
                displayModeMatchingAvailable = displayModeMatchingAvailable,
                onSettingsChange = onSettingsChange,
                onOpenChildDialog = onOpenChildDialog,
            )
        }
        Box(Modifier.fillMaxWidth().focusRequester(targets[2]).onGloballyPositioned {
            offsets[2] = it.positionInParent().y.toInt()
        }) {
            DownloadAndStorageSettings(
                settings = settings,
                offlineEntries = offlineEntries,
                appContentCacheSizeText = appContentCacheSizeText,
                onSettingsChange = onSettingsChange,
                onOpenChildDialog = onOpenChildDialog,
            )
        }
        Box(Modifier.fillMaxWidth().focusRequester(targets[3]).onGloballyPositioned {
            offsets[3] = it.positionInParent().y.toInt()
        }) {
            ViewingStatusSettings(settings, onSettingsChange)
        }
        Box(Modifier.fillMaxWidth().focusRequester(targets[4]).onGloballyPositioned {
            offsets[4] = it.positionInParent().y.toInt()
        }) {
            NotificationSettings(settings, onSettingsChange)
        }
        Box(Modifier.fillMaxWidth().focusRequester(targets[5]).onGloballyPositioned {
            offsets[5] = it.positionInParent().y.toInt()
        }) {
            NetworkAndUpdateSettings(
                settings = settings,
                onSettingsChange = onSettingsChange,
                onOpenChildDialog = onOpenChildDialog,
                onCheckForUpdates = onCheckForUpdates,
            )
        }
    }
}

@Composable
private fun InterfaceAndCatalogSettings(
    settings: AppSettings,
    onOpenChildDialog: (SettingsChildDialog) -> Unit,
) {
    SettingsGroup(title = uiText(UiStringKey.SettingsInterfaceAndCatalog)) {
        SettingsActionRow(
            title = uiText(UiStringKey.AppAndContentLanguage),
            value = settings.contentLanguage.localizedTitle(),
            onClick = { onOpenChildDialog(SettingsChildDialog.Language) },
            isPicker = true,
        )
        SettingsActionRow(
            title = uiText(UiStringKey.CardSize),
            value = settings.posterCardSize.localizedTitle(),
            onClick = { onOpenChildDialog(SettingsChildDialog.CardSize) },
            isPicker = true,
        )
        SettingsActionRow(
            title = uiText(UiStringKey.InterfaceScale),
            value = settings.interfaceScale.title,
            onClick = { onOpenChildDialog(SettingsChildDialog.InterfaceScale) },
            isPicker = true,
        )
    }
}

@Composable
private fun PlayerSettings(
    settings: AppSettings,
    displayModeMatchingAvailable: Boolean,
    onSettingsChange: (AppSettings) -> Unit,
    onOpenChildDialog: (SettingsChildDialog) -> Unit,
) {
    SettingsGroup(title = uiText(UiStringKey.SettingsPlayer)) {
        SettingsActionRow(
            title = uiText(UiStringKey.DefaultQuality),
            value = settings.defaultQuality.localizedTitle(),
            onClick = { onOpenChildDialog(SettingsChildDialog.Quality) },
            isPicker = true,
        )
        SettingsActionRow(
            title = uiText(UiStringKey.Decoder),
            value = settings.decoderMode.localizedTitle(),
            onClick = { onOpenChildDialog(SettingsChildDialog.Decoder) },
            isPicker = true,
        )
        SettingsActionRow(
            title = uiText(UiStringKey.BufferSize),
            value = settings.playerBufferPreset.localizedTitle(),
            onClick = { onOpenChildDialog(SettingsChildDialog.Buffer) },
            isPicker = true,
        )
        if (displayModeMatchingAvailable) {
            SettingsSwitchRow(
                title = uiText(UiStringKey.MatchDisplayToVideo),
                checked = settings.matchDisplayModeToVideo,
                onCheckedChange = { onSettingsChange(settings.copy(matchDisplayModeToVideo = it)) },
            )
        }
        SettingsSwitchRow(
            title = uiText(UiStringKey.SkipOPED),
            checked = settings.skipOpeningsAndEndings,
            onCheckedChange = { onSettingsChange(settings.copy(skipOpeningsAndEndings = it)) },
        )
        SettingsSwitchRow(
            title = uiText(UiStringKey.AutoplayNextEpisode),
            checked = settings.autoplayNextEpisode,
            onCheckedChange = { onSettingsChange(settings.copy(autoplayNextEpisode = it)) },
        )
    }
}

@Composable
private fun DownloadAndStorageSettings(
    settings: AppSettings,
    offlineEntries: LoadState<List<OfflineAnimeEntry>>,
    appContentCacheSizeText: String,
    onSettingsChange: (AppSettings) -> Unit,
    onOpenChildDialog: (SettingsChildDialog) -> Unit,
) {
    SettingsGroup(title = uiText(UiStringKey.SettingsDownloadsAndStorage)) {
        SettingsActionRow(
            title = uiText(UiStringKey.DownloadedEpisodes),
            value = offlineEntries.offlineSummary(),
            onClick = { onOpenChildDialog(SettingsChildDialog.OfflineDownloads) },
        )
        SettingsSliderRow(
            title = uiText(UiStringKey.DownloadThreads),
            value = settings.downloadParallelism,
            valueRange = 1..MAX_DOWNLOAD_PARALLELISM,
            onValueChange = { onSettingsChange(settings.copy(downloadParallelism = it)) },
        )
        val speedUnit = uiText(UiStringKey.DownloadSpeedMegabytesPerSecond)
        SettingsSliderRow(
            title = uiText(UiStringKey.DownloadSpeedLimit),
            value = settings.downloadSpeedLimitMegabytesPerSecond,
            valueRange = MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND..MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
            valueText = { "$it $speedUnit" },
            onValueChange = {
                onSettingsChange(settings.copy(downloadSpeedLimitMegabytesPerSecond = it))
            },
        )
        SettingsSwitchRow(
            title = uiText(UiStringKey.DownloadOverMobileData),
            checked = settings.allowMeteredDownloads,
            onCheckedChange = { onSettingsChange(settings.copy(allowMeteredDownloads = it)) },
        )
        SettingsActionRow(
            title = uiText(R.string.preview_clear_data),
            value = uiText(UiStringKey.CacheSize, appContentCacheSizeText),
            onClick = { onOpenChildDialog(SettingsChildDialog.ClearCache) },
        )
    }
}

@Composable
private fun ViewingStatusSettings(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
) {
    SettingsGroup(title = uiText(UiStringKey.SettingsViewingStatuses)) {
        SettingsSwitchRow(
            title = uiText(UiStringKey.MarkAsWatchingOnPlayback),
            checked = settings.autoMarkWatchingOnPlayback,
            onCheckedChange = { onSettingsChange(settings.copy(autoMarkWatchingOnPlayback = it)) },
        )
        SettingsSwitchRow(
            title = uiText(UiStringKey.MarkAsWatchedAfterFinalEpisode),
            checked = settings.autoMarkWatchedOnCompletedFinalEpisode,
            onCheckedChange = {
                onSettingsChange(settings.copy(autoMarkWatchedOnCompletedFinalEpisode = it))
            },
        )
    }
}

@Composable
private fun NotificationSettings(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
) {
    SettingsGroup(title = uiText(UiStringKey.Notifications)) {
        SettingsSwitchRow(
            title = uiText(UiStringKey.AppNotifications),
            checked = settings.notificationsEnabled,
            onCheckedChange = { onSettingsChange(settings.copy(notificationsEnabled = it)) },
        )
    }
}

@Composable
private fun NetworkAndUpdateSettings(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
    onOpenChildDialog: (SettingsChildDialog) -> Unit,
    onCheckForUpdates: () -> Unit,
) {
    SettingsGroup(title = uiText(UiStringKey.SettingsNetworkAndUpdates)) {
        SettingsActionRow(
            title = uiText(UiStringKey.SiteDomains),
            value = "${settings.siteDomains.size} ${uiText(UiStringKey.Domains)}",
            onClick = { onOpenChildDialog(SettingsChildDialog.Domains) },
        )
        if (BuildConfig.UI_PREVIEW) {
            Text("YummyDroid Preview · ${BuildConfig.VERSION_NAME}", modifier = Modifier.padding(12.dp))
        } else SettingsVersionRow(
            version = "${BuildConfig.VERSION_NAME} ${BuildConfig.BUILD_TYPE}",
            autoCheckUpdates = settings.autoCheckUpdates,
            onAutoCheckUpdatesChange = { onSettingsChange(settings.copy(autoCheckUpdates = it)) },
            onCheckForUpdates = {
                onOpenChildDialog(SettingsChildDialog.Update)
                onCheckForUpdates()
            },
        )
    }
}

@Composable
internal fun SettingsChildDialogHost(
    childDialog: SettingsChildDialog?,
    settings: AppSettings,
    offlineEntries: LoadState<List<OfflineAnimeEntry>>,
    updateState: LoadState<AppUpdateInfo?>,
    onSettingsChange: (AppSettings) -> Unit,
    onDeleteOfflineVideo: (Long, Long, String?) -> Unit,
    onDeleteOfflineAnime: (Long) -> Unit,
    onRefreshOfflineDownloads: () -> Unit,
    onClearAppContentCache: () -> Unit,
    onCheckForUpdates: () -> Unit,
    onDismiss: () -> Unit,
    siteBaseUrl: String? = null,
) {
    val context = LocalContext.current
    when (childDialog) {
        SettingsChildDialog.ClearCache -> ClearCacheDialog(onClearAppContentCache, onDismiss)
        SettingsChildDialog.Update -> UpdateCheckDialog(
            updateState = updateState,
            onInstallUpdate = { info ->
                onDismiss()
                UpdateDownloadService.start(context, info.apkUrl, info.version)
            },
            onRetry = onCheckForUpdates,
            onDismiss = onDismiss,
        )
        SettingsChildDialog.Quality -> SettingsPickerDialog(
            title = uiText(UiStringKey.DefaultQuality),
            options = PreferredQuality.entries,
            selected = settings.defaultQuality,
            optionTitle = { it.localizedTitle() },
            onSelected = {
                onSettingsChange(settings.copy(defaultQuality = it))
            },
            onDismiss = onDismiss,
        )
        SettingsChildDialog.Decoder -> SettingsPickerDialog(
            title = uiText(UiStringKey.Decoder),
            options = PlayerDecoderMode.entries,
            selected = settings.decoderMode,
            optionTitle = { it.localizedTitle() },
            onSelected = {
                onSettingsChange(settings.copy(decoderMode = it))
            },
            onDismiss = onDismiss,
        )
        SettingsChildDialog.Buffer -> SettingsPickerDialog(
            title = uiText(UiStringKey.BufferSize),
            options = PlayerBufferPreset.entries,
            selected = settings.playerBufferPreset,
            optionTitle = { it.localizedTitle() },
            onSelected = {
                onSettingsChange(settings.copy(playerBufferPreset = it))
            },
            onDismiss = onDismiss,
        )
        SettingsChildDialog.CardSize -> SettingsPickerDialog(
            title = uiText(UiStringKey.CardSize),
            options = PosterCardSize.entries,
            selected = settings.posterCardSize,
            optionTitle = { it.localizedTitle() },
            onSelected = {
                onSettingsChange(settings.copy(posterCardSize = it))
            },
            onDismiss = onDismiss,
        )
        SettingsChildDialog.InterfaceScale -> InterfaceScaleDialog(
            scale = settings.interfaceScale,
            onApply = { scale ->
                onSettingsChange(settings.copy(interfaceScale = scale))
                onDismiss()
            },
            onDismiss = onDismiss,
        )
        SettingsChildDialog.Language -> SettingsPickerDialog(
            title = uiText(UiStringKey.AppAndContentLanguage),
            options = ContentLanguage.entries,
            selected = settings.contentLanguage,
            optionTitle = { it.localizedTitle() },
            onSelected = {
                onSettingsChange(settings.copy(contentLanguage = it))
            },
            onDismiss = onDismiss,
        )
        SettingsChildDialog.Domains -> SettingsDomainsDialog(
            siteBaseUrl = siteBaseUrl,
            settings = settings,
            onSettingsChange = onSettingsChange,
            onDismiss = onDismiss,
        )
        SettingsChildDialog.OfflineDownloads -> OfflineDownloadsDialog(
            entriesState = offlineEntries,
            onDeleteVideo = onDeleteOfflineVideo,
            onDeleteAnime = onDeleteOfflineAnime,
            onRetry = onRefreshOfflineDownloads,
            onDismiss = onDismiss,
        )
        null -> Unit
    }
}

@Composable
private fun ClearCacheDialog(
    onClearAppContentCache: () -> Unit,
    onDismiss: () -> Unit,
) {
    ShelfDialog(
        icon = Icons.Default.DeleteOutline,
        maxPanelWidth = 440.dp,
        scrollBody = true,
        onDismissRequest = onDismiss,
        title = { Text(uiText(R.string.preview_clear_data)) },
        text = {
            Text(uiText(UiStringKey.DownloadedEpisodesCachedAnimeCardsAndLocalPlaybackProgressWillBeDeletedAccountAn))
        },
        confirmButton = {
            DialogActionRow {
                DialogActionButton(text = uiText(UiStringKey.Cancel), onClick = onDismiss)
                DialogActionButton(
                    text = uiText(R.string.preview_delete_data),
                    primary = false,
                    onClick = {
                        onDismiss()
                        onClearAppContentCache()
                    },
                )
            }
        },
    )
}

// SettingsPickerDialog
internal fun <T> selectSettingsPickerOption(
    option: T,
    onSelected: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    onSelected(option)
    onDismiss()
}

@Composable
internal fun <T> SettingsPickerDialog(
    title: String,
    options: List<T>,
    selected: T,
    optionTitle: @Composable (T) -> String,
    onSelected: (T) -> Unit,
    onDismiss: () -> Unit,
    optionIcon: (@Composable (T) -> Unit)? = null,
    compact: Boolean = false,
) {
    val rowHeight = if (compact && LocalContext.current.isTelevisionDevice()) 40.dp else YummySizes.tabHeight
    val listState = androidx.compose.foundation.lazy.rememberLazyListState(initialFirstVisibleItemIndex = options.indexOf(selected).coerceAtLeast(0))
    ShelfDialog(
        icon = Icons.Default.Tune,
        maxPanelWidth = if (compact) 288.dp else 480.dp,
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(
                state = listState,
                modifier = Modifier.navigationScrollRegion(listState)
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else YummySpacing.xs),
            ) {
                items(options, key = { it.toString() }) { option ->
                    val shape = YummyRadii.smallShape
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = rowHeight)
                            .semantics { role = Role.RadioButton; this.selected = option == selected }
                            .navigationEntryFocus(option == selected, option)
                            .then(
                                if (compact && option == selected) Modifier.background(
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), shape,
                                ) else Modifier,
                            )
                            .dpadClickable(shape) {
                                selectSettingsPickerOption(option, onSelected, onDismiss)
                            }
                            .padding(horizontal = YummySpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
                    ) {
                        if (optionIcon == null) {
                            RadioButton(selected = option == selected, onClick = null)
                        } else {
                            optionIcon(option)
                        }
                        Text(
                            text = optionTitle(option),
                            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        if (optionIcon != null && option == selected) {
                            Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        },
        confirmButton = if (compact) null else ({
            DialogActionRow {
                DialogActionButton(
                    text = uiText(UiStringKey.Close),
                    primary = true,
                    onClick = onDismiss,
                )
            }
        }),
    )
}

// SettingsRootDialog
@Composable
internal fun SettingsVersionRow(
    version: String,
    autoCheckUpdates: Boolean,
    onAutoCheckUpdatesChange: (Boolean) -> Unit,
    onCheckForUpdates: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(YummySpacing.sm),
    ) {
        SettingsSwitchRow(
            title = uiText(UiStringKey.CheckUpdatesOnStartup),
            checked = autoCheckUpdates,
            onCheckedChange = onAutoCheckUpdatesChange,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = YummySpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = uiText(UiStringKey.Version),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = version,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            DialogActionButton(
                text = uiText(UiStringKey.Check),
                onClick = onCheckForUpdates,
            )
        }
    }
}

@Composable
internal fun SettingsDialog(
    settings: AppSettings,
    offlineEntries: LoadState<List<OfflineAnimeEntry>>,
    appContentCacheSizeBytes: Long,
    updateState: LoadState<AppUpdateInfo?>,
    onSettingsChange: (AppSettings) -> Unit,
    onDeleteOfflineVideo: (Long, Long, String?) -> Unit,
    onDeleteOfflineAnime: (Long) -> Unit,
    onRefreshOfflineDownloads: () -> Unit,
    onClearAppContentCache: () -> Unit,
    onCheckForUpdates: () -> Unit,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    onDismiss: () -> Unit,
    siteBaseUrl: String? = null,
) {
    val context = LocalContext.current
    var childDialog by remember { mutableStateOf<SettingsChildDialog?>(null) }
    val displayModeMatchingAvailable = remember(context) { context.supportsDisplayModeMatching() }
    val appContentCacheSizeText = localizedByteSize(appContentCacheSizeBytes)
    SettingsChildDialogInputEffect(
        childDialog = childDialog,
        onDismissChildDialog = { childDialog = null },
        onRegisterModalInputActionHandler = onRegisterModalInputActionHandler,
    )

    var sectionsRequest by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    ShelfDialog(
        icon = Icons.Default.Settings,
        maxPanelWidth = 600.dp,
        onDismissRequest = onDismiss,
        title = { Text(uiText(UiStringKey.Settings)) },
        text = {
            SettingsDialogContent(
                sectionsRequest = sectionsRequest,
                settings = settings,
                offlineEntries = offlineEntries,
                appContentCacheSizeText = appContentCacheSizeText,
                displayModeMatchingAvailable = displayModeMatchingAvailable,
                onSettingsChange = onSettingsChange,
                onOpenChildDialog = { dialog -> childDialog = dialog },
                onCheckForUpdates = onCheckForUpdates,
            )
        },
        confirmButton = {
            DialogActionRow {
                DialogActionIconButton(
                    icon = Icons.AutoMirrored.Filled.FormatListBulleted,
                    label = uiText(R.string.ux_sections),
                    onClick = { sectionsRequest++ },
                )
                DialogActionButton(
                    text = uiText(UiStringKey.Done),
                    primary = true,
                    onClick = onDismiss,
                )
            }
        },
    )

    SettingsChildDialogHost(
        siteBaseUrl = siteBaseUrl,
        childDialog = childDialog,
        settings = settings,
        offlineEntries = offlineEntries,
        updateState = updateState,
        onSettingsChange = onSettingsChange,
        onDeleteOfflineVideo = onDeleteOfflineVideo,
        onDeleteOfflineAnime = onDeleteOfflineAnime,
        onRefreshOfflineDownloads = onRefreshOfflineDownloads,
        onClearAppContentCache = onClearAppContentCache,
        onCheckForUpdates = onCheckForUpdates,
        onDismiss = { childDialog = null },
    )
}

@Composable
private fun SettingsChildDialogInputEffect(
    childDialog: SettingsChildDialog?,
    onDismissChildDialog: () -> Unit,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
) {
    val inputActionHandler by rememberUpdatedState { action: InputAction ->
        if (!shouldCloseSettingsChildDialog(action, childDialog)) {
            false
        } else {
            onDismissChildDialog()
            true
        }
    }
    DisposableEffect(childDialog, onRegisterModalInputActionHandler) {
        if (childDialog != null) {
            onRegisterModalInputActionHandler(inputActionHandler)
        } else {
            onRegisterModalInputActionHandler(null)
        }
        onDispose { onRegisterModalInputActionHandler(null) }
    }
}

@Composable
internal fun InterfaceScaleDialog(
    scale: InterfaceScale,
    onApply: (InterfaceScale) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedPercent by remember(scale.percent) {
        mutableIntStateOf(InterfaceScale.fromPercent(scale.percent).percent)
    }

    ShelfDialog(
        icon = Icons.Default.AspectRatio,
        maxPanelWidth = 460.dp,
        onDismissRequest = onDismiss,
        title = { Text(uiText(UiStringKey.InterfaceScale)) },
        text = {
            SettingsSliderRow(
                title = null,
                value = selectedPercent,
                valueRange = MIN_INTERFACE_SCALE_PERCENT..MAX_INTERFACE_SCALE_PERCENT,
                valueStep = INTERFACE_SCALE_STEP_PERCENT,
                valueText = { "$it%" },
                onValueChange = { selectedPercent = it },
            )
        },
        confirmButton = {
            DialogActionRow {
                DialogActionButton(text = uiText(UiStringKey.Cancel), onClick = onDismiss)
                DialogActionButton(
                    text = uiText(UiStringKey.Apply),
                    primary = true,
                    onClick = { onApply(InterfaceScale.fromPercent(selectedPercent)) },
                )
            }
        },
    )
}

// SettingsSliderRow
@Composable
internal fun SettingsSliderRow(
    title: String?,
    value: Int,
    valueRange: IntRange,
    valueStep: Int = 1,
    valueText: (Int) -> String = { it.toString() },
    onValueChange: (Int) -> Unit,
) {
    val controller = LocalAppNavigationController.current
    val coercedValue = normalizeSliderValue(value, valueRange, valueStep)
    val shape = YummyRadii.smallShape
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(shape, enabled = false),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SettingsSliderLabels(
                title = title,
                value = valueText(coercedValue),
            )
            SettingsSliderControl(
                value = coercedValue,
                valueRange = valueRange,
                valueStep = valueStep,
                onValueChange = onValueChange,
                onMoveFocus = { controller.moveFocusedControl(if (it == FocusDirection.Up) VisualGridDirection.Up else VisualGridDirection.Down) },
            )
        }
    }
}

@Composable
private fun SettingsSliderLabels(
    title: String?,
    value: String,
) {
    if (title == null) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(YummySpacing.md),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun SettingsSliderControl(
    value: Int,
    valueRange: IntRange,
    valueStep: Int,
    onValueChange: (Int) -> Unit,
    onMoveFocus: (FocusDirection) -> Boolean,
) {
    val slider = remember(valueRange, valueStep) {
        SliderState(
            value.toFloat(),
            sliderStepCount(valueRange, valueStep),
            valueRange.first.toFloat()..valueRange.last.toFloat(),
        )
    }
    androidx.compose.runtime.SideEffect {
        if (slider.value != value.toFloat()) slider.value = value.toFloat()
    }
    Slider(
        state = slider,
        onValueChange = { raw ->
            onValueChange(normalizeSliderValue(raw.roundToInt(), valueRange, valueStep))
        },
        colors = SliderDefaults.colors(
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent,
            inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .navigationFocusTarget()
            .navigationKeyPolicy { event ->
                handleSettingsSliderKeyEvent(
                    event = event,
                    value = value,
                    valueRange = valueRange,
                    valueStep = valueStep,
                    onValueChange = onValueChange,
                    onMoveFocus = onMoveFocus,
                )
            },
    )
}

private fun handleSettingsSliderKeyEvent(
    event: KeyEvent,
    value: Int,
    valueRange: IntRange,
    valueStep: Int,
    onValueChange: (Int) -> Unit,
    onMoveFocus: (FocusDirection) -> Boolean,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    return when (event.key) {
        Key.DirectionLeft -> {
            onValueChange(normalizeSliderValue(value - valueStep, valueRange, valueStep))
            true
        }
        Key.DirectionRight -> {
            onValueChange(normalizeSliderValue(value + valueStep, valueRange, valueStep))
            true
        }
        Key.DirectionUp -> {
            onMoveFocus(FocusDirection.Up)
        }
        Key.DirectionDown -> {
            onMoveFocus(FocusDirection.Down)
        }
        else -> false
    }
}

internal fun normalizeSliderValue(value: Int, valueRange: IntRange, valueStep: Int): Int {
    require(!valueRange.isEmpty()) { "valueRange must not be empty" }
    require(valueStep > 0) { "valueStep must be positive" }
    require((valueRange.last - valueRange.first) % valueStep == 0) {
        "valueStep must divide valueRange evenly"
    }
    val clamped = value.coerceIn(valueRange.first, valueRange.last)
    val stepOffset = clamped - valueRange.first
    val normalizedStep = (stepOffset + valueStep / 2) / valueStep
    return valueRange.first + normalizedStep * valueStep
}

internal fun sliderStepCount(valueRange: IntRange, valueStep: Int): Int {
    normalizeSliderValue(valueRange.first, valueRange, valueStep)
    return ((valueRange.last - valueRange.first) / valueStep - 1).coerceAtLeast(0)
}

internal val LocalVerifiedSite = androidx.compose.runtime.staticCompositionLocalOf<kotlinx.coroutines.flow.StateFlow<Pair<String, Long>?>?> { null }

// SettingsDomainsDialog
@Composable
internal fun SettingsDomainsDialog(
    settings: AppSettings,
    onSettingsChange: (AppSettings) -> Unit,
    onDismiss: () -> Unit,
    siteBaseUrl: String? = null,
) {
    var pending by remember(settings.siteDomains) { mutableStateOf<String?>(null) }
    pending?.let { domain ->
        val reset = domain.isEmpty()
        ConfirmActionDialog(
            uiText(if (reset) R.string.ux_reset_domains else R.string.ui_remove_domain),
            if (reset) uiText(R.string.ux_reset_domains_body) else domain.domainDisplayTitle(),
            uiText(if (reset) UiStringKey.Reset else UiStringKey.Delete),
            { pending = null },
            { onSettingsChange(settings.copy(siteDomains = if (reset) SiteDomainResolver.DEFAULT_SITE_DOMAINS else settings.siteDomains - domain)) },
        )
    }
    var newDomain by remember(settings.siteDomains) { mutableStateOf("") }
    var domainError by remember(settings.siteDomains) { mutableStateOf<String?>(null) }
    val invalidDomainText = uiText(UiStringKey.InvalidDomain)
    val duplicateDomainText = uiText(UiStringKey.DomainIsAlreadyInTheList)

    ShelfDialog(
        icon = Icons.Default.Language,
        maxPanelWidth = 600.dp,
        onDismissRequest = onDismiss,
        title = { Text("${uiText(UiStringKey.SiteDomains)} (${settings.siteDomains.size})") },
        text = {
            SettingsDomainsContent(
                siteBaseUrl = siteBaseUrl,
                domains = settings.siteDomains,
                newDomain = newDomain,
                domainError = domainError,
                onDomainChange = {
                    newDomain = it
                    domainError = null
                },
                onRemoveDomain = { domain ->
                    pending = domain
                },
            )
        },
        confirmButton = {
            SettingsDomainsActions(
                onReset = {
                    pending = ""
                },
                onDismiss = onDismiss,
                onAdd = {
                    val added = addSettingsDomain(
                        rawDomain = newDomain,
                        settings = settings,
                        invalidDomainText = invalidDomainText,
                        duplicateDomainText = duplicateDomainText,
                        onSettingsChange = onSettingsChange,
                        onError = { domainError = it },
                    )
                    if (added) {
                        newDomain = ""
                        domainError = null
                    }
                },
            )
        },
    )
}

@Composable
private fun SettingsDomainsContent(
    siteBaseUrl: String?,
    domains: List<String>,
    newDomain: String,
    domainError: String?,
    onDomainChange: (String) -> Unit,
    onRemoveDomain: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val navigationScrollState = androidx.compose.foundation.lazy.rememberLazyListState()
        LazyColumn(
            state = navigationScrollState,
            modifier = Modifier.weight(1f, fill = false)
                .navigationScrollRegion(navigationScrollState)
                .fillMaxWidth()
                .heightIn(max = 360.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item(key = "site-status") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    siteBaseUrl?.takeIf { url -> domains.any { it.trimEnd('/') == url.trimEnd('/') } }?.let {
                        Text(uiText(R.string.ux_current_site, it.domainDisplayTitle()), color = MaterialTheme.colorScheme.primary)
                    }
                    LocalVerifiedSite.current?.collectAsState()?.value?.let { (url, time) ->
                        if (domains.any { it.trimEnd('/') == url.trimEnd('/') }) {
                            val formatted = java.text.DateFormat.getDateTimeInstance(
                                java.text.DateFormat.SHORT, java.text.DateFormat.SHORT, LocalUiLanguage.current.uiLocale(),
                            ).format(java.util.Date(time))
                            Text(uiText(R.string.ux_checked_domain, url.domainDisplayTitle(), formatted),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(uiText(R.string.ux_automatic_site), style = MaterialTheme.typography.bodySmall)
                }
            }
            items(domains, key = { it }) { domain ->
                SettingsDomainRow(
                    domain = domain,
                    canRemove = domains.size > 1,
                    onRemove = { onRemoveDomain(domain) },
                )
            }
        }
        SettingsDomainInput(newDomain, domainError, onDomainChange)
    }
}

@Composable
private fun SettingsDomainRow(
    domain: String,
    canRemove: Boolean,
    onRemove: () -> Unit,
) {
    Surface(
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Row),
        shape = YummyRadii.smallShape,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = domain.domainDisplayTitle(),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (domain !in SiteDomainResolver.DEFAULT_SITE_DOMAINS) {
                Text(uiText(R.string.ux_manual_domain), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(0.65f))
            }
            IconButton(
                enabled = canRemove,
                onClick = onRemove,
                modifier = Modifier
                    .size(40.dp)
                    .focusRing(RoundedCornerShape(8.dp), enabled = canRemove),
            ) {
                Icon(Icons.Default.Close, contentDescription = uiText(UiStringKey.RemoveDomain))
            }
        }
    }
}

@Composable
private fun SettingsDomainInput(
    value: String,
    error: String?,
    onValueChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        label = { Text(uiText(UiStringKey.NewDomain)) },
        isError = error != null,
        supportingText = error?.let { message -> { Text(message) } },
        modifier = Modifier.navigationFocusTarget(textInput = true)
            .fillMaxWidth()
            .padding(1.dp),
    )
}

@Composable
private fun SettingsDomainsActions(
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
) {
    DialogActionRow {
        val button = Modifier.weight(1f)
        DialogActionButton(text = uiText(UiStringKey.Reset), onClick = onReset, modifier = button, compact = true)
        DialogActionButton(text = uiText(UiStringKey.Close), onClick = onDismiss, modifier = button, compact = true)
        DialogActionButton(text = uiText(UiStringKey.Add), primary = true, onClick = onAdd, modifier = button, compact = true)
    }
}

private fun addSettingsDomain(
    rawDomain: String,
    settings: AppSettings,
    invalidDomainText: String,
    duplicateDomainText: String,
    onSettingsChange: (AppSettings) -> Unit,
    onError: (String) -> Unit,
): Boolean {
    val normalized = normalizeSiteBaseUrl(rawDomain)
    if (normalized == null) {
        onError(invalidDomainText)
        return false
    }
    val duplicate = settings.siteDomains.any { domain ->
        domain.trimEnd('/').equals(normalized.trimEnd('/'), ignoreCase = true)
    }
    if (duplicate) {
        onError(duplicateDomainText)
        return false
    }
    onSettingsChange(
        settings.copy(siteDomains = (settings.siteDomains + normalized).normalizedSiteBaseUrls()),
    )
    return true
}

internal fun String.domainDisplayTitle(): String {
    return removePrefix("https://")
        .removePrefix("http://")
        .trimEnd('/')
}

// SettingsUpdateDialog
@Composable
internal fun UpdateCheckDialog(
    updateState: LoadState<AppUpdateInfo?>,
    onInstallUpdate: (AppUpdateInfo) -> Unit,
    onRetry: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    ShelfDialog(
        icon = Icons.Default.SystemUpdate,
        maxPanelWidth = 480.dp,
        scrollBody = true,
        onDismissRequest = onDismiss,
        title = { Text(uiText(UiStringKey.Updates)) },
        text = { UpdateCheckContent(updateState) },
        confirmButton = { UpdateCheckActions(updateState, onInstallUpdate, onRetry, onDismiss) },
    )
}

@Composable
private fun UpdateCheckContent(updateState: LoadState<AppUpdateInfo?>) {
    when (updateState) {
        LoadState.Loading -> LoadingPane(Modifier.height(120.dp))
        is LoadState.Error -> InlineErrorMessage(message = updateState.message)
        is LoadState.Ready -> UpdateCheckReadyContent(updateState.data)
    }
}

@Composable
private fun UpdateCheckReadyContent(info: AppUpdateInfo?) {
    if (info == null) {
        Text(uiText(UiStringKey.TheUpdateCheckHasNotBeenRunYet))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val title = info.title.ifBlank { "YummyDroid ${info.version}" }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .navigationVerticalScroll(rememberScrollState()),
        ) {
            Text(
                text = info.body.releaseNotesDisplayText().ifBlank { uiText(UiStringKey.NoReleaseNotesYet) },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun UpdateCheckActions(
    updateState: LoadState<AppUpdateInfo?>,
    onInstallUpdate: (AppUpdateInfo) -> Unit,
    onRetry: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val info = updateState.readyDataOrNull()
    DialogActionRow {
        DialogActionButton(text = uiText(UiStringKey.Close), onClick = onDismiss)
        if (updateState is LoadState.Error && onRetry != null) {
            DialogActionButton(
                text = uiText(UiStringKey.Retry),
                primary = true,
                onClick = onRetry,
            )
        } else if (info?.apkUrl?.isNotBlank() == true && info.isNewerThanInstalled()) {
            DialogActionButton(
                text = uiText(UiStringKey.Download),
                primary = true,
                onClick = { onInstallUpdate(info) },
            )
        }
    }
}

internal fun AppUpdateInfo.isNewerThanInstalled(): Boolean {
    return isNewerThanVersion(BuildConfig.VERSION_NAME)
}
