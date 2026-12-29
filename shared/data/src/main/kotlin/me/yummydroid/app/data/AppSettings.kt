package me.yummydroid.app.data

const val DEFAULT_SEEK_SECONDS = 10
val PLAYER_SEEK_CHOICES = listOf(5, DEFAULT_SEEK_SECONDS, 15, 30)
const val DEFAULT_SKIP_COUNTDOWN_SECONDS = 8
val PLAYBACK_DELAY_SECONDS_RANGE = 0..30

data class AppSettings(
    val defaultQuality: PreferredQuality = PreferredQuality.Auto,
    val decoderMode: PlayerDecoderMode = PlayerDecoderMode.Auto,
    val playerBufferPreset: PlayerBufferPreset = PlayerBufferPreset.Standard,
    val playerSpeed: PlayerSpeed = PlayerSpeed.Normal,
    val matchDisplayModeToVideo: Boolean = false,
    val skipOpeningsAndEndings: Boolean = true,
    val autoplayNextEpisode: Boolean = true,
    val autoMarkWatchingOnPlayback: Boolean = false,
    val autoMarkWatchedOnCompletedFinalEpisode: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val autoCheckUpdates: Boolean = true,
    val downloadParallelism: Int = 1,
    val downloadSpeedLimitMegabytesPerSecond: Int = DEFAULT_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
    val allowMeteredDownloads: Boolean = false,
    val showEpisodeKinds: Boolean = false,
    val posterCardSize: PosterCardSize = PosterCardSize.Standard,
    val interfaceScale: InterfaceScale = InterfaceScale.Default,
    val contentLanguage: ContentLanguage = ContentLanguage.Russian,
    val siteDomains: List<String> = DEFAULT_YUMMY_SITE_DOMAINS,
    val savedBrowseFilters: BrowseFilters = BrowseFilters(),
    val subtitleAppearance: SubtitleAppearance = SubtitleAppearance(),
    val skipCountdownSeconds: Int = DEFAULT_SKIP_COUNTDOWN_SECONDS,
    val nextEpisodeDelaySeconds: Int = 0,
    val showSkipTimelineMarkers: Boolean = true,
    val watchNextEnabled: Boolean = false,
    val tvChannelEnabled: Boolean = false,
    val appearance: AppAppearance = AppAppearance.Classic,
    val homeSectionOrders: Map<String, List<String>> = emptyMap(),
    val detailsSectionOrders: Map<String, List<String>> = emptyMap(),
    val watchedThresholdPercent: Int = DEFAULT_WATCHED_THRESHOLD_PERCENT,
    val uiLanguagePreference: UiLanguagePreference = UiLanguagePreference.FollowContent,
    val interfaceMode: InterfaceMode = InterfaceMode.Automatic,
    val watchedByRemainingTime: Boolean = false,
    val seekSeconds: Int = DEFAULT_SEEK_SECONDS,
    val watchedRemainingTime: WatchedPolicy.RemainingTime = WatchedPolicy.RemainingTime(),
    val showContinue: Boolean = true,
    val showBackdrop: Boolean = true,
) {
    val watchedPolicy: WatchedPolicy =
        if (watchedByRemainingTime) watchedRemainingTime else WatchedPolicy.Percent(watchedThresholdPercent)

    val downloadSpeedLimitBytesPerSecond: Long
        get() = downloadSpeedLimitMegabytesPerSecond
            .coerceIn(MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND, MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND)
            .toLong() * BYTES_PER_MEGABYTE
}

fun AppSettings.normalized(): AppSettings {
    return copy(
        watchedThresholdPercent = watchedThresholdPercent.coerceIn(WATCHED_THRESHOLD_PERCENT_RANGE),
        watchedRemainingTime = watchedRemainingTime.normalized(),
        downloadParallelism = downloadParallelism.coerceIn(DOWNLOAD_PARALLELISM_RANGE),
        downloadSpeedLimitMegabytesPerSecond = downloadSpeedLimitMegabytesPerSecond.coerceIn(
            MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
            MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
        ),
        interfaceScale = InterfaceScale.fromPercent(interfaceScale.percent),
        siteDomains = siteDomains.normalizedSiteBaseUrls()
            .ifEmpty { DEFAULT_YUMMY_SITE_DOMAINS },
        savedBrowseFilters = savedBrowseFilters.normalizedForCatalog(),
        subtitleAppearance = subtitleAppearance.normalized(),
        seekSeconds = seekSeconds.takeIf { it in PLAYER_SEEK_CHOICES } ?: DEFAULT_SEEK_SECONDS,
        skipCountdownSeconds = skipCountdownSeconds.coerceIn(PLAYBACK_DELAY_SECONDS_RANGE),
        nextEpisodeDelaySeconds = nextEpisodeDelaySeconds.coerceIn(PLAYBACK_DELAY_SECONDS_RANGE),
    )
}

enum class InterfaceMode {
    Automatic, Phone, Television;

    companion object {
        fun fromName(name: String?): InterfaceMode = entries.firstOrNull { it.name == name } ?: Automatic
    }
}

enum class UiLanguagePreference {
    FollowContent, FollowSystem, Russian, English, Ukrainian;

    fun resolve(
        contentLanguage: ContentLanguage,
        systemLanguageCodes: () -> List<String>,
    ): ContentLanguage = when (this) {
        FollowContent -> contentLanguage
        FollowSystem -> systemUiLanguage(systemLanguageCodes())
        Russian -> ContentLanguage.Russian
        English -> ContentLanguage.English
        Ukrainian -> ContentLanguage.Ukrainian
    }

    companion object {
        fun fromName(name: String?): UiLanguagePreference = entries.firstOrNull { it.name == name } ?: FollowContent
    }
}

fun systemUiLanguage(languageCodes: List<String>): ContentLanguage =
    languageCodes.firstNotNullOfOrNull { code -> ContentLanguage.entries.firstOrNull { it.apiCode == code } }
        ?: ContentLanguage.Russian

data class InterfaceScale(
    val percent: Int,
) {
    val title: String
        get() = "$percent%"

    val multiplier: Float
        get() = percent / 100f

    companion object {
        val Default = InterfaceScale(DEFAULT_INTERFACE_SCALE_PERCENT)

        fun fromPercent(percent: Int): InterfaceScale {
            val clamped = percent.coerceIn(MIN_INTERFACE_SCALE_PERCENT, MAX_INTERFACE_SCALE_PERCENT)
            val stepOffset = clamped - MIN_INTERFACE_SCALE_PERCENT
            val normalizedStep = (stepOffset + INTERFACE_SCALE_STEP_PERCENT / 2) / INTERFACE_SCALE_STEP_PERCENT
            return InterfaceScale(
                (MIN_INTERFACE_SCALE_PERCENT + normalizedStep * INTERFACE_SCALE_STEP_PERCENT)
                    .coerceAtMost(MAX_INTERFACE_SCALE_PERCENT),
            )
        }

        fun fromPersistedValue(value: Any?): InterfaceScale? {
            return when (value) {
                is Int -> fromPercent(value)
                is Long -> fromPercent(value.coerceIn(MIN_INTERFACE_SCALE_PERCENT.toLong(), MAX_INTERFACE_SCALE_PERCENT.toLong()).toInt())
                is String -> fromPersistedString(value)
                else -> null
            }
        }

        private fun fromPersistedString(value: String): InterfaceScale? {
            val trimmed = value.trim()
            val percent = trimmed
                .removePrefix("Percent")
                .removeSuffix("%")
                .toIntOrNull()
                ?: return null
            return fromPercent(percent)
        }
    }
}

const val DEFAULT_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND = 5
const val MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND = 1
const val MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND = 50

private const val BYTES_PER_MEGABYTE = 1024L * 1024L

const val MIN_INTERFACE_SCALE_PERCENT = 50
const val MAX_INTERFACE_SCALE_PERCENT = 130
const val INTERFACE_SCALE_STEP_PERCENT = 10
const val DEFAULT_INTERFACE_SCALE_PERCENT = 100
