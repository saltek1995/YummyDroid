package me.yummydroid.app

import java.util.Locale

// CompactNumberFormatter
public fun formatViews(views: Long): String {
    return formatCompactCount(
        value = views,
        thousandSuffix = "K",
        millionSuffix = "M",
    )
}

public fun formatCompactCount(
    value: Long,
    thousandSuffix: String,
    millionSuffix: String,
): String {
    // Round at the original thresholds without creating a Formatter per visible card.
    if (value < 1_000) return value.toString()
    val millions = value >= 1_000_000
    val unit = if (millions) 1_000_000L else 1_000L
    val suffix = if (millions) millionSuffix else thousandSuffix
    val wholeThreshold = if (millions) 10_000_000L else 100_000L
    if (value >= wholeThreshold) {
        val whole = value / unit + if (value % unit >= unit / 2) 1 else 0
        return "$whole $suffix"
    }
    val tenths = (value + unit / 20) / (unit / 10)
    return "${tenths / 10}.${tenths % 10} $suffix"
}

public fun formatRating(value: Double): String {
    // Preserve Formatter rounding for scores returned with additional precision.
    val tenths = (value * 10).toInt()
    if (tenths in 0..100 && value.toBits() == (tenths / 10.0).toBits()) {
        return "${tenths / 10}.${tenths % 10}"
    }
    return String.format(Locale.US, "%.1f", value)
}

// DurationFormatter
public fun formatDuration(seconds: Int?): String? {
    if (seconds == null || seconds <= 0) return null
    val minutes = seconds / SECONDS_PER_MINUTE
    val remainingSeconds = seconds % SECONDS_PER_MINUTE
    return "$minutes:${twoDigits(remainingSeconds.toLong())}"
}

public fun formatPlaybackTime(milliseconds: Long): String {
    val totalSeconds = (milliseconds / MILLIS_PER_SECOND).coerceAtLeast(0L)
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    val minutes = (totalSeconds / SECONDS_PER_MINUTE) % MINUTES_PER_HOUR
    val hours = totalSeconds / SECONDS_PER_HOUR
    return if (hours > 0L) {
        "$hours:${twoDigits(minutes)}:${twoDigits(seconds)}"
    } else {
        "${twoDigits(minutes)}:${twoDigits(seconds)}"
    }
}

private fun twoDigits(value: Long) = if (value < 10) "0$value" else value.toString()

private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60
private const val MINUTES_PER_HOUR = 60L
private const val SECONDS_PER_HOUR = 3_600L

// ByteSizeFormatter
public data class ByteSizeUnits(
    val byteUnit: String,
    val kilobyteUnit: String,
    val megabyteUnit: String,
    val gigabyteUnit: String,
)

private val defaultByteSizeUnits = ByteSizeUnits("B", "KB", "MB", "GB")

public fun formatByteSize(bytes: Long): String = formatByteSize(bytes, defaultByteSizeUnits)

public fun formatByteSize(bytes: Long, units: ByteSizeUnits): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return when {
        safeBytes >= BYTES_PER_GIGABYTE -> String.format(
            Locale.US,
            "%.1f %s",
            safeBytes / BYTES_PER_GIGABYTE.toDouble(),
            units.gigabyteUnit,
        )
        safeBytes >= BYTES_PER_MEGABYTE -> String.format(
            Locale.US,
            "%.1f %s",
            safeBytes / BYTES_PER_MEGABYTE.toDouble(),
            units.megabyteUnit,
        )
        safeBytes >= BYTES_PER_KILOBYTE -> String.format(
            Locale.US,
            "%.0f %s",
            safeBytes / BYTES_PER_KILOBYTE.toDouble(),
            units.kilobyteUnit,
        )
        else -> "$safeBytes ${units.byteUnit}"
    }
}

private const val BYTES_PER_KILOBYTE = 1024L
private const val BYTES_PER_MEGABYTE = 1_048_576L
private const val BYTES_PER_GIGABYTE = 1_073_741_824L
