package me.yummydroid.app.data

// AppSettingsPreferences
interface AppSettingsPreferences {
    val all: Map<String, *>

    fun edit(block: Editor.() -> Unit)

    interface Editor {
        fun putString(key: String, value: String?)

        fun putBoolean(key: String, value: Boolean)

        fun putInt(key: String, value: Int)

        fun remove(key: String)
    }
}

// AppSettingsPreferencesCodec
fun AppSettingsPreferences.readAppSettings(): AppSettings = all.toAppSettings()

private fun Map<String, *>.toAppSettings(): AppSettings {
    val defaultTime = WatchedPolicy.RemainingTime()
    return AppSettings(
        defaultQuality = getString(KEY_DEFAULT_QUALITY, null)
            ?.let(PreferredQuality::fromName)
            ?: PreferredQuality.Auto,
        decoderMode = getString(KEY_DECODER_MODE, null)
            ?.let(PlayerDecoderMode::fromName)
            ?: PlayerDecoderMode.Auto,
        playerBufferPreset = getString(KEY_PLAYER_BUFFER_PRESET, null)
            ?.let(PlayerBufferPreset::fromName)
            ?: PlayerBufferPreset.Standard,
        playerSpeed = getString(KEY_PLAYER_SPEED, null)
            ?.let(PlayerSpeed::fromName)
            ?: PlayerSpeed.Normal,
        matchDisplayModeToVideo = getBoolean(KEY_MATCH_DISPLAY_MODE_TO_VIDEO, false),
        skipOpeningsAndEndings = getBoolean(KEY_SKIP_OPENINGS_AND_ENDINGS, true),
        autoplayNextEpisode = getBoolean(KEY_AUTOPLAY_NEXT_EPISODE, true),
        watchedThresholdPercent = getInt(KEY_WATCHED_THRESHOLD_PERCENT, DEFAULT_WATCHED_THRESHOLD_PERCENT),
        watchedByRemainingTime = getBoolean(KEY_WATCHED_BY_REMAINING_TIME, false),
        watchedRemainingTime = WatchedPolicy.RemainingTime(
            shortSeconds = getInt(KEY_WATCHED_SHORT_SECONDS, defaultTime.shortSeconds),
            regularSeconds = getInt(KEY_WATCHED_REGULAR_SECONDS, defaultTime.regularSeconds),
            featureSeconds = getInt(KEY_WATCHED_FEATURE_SECONDS, defaultTime.featureSeconds),
        ),
        autoMarkWatchingOnPlayback = getBoolean(KEY_AUTO_MARK_WATCHING_ON_PLAYBACK, false),
        autoMarkWatchedOnCompletedFinalEpisode =
            getBoolean(KEY_AUTO_MARK_WATCHED_ON_COMPLETED_FINAL_EPISODE, false),
        notificationsEnabled = getBoolean(KEY_NOTIFICATIONS_ENABLED, true),
        watchNextEnabled = getBoolean(KEY_WATCH_NEXT, false),
        tvChannelEnabled = getBoolean(KEY_TV_CHANNEL_ENABLED, false),
        autoCheckUpdates = getBoolean(KEY_AUTO_CHECK_UPDATES, true),
        downloadParallelism = getInt(KEY_DOWNLOAD_PARALLELISM, 1).coerceIn(DOWNLOAD_PARALLELISM_RANGE),
        downloadSpeedLimitMegabytesPerSecond = getInt(
            KEY_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
            DEFAULT_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
        ).coerceIn(MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND, MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND),
        allowMeteredDownloads = getBoolean(KEY_ALLOW_METERED_DOWNLOADS, false),
        showEpisodeKinds = getBoolean(KEY_SHOW_EPISODE_KINDS, false),
        appearance = getString(KEY_APP_APPEARANCE, null)?.let(AppAppearance::fromName) ?: AppAppearance.Classic,
        showContinue = getBoolean(KEY_SHOW_CONTINUE, true),
        showBackdrop = getBoolean(KEY_SHOW_BACKDROP, true),
        homeSectionOrders = getString(KEY_HOME_SECTION_ORDERS, null)
            ?.decodeAppJsonOrNull<Map<String, List<String>>>().orEmpty(),
        detailsSectionOrders = getString(KEY_DETAILS_SECTION_ORDERS, null)
            ?.decodeAppJsonOrNull<Map<String, List<String>>>().orEmpty(),
        posterCardSize = getString(KEY_POSTER_CARD_SIZE, null)
            ?.let(PosterCardSize::fromName)
            ?: PosterCardSize.Standard,
        interfaceScale = InterfaceScale.fromPersistedValue(this[KEY_INTERFACE_SCALE]) ?: InterfaceScale.Default,
        interfaceMode = InterfaceMode.fromName(getString(KEY_INTERFACE_MODE, null)),
        contentLanguage = getString(KEY_CONTENT_LANGUAGE, null)?.let(ContentLanguage::fromName) ?: ContentLanguage.Russian,
        uiLanguagePreference = UiLanguagePreference.fromName(getString(KEY_UI_LANGUAGE, null)),
        siteDomains = readSiteDomains(),
        savedBrowseFilters = readBrowseFilters(),
        subtitleAppearance = getString(KEY_SUBTITLE_APPEARANCE, null)
            ?.decodeAppJsonOrNull<SubtitleAppearance>() ?: SubtitleAppearance(),
        seekSeconds = getInt(KEY_SEEK_SECONDS, DEFAULT_SEEK_SECONDS),
        skipCountdownSeconds = getInt(KEY_SKIP_COUNTDOWN_SECONDS, DEFAULT_SKIP_COUNTDOWN_SECONDS),
        nextEpisodeDelaySeconds = getInt(KEY_NEXT_EPISODE_DELAY_SECONDS, 0),
        showSkipTimelineMarkers = getBoolean(KEY_SHOW_SKIP_TIMELINE_MARKERS, true),
    ).normalized()
}

// Earlier versions persisted the entire built-in list on every settings change.
private val legacyDefaultSiteDomains = listOf(
    "https://ru.yummyani.me/",
    "https://old.yummyani.me/",
    "https://yummyani.me/",
    "https://yummy-ani.me/",
    "https://old.yummy-ani.me/",
    "https://yummyani.meme/",
    "https://site.yummyani.me/",
    "https://en.yummyani.me/",
    "https://uk.yummyani.me/",
    "https://yummy-anime.ru/",
)

private fun Map<String, *>.readSiteDomains(): List<String> {
    val custom = getString(KEY_CUSTOM_SITE_DOMAINS, null)
    val stored = custom ?: getString(KEY_SITE_DOMAINS, null) ?: return DEFAULT_YUMMY_SITE_DOMAINS
    val domains = stored.lines().normalizedSiteBaseUrls()
    return if (custom == null && (domains == legacyDefaultSiteDomains || domains == KNOWN_YUMMY_SITE_DOMAINS)) {
        DEFAULT_YUMMY_SITE_DOMAINS
    } else domains
}

private fun Map<String, *>.readBrowseFilters(): BrowseFilters {
    val saved = getString(KEY_BROWSE_FILTERS, null)?.decodeAppJsonOrNull<BrowseFilters>()
        ?: return BrowseFilters()
    if (getInt(KEY_BROWSE_FILTER_VERSION, 0) >= 1) return saved
    // Old defaults were persisted explicitly. Keep deliberate sorts, but replace
    // the unfiltered default and migrate the old "New" and age-label meanings.
    val sort = when {
        saved.sort == AnimeSort.Year -> AnimeSort.Id
        saved.sort == AnimeSort.Rating && saved.copy(sort = AnimeSort.Top) == BrowseFilters() -> AnimeSort.Top
        else -> saved.sort
    }
    return saved.copy(
        sort = sort,
        sortForward = saved.sortForward ?: true.takeIf { saved.sort == AnimeSort.Title },
        ageRatings = saved.ageRatings.mapNotNull {
            it.toIntOrNull()?.takeIf { value -> value in 1..4 }?.plus(1)?.toString()
        }.toSet(),
    )
}

private fun Map<String, *>.getString(key: String, defaultValue: String?): String? = this[key] as? String ?: defaultValue
private fun Map<String, *>.getBoolean(key: String, defaultValue: Boolean): Boolean = this[key] as? Boolean ?: defaultValue
private fun Map<String, *>.getInt(key: String, defaultValue: Int): Int = this[key] as? Int ?: defaultValue

fun AppSettingsPreferences.saveAppSettings(settings: AppSettings) {
    val normalizedSettings = settings.normalized()
    edit {
        putString(KEY_DEFAULT_QUALITY, normalizedSettings.defaultQuality.name)
        putString(KEY_DECODER_MODE, normalizedSettings.decoderMode.name)
        putString(KEY_PLAYER_BUFFER_PRESET, normalizedSettings.playerBufferPreset.name)
        putString(KEY_PLAYER_SPEED, normalizedSettings.playerSpeed.name)
        putString(KEY_SUBTITLE_APPEARANCE, normalizedSettings.subtitleAppearance.encodeAppJson())
        putInt(KEY_SEEK_SECONDS, normalizedSettings.seekSeconds)
        putInt(KEY_SKIP_COUNTDOWN_SECONDS, normalizedSettings.skipCountdownSeconds)
        putInt(KEY_NEXT_EPISODE_DELAY_SECONDS, normalizedSettings.nextEpisodeDelaySeconds)
        putBoolean(KEY_SHOW_SKIP_TIMELINE_MARKERS, normalizedSettings.showSkipTimelineMarkers)
        putBoolean(KEY_MATCH_DISPLAY_MODE_TO_VIDEO, normalizedSettings.matchDisplayModeToVideo)
        putBoolean(KEY_SKIP_OPENINGS_AND_ENDINGS, normalizedSettings.skipOpeningsAndEndings)
        putBoolean(KEY_AUTOPLAY_NEXT_EPISODE, normalizedSettings.autoplayNextEpisode)
        putInt(KEY_WATCHED_THRESHOLD_PERCENT, normalizedSettings.watchedThresholdPercent)
        putBoolean(KEY_WATCHED_BY_REMAINING_TIME, normalizedSettings.watchedByRemainingTime)
        putInt(KEY_WATCHED_SHORT_SECONDS, normalizedSettings.watchedRemainingTime.shortSeconds)
        putInt(KEY_WATCHED_REGULAR_SECONDS, normalizedSettings.watchedRemainingTime.regularSeconds)
        putInt(KEY_WATCHED_FEATURE_SECONDS, normalizedSettings.watchedRemainingTime.featureSeconds)
        putBoolean(KEY_AUTO_MARK_WATCHING_ON_PLAYBACK, normalizedSettings.autoMarkWatchingOnPlayback)
        putBoolean(
            KEY_AUTO_MARK_WATCHED_ON_COMPLETED_FINAL_EPISODE,
            normalizedSettings.autoMarkWatchedOnCompletedFinalEpisode,
        )
        putBoolean(KEY_NOTIFICATIONS_ENABLED, normalizedSettings.notificationsEnabled)
        putBoolean(KEY_WATCH_NEXT, normalizedSettings.watchNextEnabled)
        putBoolean(KEY_TV_CHANNEL_ENABLED, normalizedSettings.tvChannelEnabled)
        remove(KEY_LEGACY_BETA_UPDATES)
        putBoolean(KEY_AUTO_CHECK_UPDATES, normalizedSettings.autoCheckUpdates)
        putInt(KEY_DOWNLOAD_PARALLELISM, normalizedSettings.downloadParallelism)
        putInt(
            KEY_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
            normalizedSettings.downloadSpeedLimitMegabytesPerSecond.coerceIn(
                MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
                MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
            ),
        )
        putBoolean(KEY_ALLOW_METERED_DOWNLOADS, normalizedSettings.allowMeteredDownloads)
        putBoolean(KEY_SHOW_EPISODE_KINDS, normalizedSettings.showEpisodeKinds)
        remove(KEY_APP_THEME)
        putString(KEY_APP_APPEARANCE, normalizedSettings.appearance.name)
        putBoolean(KEY_SHOW_CONTINUE, normalizedSettings.showContinue)
        putBoolean(KEY_SHOW_BACKDROP, normalizedSettings.showBackdrop)
        saveSectionOrders(KEY_HOME_SECTION_ORDERS, normalizedSettings.homeSectionOrders)
        saveSectionOrders(KEY_DETAILS_SECTION_ORDERS, normalizedSettings.detailsSectionOrders)
        putString(KEY_POSTER_CARD_SIZE, normalizedSettings.posterCardSize.name)
        putInt(KEY_INTERFACE_SCALE, normalizedSettings.interfaceScale.percent)
        putString(KEY_INTERFACE_MODE, normalizedSettings.interfaceMode.name)
        putString(KEY_CONTENT_LANGUAGE, normalizedSettings.contentLanguage.name)
        if (normalizedSettings.uiLanguagePreference == UiLanguagePreference.FollowContent) {
            remove(KEY_UI_LANGUAGE)
        } else {
            putString(KEY_UI_LANGUAGE, normalizedSettings.uiLanguagePreference.name)
        }
        remove(KEY_SITE_DOMAINS)
        if (normalizedSettings.siteDomains == DEFAULT_YUMMY_SITE_DOMAINS) {
            remove(KEY_CUSTOM_SITE_DOMAINS)
        } else {
            putString(KEY_CUSTOM_SITE_DOMAINS, normalizedSettings.siteDomains.joinToString("\n"))
        }
        putString(KEY_BROWSE_FILTERS, normalizedSettings.savedBrowseFilters.encodeAppJson())
        putInt(KEY_BROWSE_FILTER_VERSION, 1)
    }
}

private fun AppSettingsPreferences.Editor.saveSectionOrders(key: String, orders: Map<String, List<String>>) {
    if (orders.isEmpty()) remove(key) else putString(key, orders.encodeAppJson())
}

private const val KEY_DEFAULT_QUALITY = "default_quality"
private const val KEY_DECODER_MODE = "decoder_mode"
private const val KEY_PLAYER_BUFFER_PRESET = "player_buffer_preset"
private const val KEY_PLAYER_SPEED = "player_speed"
private const val KEY_SUBTITLE_APPEARANCE = "subtitle_appearance"
const val KEY_SEEK_SECONDS = "seek_seconds"
private const val KEY_SKIP_COUNTDOWN_SECONDS = "skip_countdown_seconds"
private const val KEY_NEXT_EPISODE_DELAY_SECONDS = "next_episode_delay_seconds"
private const val KEY_SHOW_SKIP_TIMELINE_MARKERS = "show_skip_timeline_markers"
private const val KEY_MATCH_DISPLAY_MODE_TO_VIDEO = "match_display_mode_to_video"
private const val KEY_SKIP_OPENINGS_AND_ENDINGS = "skip_openings_and_endings"
private const val KEY_AUTOPLAY_NEXT_EPISODE = "autoplay_next_episode"
private const val KEY_WATCHED_THRESHOLD_PERCENT = "watched_threshold_percent"
private const val KEY_WATCHED_BY_REMAINING_TIME = "watched_by_remaining_time"
private const val KEY_WATCHED_SHORT_SECONDS = "watched_short_seconds"
private const val KEY_WATCHED_REGULAR_SECONDS = "watched_regular_seconds"
private const val KEY_WATCHED_FEATURE_SECONDS = "watched_feature_seconds"
private const val KEY_AUTO_MARK_WATCHING_ON_PLAYBACK = "auto_mark_watching_on_playback"
private const val KEY_AUTO_MARK_WATCHED_ON_COMPLETED_FINAL_EPISODE = "auto_mark_watched_on_completed_final_episode"
private const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
private const val KEY_WATCH_NEXT = "tv_watch_next"
private const val KEY_TV_CHANNEL_ENABLED = "tv_channel_enabled"
private const val KEY_LEGACY_BETA_UPDATES = "beta_updates"
private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
private const val KEY_DOWNLOAD_PARALLELISM = "download_parallelism"
private const val KEY_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND = "download_speed_limit_mb_per_second"
private const val KEY_ALLOW_METERED_DOWNLOADS = "allow_metered_downloads"
private const val KEY_SHOW_EPISODE_KINDS = "show_episode_kinds"
private const val KEY_APP_THEME = "app_theme"
private const val KEY_APP_APPEARANCE = "app_appearance"
const val KEY_SHOW_CONTINUE = "show_continue"
const val KEY_SHOW_BACKDROP = "show_backdrop"
private const val KEY_HOME_SECTION_ORDERS = "home_section_orders"
private const val KEY_DETAILS_SECTION_ORDERS = "details_section_orders"
private const val KEY_POSTER_CARD_SIZE = "poster_card_size"
private const val KEY_INTERFACE_SCALE = "interface_scale"
private const val KEY_INTERFACE_MODE = "interface_mode"
private const val KEY_CONTENT_LANGUAGE = "content_language"
private const val KEY_UI_LANGUAGE = "ui_language"
private const val KEY_SITE_DOMAINS = "site_domains"
private const val KEY_CUSTOM_SITE_DOMAINS = "custom_site_domains"
private const val KEY_BROWSE_FILTERS = "browse_filters"
private const val KEY_BROWSE_FILTER_VERSION = "browse_filter_version"
