package me.yummydroid.app.data

import java.util.Locale

const val MAX_DOWNLOAD_PARALLELISM = 4
val DOWNLOAD_PARALLELISM_RANGE = 1..MAX_DOWNLOAD_PARALLELISM
const val DEFAULT_WATCHED_THRESHOLD_PERCENT = 95
val WATCHED_THRESHOLD_PERCENT_RANGE = 50..100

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
