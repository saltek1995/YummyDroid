package me.yummydroid.app.data

import kotlinx.serialization.Serializable

@Serializable
data class SubtitleAppearance(
    val sizePercent: Int = 100,
    val foreground: SubtitleForeground = SubtitleForeground.White,
    val background: SubtitleBackground = SubtitleBackground.Transparent,
    val edge: SubtitleEdge = SubtitleEdge.Outline,
    val bottomPaddingPercent: Int = 8,
) {
    fun normalized(): SubtitleAppearance = copy(
        sizePercent = ((sizePercent.coerceIn(SizeRange) + SIZE_STEP / 2) / SIZE_STEP) * SIZE_STEP,
        bottomPaddingPercent = bottomPaddingPercent.coerceIn(BottomPaddingRange),
    )

    companion object {
        const val SIZE_STEP = 5
        val SizeRange = 50..200
        val BottomPaddingRange = 0..40
    }
}

@Serializable
enum class SubtitleForeground { White, Yellow, Cyan }

@Serializable
enum class SubtitleBackground { Transparent, Translucent, Black }

@Serializable
enum class SubtitleEdge { Outline, Shadow, None }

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
    X05("0.5x", 0.5f),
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
