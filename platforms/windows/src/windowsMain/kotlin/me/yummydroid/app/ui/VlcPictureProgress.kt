package me.yummydroid.app.ui

/** Track completed pictures independently of the media clock and of the colour of the last frame. */
internal class VlcPictureProgress {
    private var lastCount = -1L
    private var lastPosition = 0L
    private var lastTime = 0L
    private var firstAudioMs: Long? = null
    private var waitingSince: Long? = null
    private var bufferingSince: Long? = null
    val waiting get() = waitingSince != null

    fun reset() {
        lastCount = -1L
        firstAudioMs = null
        waitingSince = null
        bufferingSince = null
    }

    // Only the playback watchdog measures a network stall. Keep the audio position across
    // intermittent cache events because VLC may report the same timestamp for several polls.
    fun buffering(nowMs: Long) {
        if (waiting && bufferingSince == null) bufferingSince = nowMs
    }

    fun outputChanged(newPicture: Boolean) {
        // Count audio progress only for this output. Renegotiation alone cannot extend the timeout.
        firstAudioMs = null
        if (newPicture) reset()
    }

    /** Return true only when the audio clock has outpaced the picture enough to justify recovery. */
    fun observe(displayed: Boolean, count: Long, positionMs: Long, advancing: Boolean, nowMs: Long): Boolean {
        bufferingSince?.let { start ->
            waitingSince = waitingSince?.plus(nowMs - start)
            bufferingSince = null
        }
        if (displayed && !stalled(count, positionMs, nowMs)) {
            waitingSince = null
            return false
        }
        val since = waitingSince ?: nowMs.also { waitingSince = it }
        check(nowMs - since < PICTURE_TIMEOUT_MS)
        if (displayed) return true
        if (firstAudioMs == null && advancing) firstAudioMs = positionMs
        return firstAudioMs?.let { positionMs - it >= AUDIO_GRACE_MS } == true
    }

    private fun stalled(count: Long, positionMs: Long, nowMs: Long): Boolean {
        if (count != lastCount || positionMs < lastPosition) {
            lastCount = count
            lastPosition = positionMs
            lastTime = nowMs
            return false
        }
        // A position jump or a slow decoder alone does not establish that playback lost video.
        return nowMs - lastTime >= FRAME_GRACE_MS && positionMs - lastPosition >= AUDIO_GRACE_MS
    }

    private companion object {
        const val AUDIO_GRACE_MS = 2_000L
        const val FRAME_GRACE_MS = 3_000L
        const val PICTURE_TIMEOUT_MS = 10_000L
    }
}
