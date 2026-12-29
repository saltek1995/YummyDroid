package me.yummydroid.app.ui

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.yummydroid.app.BuildConfig
import me.yummydroid.app.InputAction
import me.yummydroid.app.supportsTvHomePrograms
import me.yummydroid.app.LoadState
import me.yummydroid.app.R
import me.yummydroid.app.UpdateCheck
import me.yummydroid.app.UpdateDownloadService
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.OfflineAnimeEntry
import me.yummydroid.app.data.SiteDomainResolver
import me.yummydroid.app.data.normalizeSiteBaseUrl
import me.yummydroid.app.data.normalizedSiteBaseUrls
import me.yummydroid.app.prepareTvChannelAccess
import me.yummydroid.app.refreshTvChannel
import me.yummydroid.app.ui.components.focusRing
import me.yummydroid.app.ui.theme.YummyRadii
import me.yummydroid.app.ui.theme.YummySizes
import me.yummydroid.app.ui.theme.YummySpacing
import me.yummydroid.app.ui.theme.YummySurfaceRole
import me.yummydroid.app.ui.theme.yummySurfaceColor
import me.yummydroid.app.ui.theme.yummySurfaceContentColor

// SettingsDialogSections
internal fun shouldCloseSettingsChildDialog(
    action: InputAction,
    childDialog: SettingsChildDialog?,
    choosingSection: Boolean = false,
): Boolean = action == InputAction.Back && (childDialog != null || choosingSection)

@Composable
internal fun androidSettingsMenu(
    settings: AppSettings,
    offlineEntries: LoadState<List<OfflineAnimeEntry>>,
    appContentCacheSizeText: String,
    updateState: UpdateCheck,
    onSettingsChange: (AppSettings) -> Unit,
    onClearAppContentCache: () -> Unit,
    onCheckForUpdates: (() -> Unit)?,
    siteBaseUrl: String?,
    history: SettingsMenu.History? = null,
    onCloseUpdateCheck: () -> Unit = {},
): SettingsMenu {
    val context = LocalContext.current
    val supportsChannels = context.supportsTvHomePrograms()
    val displayModeMatchingAvailable = remember(context) { context.supportsDisplayModeMatching() }
    val client = settings.clientSettings(onSettingsChange)
    return SettingsMenu(
        client = client,
        history = history,
        appearance = SettingsMenu.Appearance(
            layout = client.layout.picker({ it.localizedTitle() }),
            historyAccess = { AppFunctionHistorySetting() },
        ),
        playback = SettingsMenu.Playback(
            decoder = client.decoder.picker({ it.localizedTitle() }),
            buffer = client.buffer.picker({ it.localizedTitle() }),
            subtitleStyle = SettingsEditor({
                "${settings.subtitleAppearance.foreground.localizedTitle()} · ${settings.subtitleAppearance.sizePercent}%"
            }) { _, dismiss ->
                SubtitleAppearanceDialog(
                    appearance = settings.subtitleAppearance,
                    onApply = {
                        client.subtitleStyle.change(it)
                        dismiss()
                    },
                    onDismiss = dismiss,
                )
            },
            displayMatching = if (displayModeMatchingAvailable) client.displayMatching else null,
        ),
        storage = SettingsMenu.Storage(
            downloaded = { offlineEntries.offlineSummary() },
            metered = client.metered,
            autoExport = { AutoExportSettings() },
            resumeVisibility = { rememberResumeVisibility() },
            clearData = SettingsMenu.ClearData(uiText(UiStringKey.CacheSize, appContentCacheSizeText), onClearAppContentCache),
            discussions = { rememberThreadStorage(LocalViewerId.current) },
        ),
        statuses = if (supportsChannels) client.statuses { TvChannelSetupAction() } else client.statuses(),
        notifications = client.notifications,
        application = SettingsMenu.Application(
            about = { dismiss, check ->
                AboutAppDialog(
                    autoCheckUpdates = client.automaticUpdates.value,
                    onAutoCheckChange = client.automaticUpdates.change,
                    onCheckForUpdates = check,
                    onDismiss = dismiss,
                )
            },
            updates = SettingsMenu.Updates(onCheckForUpdates) { dismiss, retry ->
                UpdateCheckDialog(
                    updateState = updateState,
                    onCloseManual = onCloseUpdateCheck,
                    formatNotes = String::releaseNotesDisplayText,
                    onInstallUpdate = { info ->
                        dismiss()
                        UpdateDownloadService.start(context, info)
                    },
                    onRetry = retry,
                    onDismiss = dismiss,
                )
            },
            version = if (BuildConfig.UI_PREVIEW) "YummyDroid Preview · ${BuildConfig.VERSION_NAME}"
                else "${uiText(UiStringKey.Version)} ${BuildConfig.VERSION_NAME} ${BuildConfig.BUILD_TYPE}",
            domains = SettingsEditor({ "${settings.siteDomains.size} ${uiText(UiStringKey.Domains)}" }) { _, dismiss ->
                SettingsDomainsDialog(
                    siteBaseUrl = siteBaseUrl,
                    settings = settings,
                    onSettingsChange = onSettingsChange,
                    onDismiss = dismiss,
                )
            },
            help = { HelpDialog(onDismiss = it) },
        ),
    )
}

@Composable
private fun TvChannelSetupAction() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(remember { StartActivityForResult() }) {
        pending = false
        refreshTvChannel()
    }
    val noRequest = uiText(R.string.tv_channel_no_request)
    val unavailable = uiText(R.string.tv_channel_unavailable)
    fun finish(message: String) {
        pending = false
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
    SettingsActionRow(
        title = uiText(R.string.tv_channel_add),
        value = uiText(if (pending) R.string.ui_loading else R.string.continue_widget_title),
        onClick = {
            if (!pending) {
                pending = true
                scope.launch {
                    try {
                        val intent = prepareTvChannelAccess(context)
                        if (intent == null) finish(noRequest) else launcher.launch(intent)
                    } catch (_: ActivityNotFoundException) {
                        finish(unavailable)
                    } catch (_: SecurityException) {
                        finish(unavailable)
                    }
                }
            }
        },
    )
}

// SettingsRootDialog
@Composable
internal fun SettingsDialog(
    settings: AppSettings,
    offlineEntries: LoadState<List<OfflineAnimeEntry>>,
    appContentCacheSizeBytes: Long,
    updateState: UpdateCheck,
    onSettingsChange: (AppSettings) -> Unit,
    onClearAppContentCache: () -> Unit,
    onCheckForUpdates: (() -> Unit)?,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
    onDismiss: () -> Unit,
    siteBaseUrl: String? = null,
    history: SettingsMenu.History? = null,
    onCloseUpdateCheck: () -> Unit = {},
) {
    val navigation = rememberSettingsNavigation(LocalViewerId.current)
    SettingsChildDialogInputEffect(
        childDialog = navigation.child,
        choosingSection = navigation.choosingSection,
        onDismissChildDialog = navigation::dismiss,
        onRegisterModalInputActionHandler = onRegisterModalInputActionHandler,
    )

    SettingsRoot(
        menu = androidSettingsMenu(
            history = history,
            settings = settings,
            offlineEntries = offlineEntries,
            appContentCacheSizeText = localizedByteSize(appContentCacheSizeBytes),
            updateState = updateState,
            onSettingsChange = onSettingsChange,
            onClearAppContentCache = onClearAppContentCache,
            onCheckForUpdates = onCheckForUpdates,
            onCloseUpdateCheck = onCloseUpdateCheck,
            siteBaseUrl = siteBaseUrl,
        ),
        navigation = navigation,
        onDismiss = onDismiss,
    )
}

@Composable
private fun SettingsChildDialogInputEffect(
    childDialog: SettingsChildDialog?,
    choosingSection: Boolean,
    onDismissChildDialog: () -> Unit,
    onRegisterModalInputActionHandler: (((InputAction) -> Boolean)?) -> Unit,
) {
    val inputActionHandler by rememberUpdatedState { action: InputAction ->
        if (!shouldCloseSettingsChildDialog(action, childDialog, choosingSection)) {
            false
        } else {
            onDismissChildDialog()
            true
        }
    }
    DisposableEffect(childDialog, choosingSection, onRegisterModalInputActionHandler) {
        if (childDialog != null || choosingSection) {
            onRegisterModalInputActionHandler(inputActionHandler)
        } else {
            onRegisterModalInputActionHandler(null)
        }
        onDispose { onRegisterModalInputActionHandler(null) }
    }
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
        maxPanelWidth = 600.dp,
        onDismissRequest = onDismiss,
        paneTitle = "${uiText(UiStringKey.SiteDomains)} (${settings.siteDomains.size})",
        text = {
            SettingsDomainsContent(
                phone = usePhoneLayout(settings.interfaceMode),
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
    phone: Boolean,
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
                    phone = phone,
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
    phone: Boolean,
    canRemove: Boolean,
    onRemove: () -> Unit,
) {
    val title = domain.domainDisplayTitle()
    val manual = domain !in SiteDomainResolver.DEFAULT_SITE_DOMAINS
    // On a phone the full 48 dp touch target includes the icon's four dp inset.
    val inset = if (phone) 0.dp else YummySpacing.xs
    Surface(
        color = yummySurfaceColor(YummySurfaceRole.Row),
        contentColor = yummySurfaceContentColor(YummySurfaceRole.Row),
        shape = YummyRadii.smallShape,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = YummySpacing.md, end = inset, top = inset, bottom = inset),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(YummySpacing.sm),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(YummySpacing.xxs)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (phone) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (phone && manual) {
                    Text(
                        uiText(R.string.ux_manual_domain),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (!phone && manual) {
                Text(uiText(R.string.ux_manual_domain), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(0.65f))
            }
            val remove = uiText(UiStringKey.RemoveDomain)
            val hint = if (phone) "$remove $title" else remove
            ActionHint(hint) {
                IconButton(
                    enabled = canRemove,
                    onClick = onRemove,
                    shape = YummyRadii.actionShape,
                    modifier = Modifier
                        .size(if (phone) YummySizes.actionSize else 40.dp)
                        .focusRing(YummyRadii.actionShape, enabled = canRemove),
                ) {
                    Icon(Icons.Default.Close, contentDescription = hint)
                }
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
        shape = YummyRadii.actionShape,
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
    onAdd: () -> Unit,
) {
    DialogActionRow {
        val button = Modifier.weight(1f)
        DialogActionButton(text = uiText(UiStringKey.Reset), onClick = onReset, modifier = button, compact = true)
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
