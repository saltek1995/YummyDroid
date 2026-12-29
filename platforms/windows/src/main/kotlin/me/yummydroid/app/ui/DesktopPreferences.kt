package me.yummydroid.app.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.prefs.Preferences
import java.util.UUID
import me.yummydroid.app.data.DownloadSourceCooldowns
import me.yummydroid.app.data.AppAppearance
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.AppSettingsPreferences
import me.yummydroid.app.data.DEFAULT_SEEK_SECONDS
import me.yummydroid.app.data.DOWNLOAD_PARALLELISM_RANGE
import me.yummydroid.app.data.KEY_SEEK_SECONDS
import me.yummydroid.app.data.KEY_SHOW_BACKDROP
import me.yummydroid.app.data.KEY_SHOW_CONTINUE
import me.yummydroid.app.data.PlaybackSelections
import me.yummydroid.app.data.PlayerSpeed
import me.yummydroid.app.data.PosterCardSize
import me.yummydroid.app.data.PreferredQuality
import me.yummydroid.app.data.normalized
import me.yummydroid.app.data.readAppSettings
import me.yummydroid.app.data.saveAppSettings
import me.yummydroid.app.defaultHomeSections
import me.yummydroid.app.restoreSectionOrder

internal class DesktopPreferences(private val store: Preferences? = null) {
    // Provider labels and host names can exceed the platform's Preferences key limit.
    private fun deadlineKey(source: String) = "download.until." + UUID.nameUUIDFromBytes(source.encodeToByteArray())
    private val transientDeadlines = mutableMapOf<String, Long>()
    val downloadCooldowns = DownloadSourceCooldowns(
        read = { key -> store?.getLong(deadlineKey(key), 0L) ?: transientDeadlines[key] ?: 0L },
        write = { key, value ->
            if (store == null) transientDeadlines[key] = value else store.putLong(deadlineKey(key), value)
        },
    )

    companion object {
        val defaultSections = defaultHomeSections
        val concurrencyChoices = DOWNLOAD_PARALLELISM_RANGE.toList()
    }

    private val exportFolders = mutableMapOf<Long?, DesktopExportFolder>()
    fun exportFolder(profileId: Long?) = exportFolders.getOrPut(profileId) { DesktopExportFolder(store, profileId) }

    private val transientSelections = mutableMapOf<String, String>()
    val playbackSelections = PlaybackSelections(
        readString = { key -> if (store == null) transientSelections[key] else store.readClientValue(key) },
        writeString = { key, value ->
            if (store == null) transientSelections[key] = value else store.writeClientValue(key, value)
        },
    )
    val resumeVisibility = DesktopResumeVisibility(store)
    val feed = DesktopFeedStorage(store)
    val search = DesktopSearchPreferences(store)
    private val persistence = store?.let(::DesktopSettingsStore)
    private var viewer by mutableStateOf<Long?>(null)
    var current by mutableStateOf(persistence?.load() ?: AppSettings())
        private set

    val uiLanguage get() = current.clientLanguage

    fun bindViewer(id: Long?) { viewer = id }

    fun save(settings: AppSettings) {
        val next = settings.normalized()
        if (next == current) return
        persistence?.saveAppSettings(next)
        current = next
    }

    var sections
        get() = homeSectionOrder(current.savedHomeSectionOrder(viewer))
        set(value) = save(current.withHomeSectionOrder(viewer, value))
    var detailsSections
        get() = current.detailsSectionOrder(viewer)
        set(value) = save(current.withDetailsSectionOrder(viewer, value))
    var downloadQuality
        get() = current.defaultQuality
        set(value) = save(current.copy(defaultQuality = value))
    var downloadConcurrency
        get() = current.downloadParallelism
        set(value) = save(current.copy(downloadParallelism = value))

    private var fullscreen by mutableStateOf(store?.getBoolean("fullscreen", false) ?: false)
    val player: DesktopPlayerOptions
        get() = DesktopPlayerOptions(fullscreen, current)

    fun changePlayerSpeed(speed: PlayerSpeed) = save(current.copy(playerSpeed = speed))

    fun changeFullscreen(enabled: Boolean) {
        if (fullscreen == enabled) return
        store?.putBoolean("fullscreen", enabled)
        fullscreen = enabled
    }
}

// java.util.prefs only stores strings. Keep the type information expected by the common codec.
private class DesktopSettingsStore(private val store: Preferences) : AppSettingsPreferences, AppSettingsPreferences.Editor {
    override val all: Map<String, Any>
        get() = buildMap {
            for (key in store.keys()) {
                if (!key.startsWith(PREFIX) || key.indexOf('.', PREFIX.length) >= 0) continue
                val raw = store.readClientValue(key) ?: continue
                val value = when (raw.firstOrNull()) {
                    's' -> raw.drop(1)
                    'i' -> raw.drop(1).toIntOrNull()
                    'b' -> raw.drop(1).toBooleanStrictOrNull()
                    else -> null
                }
                if (value != null) put(key.removePrefix(PREFIX), value)
            }
        }

    override fun edit(block: AppSettingsPreferences.Editor.() -> Unit) = block(this)
    override fun putString(key: String, value: String?) {
        if (value == null) remove(key) else put(key, "s$value")
    }
    override fun putInt(key: String, value: Int) = put(key, "i$value")
    override fun putBoolean(key: String, value: Boolean) = put(key, "b$value")
    override fun remove(key: String) {
        if (store.get(PREFIX + key, null) != null) store.writeClientValue(PREFIX + key, null)
    }
    private fun put(key: String, value: String) {
        if (store.readClientValue(PREFIX + key) != value) store.writeClientValue(PREFIX + key, value)
    }

    fun load(): AppSettings {
        val keys = store.keys()
        // These options remained separate even after other settings moved to the shared codec.
        val defaults = AppSettings(
            seekSeconds = store.getInt("seekSeconds", DEFAULT_SEEK_SECONDS),
            showContinue = store.getBoolean("showContinue", true),
            showBackdrop = store.getBoolean("showBackdrop", true),
        ).normalized()
        if (keys.any { it.startsWith(PREFIX) }) {
            val settings = readAppSettings()
            return settings.copy(
                seekSeconds = if (PREFIX + KEY_SEEK_SECONDS in keys) settings.seekSeconds else defaults.seekSeconds,
                showContinue = if (PREFIX + KEY_SHOW_CONTINUE in keys) settings.showContinue else defaults.showContinue,
                showBackdrop = if (PREFIX + KEY_SHOW_BACKDROP in keys) settings.showBackdrop else defaults.showBackdrop,
            )
        }
        if (keys.none { it in legacyKeys }) return defaults
        // Previous Windows builds used a single device layout and numeric player choices.
        val home = store.get("sections", "").split(',')
        val details = store.get("detailsSections", "").split(',').map {
            when (it) {
                "Related" -> DetailsFocusBlock.RelatedAnime.name
                "Similar" -> DetailsFocusBlock.Recommendations.name
                else -> it
            }
        }
        val speed = store.getDouble("speed", PlayerSpeed.Normal.value.toDouble())
        val subtitleScale = store.getDouble("subtitleScale", 1.0)
            .takeIf { it in DesktopPlayerOptions.subtitleChoices } ?: 1.0
        return defaults.copy(
            playerSpeed = PlayerSpeed.entries.firstOrNull { it.value.toDouble() == speed } ?: defaults.playerSpeed,
            autoplayNextEpisode = store.getBoolean("autoNext", false),
            subtitleAppearance = defaults.subtitleAppearance.copy(sizePercent = (subtitleScale * 100).toInt()),
            appearance = AppAppearance.fromName(store.get("theme", "")) ?: defaults.appearance,
            posterCardSize = PosterCardSize.fromName(store.get("size", "")) ?: defaults.posterCardSize,
            defaultQuality = PreferredQuality.fromName(store.get("downloadQuality", "")) ?: defaults.defaultQuality,
            downloadParallelism = store.getInt("downloadConcurrency", 2).takeIf { it in DOWNLOAD_PARALLELISM_RANGE } ?: 2,
        )
            .withHomeSectionOrder(null, restoreSectionOrder(home, defaultHomeSections))
            .withDetailsSectionOrder(null, restoreSectionOrder(details, defaultDetailsSectionOrder))
            .normalized()
    }

    private companion object {
        const val PREFIX = "client."
        val legacyKeys = setOf(
            "theme", "size", "sections", "detailsSections", "speed", "autoNext", "subtitleScale",
            "downloadQuality", "downloadConcurrency",
        )
    }
}
