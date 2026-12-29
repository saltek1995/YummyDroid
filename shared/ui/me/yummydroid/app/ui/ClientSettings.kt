package me.yummydroid.app.ui

import me.yummydroid.app.R
import me.yummydroid.app.data.deviceLanguageCodes
import me.yummydroid.app.data.PLAYER_SEEK_CHOICES
import androidx.compose.runtime.Composable
import java.text.NumberFormat
import me.yummydroid.app.BrowseSection
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.InterfaceMode
import me.yummydroid.app.data.PlayerBufferPreset
import me.yummydroid.app.data.PlayerDecoderMode
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.data.UiLanguagePreference
import me.yummydroid.app.defaultHomeSections
import me.yummydroid.app.normalizeSectionOrder
import me.yummydroid.app.restoreSectionOrder

internal fun sectionOrderViewerKey(viewer: Long?) = viewer?.let { "profile:$it" } ?: "guest"

internal fun AppSettings.savedHomeSectionOrder(viewer: Long?): List<String>? = homeSectionOrders[sectionOrderViewerKey(viewer)]

internal fun homeSectionOrder(names: List<String>?, offline: Boolean = false) =
    if (offline) listOf(BrowseSection.Downloads) else restoreSectionOrder(names, defaultHomeSections)

internal fun AppSettings.withHomeSectionOrder(viewer: Long?, order: List<BrowseSection>): AppSettings {
    val key = sectionOrderViewerKey(viewer)
    val normalized = normalizeSectionOrder(order, defaultHomeSections)
    val orders = if (normalized == defaultHomeSections) homeSectionOrders - key
    else homeSectionOrders + (key to normalized.map { it.name })
    return copy(homeSectionOrders = orders)
}

internal fun AppSettings.showResumeBanner(searching: Boolean) = showContinue && !searching

/** Bind the client settings once. Hosts provide persistence and native device options. */
internal class ClientSettings(
    private val settings: AppSettings,
    viewer: Long?,
    val phone: Boolean,
    private val language: ContentLanguage = ContentLanguage.Russian,
    private val change: (AppSettings) -> Unit,
) {
    val theme = SettingsChoices(settings.appearance, AppAppearance.entries) {
        change(settings.copy(appearance = it))
    }
    val posterSize = SettingsChoices(settings.posterCardSize, PosterCardSize.entries) {
        change(settings.copy(posterCardSize = it))
    }
    val home = SettingsOrder(
        homeSectionOrder(settings.savedHomeSectionOrder(viewer)), stateKey = viewer,
        visibility = settings.showContinue,
    ) { order, visible -> change(settings.withHomeSectionOrder(viewer, order).copy(showContinue = visible)) }
    val details = SettingsOrder(
        settings.detailsSectionOrder(viewer, phone), stateKey = viewer to phone,
        visibility = settings.showBackdrop,
    ) { order, visible -> change(settings.withDetailsSectionOrder(viewer, order, phone).copy(showBackdrop = visible)) }

    val speed = SettingsChoices(settings.playerSpeed, PlayerSpeed.entries) { change(settings.copy(playerSpeed = it)) }
    fun speedLabel(speed: PlayerSpeed) = NumberFormat.getNumberInstance(language.locale).format(speed.value) + "×"

    val quality = SettingsValue(settings.defaultQuality) { change(settings.copy(defaultQuality = it)) }
    val completion: @Composable () -> Unit = { WatchedPolicySettings(settings, change) }
    val parallelism = SettingsValue(settings.downloadParallelism) { change(settings.copy(downloadParallelism = it)) }

    @Composable
    fun interfaceLanguageLabel(preference: UiLanguagePreference): String {
        val label = preference.resolve(settings.contentLanguage, ::deviceLanguageCodes).localizedTitle()
        return when (preference) {
            UiLanguagePreference.FollowSystem -> uiText(R.string.language_follow_system, label)
            UiLanguagePreference.FollowContent -> uiText(R.string.language_follow_content, label)
            else -> label
        }
    }

    val interfaceLanguage get() = SettingsChoices(settings.uiLanguagePreference, UiLanguagePreference.entries) {
        change(settings.copy(uiLanguagePreference = it))
    }
    val contentLanguage get() = SettingsChoices(settings.contentLanguage, ContentLanguage.entries) {
        change(settings.copy(contentLanguage = it))
    }
    val layout get() = SettingsChoices(settings.interfaceMode, InterfaceMode.entries) { change(settings.copy(interfaceMode = it)) }
    val scale get() = SettingsEditor({ settings.interfaceScale.title }, picker = true) { _, dismiss ->
        InterfaceScaleDialog(settings.interfaceScale, {
            change(settings.copy(interfaceScale = it))
            dismiss()
        }, dismiss)
    }

    val seek get() = SettingsChoices(settings.seekSeconds, PLAYER_SEEK_CHOICES) { change(settings.copy(seekSeconds = it)) }
    val decoder get() = SettingsChoices(settings.decoderMode, PlayerDecoderMode.entries) { change(settings.copy(decoderMode = it)) }
    val buffer get() = SettingsChoices(settings.playerBufferPreset, PlayerBufferPreset.entries) {
        change(settings.copy(playerBufferPreset = it))
    }
    val subtitleStyle get() = SettingsValue(settings.subtitleAppearance) { change(settings.copy(subtitleAppearance = it)) }
    fun subtitleSize(scale: Double, choices: List<Double>) = SettingsChoices(scale, choices) {
        subtitleStyle.change(settings.subtitleAppearance.copy(sizePercent = (it * 100).toInt()))
    }

    val displayMatching get() = SettingsToggle(settings.matchDisplayModeToVideo) { change(settings.copy(matchDisplayModeToVideo = it)) }
    val timing get() = SettingsEditor({ settings.playbackTimingSummary() }) { _, dismiss ->
        PlaybackTimingDialog(settings, {
            change(it)
            dismiss()
        }, dismiss)
    }
    val episodeKinds get() = SettingsToggle(settings.showEpisodeKinds) { change(settings.copy(showEpisodeKinds = it)) }
    val speedLimit get() = SettingsValue(settings.downloadSpeedLimitMegabytesPerSecond) {
        change(settings.copy(downloadSpeedLimitMegabytesPerSecond = it))
    }
    val metered get() = SettingsToggle(settings.allowMeteredDownloads) { change(settings.copy(allowMeteredDownloads = it)) }
    val notifications get() = SettingsToggle(settings.notificationsEnabled) { change(settings.copy(notificationsEnabled = it)) }
    val automaticUpdates get() = SettingsToggle(settings.autoCheckUpdates) { change(settings.copy(autoCheckUpdates = it)) }

    fun statuses(channelSetup: (@Composable () -> Unit)? = null) = SettingsMenu.Statuses(
        watching = SettingsToggle(settings.autoMarkWatchingOnPlayback) { change(settings.copy(autoMarkWatchingOnPlayback = it)) },
        watched = SettingsToggle(settings.autoMarkWatchedOnCompletedFinalEpisode) {
            change(settings.copy(autoMarkWatchedOnCompletedFinalEpisode = it))
        },
        watchNext = if (channelSetup != null) SettingsToggle(settings.watchNextEnabled) {
            change(settings.copy(watchNextEnabled = it))
        } else null,
        channel = if (channelSetup != null) SettingsToggle(settings.tvChannelEnabled) {
            change(settings.copy(tvChannelEnabled = it))
        } else null,
        channelSetup = channelSetup,
    )
}

@Composable
internal fun ContentLanguage.localizedTitle(): String = when (this) {
    ContentLanguage.Russian -> uiText(R.string.ui_language_russian)
    ContentLanguage.English -> uiText(R.string.ui_language_english)
    ContentLanguage.Ukrainian -> uiText(R.string.ui_language_ukrainian)
}

internal val AppSettings.clientLanguage: ContentLanguage
    get() = uiLanguagePreference.resolve(contentLanguage, ::deviceLanguageCodes)

@Composable
internal fun AppSettings.clientSettings(
    change: (AppSettings) -> Unit,
) = ClientSettings(
    this, LocalViewerId.current, usePhoneLayout(interfaceMode),
    LocalUiLanguage.current, change,
)
