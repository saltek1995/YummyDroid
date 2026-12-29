package me.yummydroid.app.data

sealed interface WatchedPolicy {
    data class Percent(val percent: Int = DEFAULT_WATCHED_THRESHOLD_PERCENT) : WatchedPolicy

    data class RemainingTime(
        val shortSeconds: Int = 30,
        val regularSeconds: Int = 90,
        val featureSeconds: Int = 300,
    ) : WatchedPolicy {
        fun secondsFor(durationMs: Long): Int = when {
            durationMs < 10 * 60_000L -> shortSeconds
            durationMs < 60 * 60_000L -> regularSeconds
            else -> featureSeconds
        }

        fun normalized() = copy(
            shortSeconds = shortSeconds.snapToStep(SHORT_RANGE),
            regularSeconds = regularSeconds.snapToStep(REGULAR_RANGE),
            featureSeconds = featureSeconds.snapToStep(FEATURE_RANGE),
        )

        private fun Int.snapToStep(range: IntRange): Int =
            (coerceIn(range) + STEP_SECONDS / 2) / STEP_SECONDS * STEP_SECONDS

        companion object {
            const val STEP_SECONDS = 5
            val SHORT_RANGE = 0..120
            val REGULAR_RANGE = 0..300
            val FEATURE_RANGE = 0..600
        }
    }
}
