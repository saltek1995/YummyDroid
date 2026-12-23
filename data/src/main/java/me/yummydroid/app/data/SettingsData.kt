package me.yummydroid.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// AppSettingsModel
const val MAX_DOWNLOAD_PARALLELISM = 4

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
    val posterCardSize: PosterCardSize = PosterCardSize.Standard,
    val interfaceScale: InterfaceScale = InterfaceScale.Default,
    val contentLanguage: ContentLanguage = ContentLanguage.Russian,
    val siteDomains: List<String> = SiteDomainResolver.DEFAULT_SITE_DOMAINS,
    val savedBrowseFilters: BrowseFilters = BrowseFilters(),
) {
    val downloadSpeedLimitBytesPerSecond: Long
        get() = downloadSpeedLimitMegabytesPerSecond
            .coerceIn(MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND, MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND)
            .toLong() * BYTES_PER_MEGABYTE
}

// AppSettingsNormalization
fun AppSettings.normalized(): AppSettings {
    return copy(
        downloadParallelism = downloadParallelism.coerceIn(1, MAX_DOWNLOAD_PARALLELISM),
        downloadSpeedLimitMegabytesPerSecond = downloadSpeedLimitMegabytesPerSecond.coerceIn(
            MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
            MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
        ),
        interfaceScale = InterfaceScale.fromPercent(interfaceScale.percent),
        siteDomains = siteDomains.normalizedSiteBaseUrls()
            .ifEmpty { SiteDomainResolver.DEFAULT_SITE_DOMAINS },
        savedBrowseFilters = savedBrowseFilters.normalizedForCatalog(),
    )
}

// AppSettingsPreferences
internal interface AppSettingsPreferences {
    val all: Map<String, *>

    fun edit(block: Editor.() -> Unit)

    interface Editor {
        fun putString(key: String, value: String?)

        fun putBoolean(key: String, value: Boolean)

        fun putInt(key: String, value: Int)

        fun remove(key: String)
    }
}

internal class SharedPreferencesAppSettingsPreferences(
    private val preferences: SharedPreferences,
) : AppSettingsPreferences {
    override val all: Map<String, *>
        get() = preferences.all

    override fun edit(block: AppSettingsPreferences.Editor.() -> Unit) {
        preferences.edit {
            SharedPreferencesEditor(this).block()
        }
    }
}

private class SharedPreferencesEditor(
    private val editor: SharedPreferences.Editor,
) : AppSettingsPreferences.Editor {
    override fun putString(key: String, value: String?) {
        editor.putString(key, value)
    }

    override fun putBoolean(key: String, value: Boolean) {
        editor.putBoolean(key, value)
    }

    override fun putInt(key: String, value: Int) {
        editor.putInt(key, value)
    }

    override fun remove(key: String) {
        editor.remove(key)
    }
}

// AppSettingsPreferencesCodec
internal fun AppSettingsPreferences.readAppSettings(): AppSettings = all.toAppSettings()

private fun Map<String, *>.toAppSettings(): AppSettings {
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
        autoMarkWatchingOnPlayback = getBoolean(KEY_AUTO_MARK_WATCHING_ON_PLAYBACK, false),
        autoMarkWatchedOnCompletedFinalEpisode =
            getBoolean(KEY_AUTO_MARK_WATCHED_ON_COMPLETED_FINAL_EPISODE, false),
        notificationsEnabled = getBoolean(KEY_NOTIFICATIONS_ENABLED, true),
        autoCheckUpdates = getBoolean(KEY_AUTO_CHECK_UPDATES, true),
        downloadParallelism = getInt(KEY_DOWNLOAD_PARALLELISM, 1).coerceIn(1, MAX_DOWNLOAD_PARALLELISM),
        downloadSpeedLimitMegabytesPerSecond = getInt(
            KEY_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
            DEFAULT_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND,
        ).coerceIn(MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND, MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND),
        allowMeteredDownloads = getBoolean(KEY_ALLOW_METERED_DOWNLOADS, false),
        posterCardSize = getString(KEY_POSTER_CARD_SIZE, null)
            ?.let(PosterCardSize::fromName)
            ?: PosterCardSize.Standard,
        interfaceScale = InterfaceScale.fromPersistedValue(this[KEY_INTERFACE_SCALE]) ?: InterfaceScale.Default,
        contentLanguage = getString(KEY_CONTENT_LANGUAGE, null)?.let(ContentLanguage::fromName) ?: ContentLanguage.Russian,
        siteDomains = readSiteDomains(),
        savedBrowseFilters = readBrowseFilters(),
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
    val stored = custom ?: getString(KEY_SITE_DOMAINS, null) ?: return SiteDomainResolver.DEFAULT_SITE_DOMAINS
    val domains = stored.lines().normalizedSiteBaseUrls()
    return if (custom == null && (domains == legacyDefaultSiteDomains || domains == KNOWN_YUMMY_SITE_DOMAINS)) {
        SiteDomainResolver.DEFAULT_SITE_DOMAINS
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

internal fun AppSettingsPreferences.saveAppSettings(settings: AppSettings) {
    val normalizedSettings = settings.normalized()
    edit {
        putString(KEY_DEFAULT_QUALITY, normalizedSettings.defaultQuality.name)
        putString(KEY_DECODER_MODE, normalizedSettings.decoderMode.name)
        putString(KEY_PLAYER_BUFFER_PRESET, normalizedSettings.playerBufferPreset.name)
        putString(KEY_PLAYER_SPEED, normalizedSettings.playerSpeed.name)
        putBoolean(KEY_MATCH_DISPLAY_MODE_TO_VIDEO, normalizedSettings.matchDisplayModeToVideo)
        putBoolean(KEY_SKIP_OPENINGS_AND_ENDINGS, normalizedSettings.skipOpeningsAndEndings)
        putBoolean(KEY_AUTOPLAY_NEXT_EPISODE, normalizedSettings.autoplayNextEpisode)
        putBoolean(KEY_AUTO_MARK_WATCHING_ON_PLAYBACK, normalizedSettings.autoMarkWatchingOnPlayback)
        putBoolean(
            KEY_AUTO_MARK_WATCHED_ON_COMPLETED_FINAL_EPISODE,
            normalizedSettings.autoMarkWatchedOnCompletedFinalEpisode,
        )
        putBoolean(KEY_NOTIFICATIONS_ENABLED, normalizedSettings.notificationsEnabled)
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
        remove(KEY_APP_THEME)
        putString(KEY_POSTER_CARD_SIZE, normalizedSettings.posterCardSize.name)
        putInt(KEY_INTERFACE_SCALE, normalizedSettings.interfaceScale.percent)
        putString(KEY_CONTENT_LANGUAGE, normalizedSettings.contentLanguage.name)
        remove(KEY_SITE_DOMAINS)
        if (normalizedSettings.siteDomains == SiteDomainResolver.DEFAULT_SITE_DOMAINS) {
            remove(KEY_CUSTOM_SITE_DOMAINS)
        } else {
            putString(KEY_CUSTOM_SITE_DOMAINS, normalizedSettings.siteDomains.joinToString("\n"))
        }
        putString(KEY_BROWSE_FILTERS, normalizedSettings.savedBrowseFilters.encodeAppJson())
        putInt(KEY_BROWSE_FILTER_VERSION, 1)
    }
}

private const val KEY_DEFAULT_QUALITY = "default_quality"
private const val KEY_DECODER_MODE = "decoder_mode"
private const val KEY_PLAYER_BUFFER_PRESET = "player_buffer_preset"
private const val KEY_PLAYER_SPEED = "player_speed"
private const val KEY_MATCH_DISPLAY_MODE_TO_VIDEO = "match_display_mode_to_video"
private const val KEY_SKIP_OPENINGS_AND_ENDINGS = "skip_openings_and_endings"
private const val KEY_AUTOPLAY_NEXT_EPISODE = "autoplay_next_episode"
private const val KEY_AUTO_MARK_WATCHING_ON_PLAYBACK = "auto_mark_watching_on_playback"
private const val KEY_AUTO_MARK_WATCHED_ON_COMPLETED_FINAL_EPISODE = "auto_mark_watched_on_completed_final_episode"
private const val KEY_NOTIFICATIONS_ENABLED = "notifications_enabled"
private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
private const val KEY_DOWNLOAD_PARALLELISM = "download_parallelism"
private const val KEY_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND = "download_speed_limit_mb_per_second"
private const val KEY_ALLOW_METERED_DOWNLOADS = "allow_metered_downloads"
private const val KEY_APP_THEME = "app_theme"
private const val KEY_POSTER_CARD_SIZE = "poster_card_size"
private const val KEY_INTERFACE_SCALE = "interface_scale"
private const val KEY_CONTENT_LANGUAGE = "content_language"
private const val KEY_SITE_DOMAINS = "site_domains"
private const val KEY_CUSTOM_SITE_DOMAINS = "custom_site_domains"
private const val KEY_BROWSE_FILTERS = "browse_filters"
private const val KEY_BROWSE_FILTER_VERSION = "browse_filter_version"

// AppSettingsStorage
class AppSettingsStorage internal constructor(
    private val prefs: AppSettingsPreferences,
) {
    constructor(context: Context) : this(
        SharedPreferencesAppSettingsPreferences(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
    )

    fun read(): AppSettings = prefs.readAppSettings()

    fun observe(): Flow<AppSettings> = revision.map { read() }.distinctUntilChanged()

    fun save(settings: AppSettings) {
        prefs.saveAppSettings(settings)
        revision.update { it + 1L }
    }

    private companion object {
        const val PREFS_NAME = "yummydroid_settings"
        val revision = MutableStateFlow(0L)
    }
}

// DisplaySettings
enum class PosterCardSize(
    val title: String,
) {
    Compact("Compact"),
    Standard("Standard"),
    Large("Large");

    companion object {
        fun fromName(name: String): PosterCardSize? = entries.firstOrNull { it.name == name }
    }
}

enum class ContentLanguage(
    val title: String,
    val apiCode: String,
) {
    Russian("Russian", "ru"),
    English("English", "en"),
    Ukrainian("Ukrainian", "uk");

    companion object {
        fun fromName(name: String): ContentLanguage? = entries.firstOrNull { it.name == name }
    }

    val locale: Locale
        get() = Locale.forLanguageTag(apiCode)
}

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

// DownloadSpeedLimits
const val DEFAULT_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND = 5
const val MIN_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND = 1
const val MAX_DOWNLOAD_SPEED_LIMIT_MB_PER_SECOND = 50

internal const val BYTES_PER_MEGABYTE = 1024L * 1024L

// InterfaceScaleLimits
const val MIN_INTERFACE_SCALE_PERCENT = 50
const val MAX_INTERFACE_SCALE_PERCENT = 130
const val INTERFACE_SCALE_STEP_PERCENT = 10
const val DEFAULT_INTERFACE_SCALE_PERCENT = 100

// JsonConfig
@PublishedApi
internal val AppJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

inline fun <reified T> String.decodeAppJsonOrNull(): T? {
    return runCatching { AppJson.decodeFromString<T>(this) }.getOrNull()
}

inline fun <reified T> T.encodeAppJson(): String {
    return AppJson.encodeToString(this)
}

inline fun <reified T> SharedPreferences.getJsonOrNull(key: String): T? {
    return getString(key, null)?.decodeAppJsonOrNull()
}

inline fun <reified T> SharedPreferences.putJson(key: String, value: T) {
    edit {
        putString(key, value.encodeAppJson())
    }
}

inline fun <reified T> File.readJsonOrNull(): T? {
    if (!exists()) return null
    return runCatching {
        synchronized(StorageFilePublicationLock) { readText() }.decodeAppJsonOrNull<T>()
    }.getOrNull()
}

@PublishedApi
internal val StorageFilePublicationLock = Any()

inline fun <reified T> File.writeJson(value: T) {
    writeTextAtomically(value.encodeAppJson())
}

fun File.writeTextAtomically(text: String) {
    val target = absoluteFile
    target.parentFile?.mkdirs()
    val temporary = File.createTempFile(".${target.name}.", ".tmp", target.parentFile)
    try {
        temporary.writeText(text)
        target.replaceAtomicallyWith(temporary)
    } finally {
        temporary.delete()
    }
}

fun File.replaceAtomicallyWith(temporary: File) = synchronized(StorageFilePublicationLock) {
    try {
        Files.move(temporary.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(temporary.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
    Unit
}

// LegacyFilterDefaults
enum class AnimeStatusFilter(
    val title: String,
    val apiValue: String?,
) {
    All("All", null),
}

enum class AnimeGenreFilter(
    val title: String,
    val apiValue: String?,
) {
    All("All genres", null),
}

// PlaybackSettings
enum class PreferredQuality(
    val title: String,
    val height: Int?,
) {
    Auto("Auto", null),
    P2160("2160p", 2160),
    P1440("1440p", 1440),
    P1080("1080p", 1080),
    P720("720p", 720),
    P576("576p", 576),
    P540("540p", 540),
    P480("480p", 480),
    P360("360p", 360),
    P240("240p", 240),
    P144("144p", 144);

    companion object {
        fun fromName(name: String): PreferredQuality? = entries.firstOrNull { it.name == name }
        fun fromHeight(height: Int?): PreferredQuality? = entries.firstOrNull { it.height == height }
    }
}

enum class PlayerDecoderMode(
    val title: String,
) {
    Auto("Auto"),
    Hardware("Hardware"),
    Software("Software");

    companion object {
        fun fromName(name: String): PlayerDecoderMode? = entries.firstOrNull { it.name == name }
    }
}

enum class PlayerBufferPreset(
    val title: String,
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val playbackBufferMs: Int,
    val rebufferMs: Int,
    val prepareFallbackThresholdMs: Long,
    val switchFallbackThresholdMs: Long,
) {
    Compact(
        title = "Compact",
        minBufferMs = 15_000,
        maxBufferMs = 30_000,
        playbackBufferMs = 1_000,
        rebufferMs = 2_000,
        prepareFallbackThresholdMs = 6_000L,
        switchFallbackThresholdMs = 2_500L,
    ),
    Standard(
        title = "Standard",
        minBufferMs = 35_000,
        maxBufferMs = 70_000,
        playbackBufferMs = 1_500,
        rebufferMs = 3_000,
        prepareFallbackThresholdMs = 10_000L,
        switchFallbackThresholdMs = 3_000L,
    ),
    Large(
        title = "Large",
        minBufferMs = 70_000,
        maxBufferMs = 140_000,
        playbackBufferMs = 2_000,
        rebufferMs = 4_000,
        prepareFallbackThresholdMs = 16_000L,
        switchFallbackThresholdMs = 4_000L,
    ),
    Maximum(
        title = "Maximum",
        minBufferMs = 120_000,
        maxBufferMs = 240_000,
        playbackBufferMs = 2_500,
        rebufferMs = 5_000,
        prepareFallbackThresholdMs = 24_000L,
        switchFallbackThresholdMs = 5_000L,
    );

    companion object {
        fun fromName(name: String): PlayerBufferPreset? = entries.firstOrNull { it.name == name }
    }
}

enum class PlayerSpeed(
    val title: String,
    val value: Float,
) {
    X075("0.75x", 0.75f),
    Normal("1x", 1f),
    X125("1.25x", 1.25f),
    X15("1.5x", 1.5f),
    X175("1.75x", 1.75f),
    X2("2x", 2f);

    companion object {
        fun fromName(name: String): PlayerSpeed? = entries.firstOrNull { it.name == name }
    }
}
