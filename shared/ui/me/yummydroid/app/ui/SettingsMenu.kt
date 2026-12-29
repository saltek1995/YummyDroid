package me.yummydroid.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.yummydroid.app.R
import me.yummydroid.app.ResumeVisibility
import me.yummydroid.app.data.CommentSnapshotStorage
import me.yummydroid.app.data.DOWNLOAD_PARALLELISM_RANGE
import me.yummydroid.app.data.MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND
import me.yummydroid.app.data.MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND
import me.yummydroid.app.data.SiteHistoryMode
import me.yummydroid.app.ui.theme.YummySpacing

internal class SettingsValue<T>(val value: T, val change: (T) -> Unit)
internal typealias SettingsToggle = SettingsValue<Boolean>

internal class SettingsChoices<T>(val value: T, val choices: List<T>, val change: (T) -> Unit)
internal class SettingsEditor(
    val summary: @Composable () -> String,
    val picker: Boolean = false,
    val dialog: @Composable (String, () -> Unit) -> Unit,
)

internal fun <T> SettingsChoices<T>.picker(
    label: @Composable (T) -> String,
    icon: (@Composable (T) -> Unit)? = null,
) = SettingsEditor(summary = { label(value) }, picker = true) { title, dismiss ->
    SettingsPickerDialog(title, choices, value, label, change, dismiss, optionIcon = icon)
}

// The host supplies current values, persistence and device-specific editors. A capability
// that is absent has neither a row nor a destination in the client.
internal class SettingsMenu(
    val client: ClientSettings,
    val appearance: Appearance = Appearance(),
    val playback: Playback,
    val storage: Storage,
    val application: Application,
    val history: History? = null,
    val statuses: Statuses? = null,
    val notifications: SettingsToggle? = null,
) {
    class Appearance(
        val layout: SettingsEditor? = null,
        val historyAccess: (@Composable () -> Unit)? = null,
    )

    class Playback(
        val decoder: SettingsEditor? = null,
        val buffer: SettingsEditor? = null,
        val subtitleStyle: SettingsEditor? = null,
        val subtitleSize: SettingsChoices<Double>? = null,
        val displayMatching: SettingsToggle? = null,
        val fullscreen: SettingsToggle? = null,
    )

    class Storage(
        val downloaded: (@Composable () -> String)? = null,
        val metered: SettingsToggle? = null,
        val autoExport: @Composable () -> Unit,
        val resumeVisibility: @Composable () -> ResumeVisibility,
        val clearData: ClearData? = null,
        val imageCache: ImageCache? = null,
        val discussions: @Composable () -> CommentSnapshotStorage,
    )

    class ClearData(val size: String, val clear: () -> Unit)
    class ImageCache(val size: suspend () -> String, val clear: suspend () -> Unit)
    class History(
        signedIn: Boolean,
        mode: SiteHistoryMode,
        onChange: suspend (SiteHistoryMode) -> Unit,
        val onClear: () -> Unit,
    ) {
        val site = if (signedIn) SiteHistory(mode, onChange) else null
    }

    class SiteHistory(mode: SiteHistoryMode, onChange: suspend (SiteHistoryMode) -> Unit) {
        val receive = mode.receive
        val send = mode.send
        val changeReceive: suspend (Boolean) -> Unit = { onChange(mode.withReceive(it)) }
        val changeSend: suspend (Boolean) -> Unit = { onChange(mode.withSend(it)) }
    }

    class Statuses(
        val watching: SettingsToggle,
        val watched: SettingsToggle,
        val watchNext: SettingsToggle? = null,
        val channel: SettingsToggle? = null,
        channelSetup: (@Composable () -> Unit)? = null,
    ) {
        val channelSetup: (@Composable () -> Unit)? = if (channel?.value == true) channelSetup else null
    }

    class Application(
        val about: @Composable (dismiss: () -> Unit, check: (() -> Unit)?) -> Unit,
        val version: String? = null,
        val domains: SettingsEditor? = null,
        val help: (@Composable (() -> Unit) -> Unit)? = null,
        val updates: Updates? = null,
    )

    class Updates(
        val check: (() -> Unit)?,
        val dialog: @Composable (dismiss: () -> Unit, retry: (() -> Unit)?) -> Unit,
    )

    fun sections() = buildList {
        add(SettingsSection.Interface)
        add(SettingsSection.Player)
        add(SettingsSection.EpisodeCompletion)
        add(SettingsSection.Storage)
        add(SettingsSection.Discussions)
        if (history != null) add(SettingsSection.History)
        if (statuses != null) add(SettingsSection.Statuses)
        if (notifications != null) add(SettingsSection.Notifications)
        add(if (application.domains != null) SettingsSection.Network else SettingsSection.Application)
    }
}

@Composable
internal fun SettingsRoot(
    menu: SettingsMenu,
    navigation: SettingsNavigationState,
    onDismiss: () -> Unit,
) {
    // Keep the list mounted under child dialogs to restore its scroll position and focus.
    ClientSectionPage(title = uiText(R.string.ui_settings), onBack = onDismiss) {
        SettingsNavigation(menu.sections(), navigation) { section, open ->
            menu.Section(section, open)
        }
    }
    menu.SettingsChildDialogHost(navigation.child, navigation::open, navigation::dismiss)
}

@Composable
private fun SettingsMenu.Section(section: SettingsSection, open: (SettingsChildDialog) -> Unit) {
    @Composable
    fun Entry(target: SettingsChildDialog) {
        val editor = editor(target) ?: return
        SettingsActionRow(editor.title, editor.field.summary(), { open(target) }, isPicker = editor.field.picker)
    }

    when (section) {
        SettingsSection.Interface -> SettingsGroup {
            Entry(SettingsChildDialog.UiLanguage)
            Entry(SettingsChildDialog.ContentLanguage)
            Entry(SettingsChildDialog.Appearance)
            Entry(SettingsChildDialog.InterfaceMode)
            Entry(SettingsChildDialog.HomeSectionOrder)
            HiddenContinueSettings(storage.resumeVisibility())
            Entry(SettingsChildDialog.DetailsSectionOrder)
            appearance.historyAccess?.invoke()
            Entry(SettingsChildDialog.CardSize)
            Entry(SettingsChildDialog.InterfaceScale)
        }
        SettingsSection.Player -> SettingsGroup {
            Entry(SettingsChildDialog.Quality)
            Entry(SettingsChildDialog.Decoder)
            Entry(SettingsChildDialog.Buffer)
            Entry(SettingsChildDialog.Speed)
            Entry(SettingsChildDialog.Seek)
            Entry(SettingsChildDialog.SubtitleAppearance)
            Entry(SettingsChildDialog.SubtitleSize)
            playback.displayMatching?.Switch(uiText(R.string.ui_match_display_to_video))
            Entry(SettingsChildDialog.PlaybackTiming)
            client.episodeKinds.Switch(uiText(R.string.episode_kinds_online), uiText(R.string.episode_kinds_service))
            playback.fullscreen?.Switch(uiText(R.string.settings_start_fullscreen))
        }
        SettingsSection.EpisodeCompletion -> SettingsGroup { client.completion() }
        SettingsSection.Storage -> SettingsGroup {
            storage.downloaded?.let { summary ->
                Text(
                    uiText(R.string.ui_downloaded_episodes) + " · " + summary(),
                    modifier = Modifier.padding(horizontal = YummySpacing.md, vertical = YummySpacing.sm),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SettingsSliderRow(
                title = uiText(R.string.ui_download_threads),
                value = client.parallelism.value,
                valueRange = DOWNLOAD_PARALLELISM_RANGE,
                onValueChange = client.parallelism.change,
            )
            val speedUnit = uiText(R.string.ui_download_speed_megabytes_per_second)
            SettingsSliderRow(
                title = uiText(R.string.ui_download_speed_limit),
                value = client.speedLimit.value,
                valueRange = MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND..MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
                valueText = { "$it $speedUnit" },
                onValueChange = client.speedLimit.change,
            )
            storage.metered?.Switch(uiText(R.string.ui_download_over_mobile_data))
            storage.autoExport()
            Entry(SettingsChildDialog.ClearCache)
            Entry(SettingsChildDialog.ImageCache)
        }
        SettingsSection.Discussions -> SavedThreadSettings(storage.discussions(), LocalViewerId.current)
        SettingsSection.History -> SettingsGroup {
            Entry(SettingsChildDialog.History)
            Entry(SettingsChildDialog.ClearHistory)
        }
        SettingsSection.Statuses -> SettingsGroup {
            val policy = requireNotNull(statuses)
            policy.watching.Switch(uiText(R.string.ui_mark_as_watching_on_playback))
            policy.watched.Switch(uiText(R.string.ui_mark_as_watched_after_final_episode))
            policy.watchNext?.Switch(uiText(R.string.watch_next_on_tv))
            policy.channel?.Switch(uiText(R.string.tv_channel_enabled))
            policy.channelSetup?.invoke()
        }
        SettingsSection.Notifications -> SettingsGroup { notifications?.Switch(uiText(R.string.ui_app_notifications)) }
        SettingsSection.Network, SettingsSection.Application -> SettingsGroup {
            Entry(SettingsChildDialog.Domains)
            Entry(SettingsChildDialog.Help)
            Entry(SettingsChildDialog.About)
        }
    }
}

@Composable
internal fun SettingsHint(message: String) {
    Text(
        message, Modifier.padding(horizontal = YummySpacing.sm), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SettingsToggle.Switch(title: String, description: String? = null) =
    SettingsSwitchRow(title, value, enabled = true, description = description, onCheckedChange = change)
