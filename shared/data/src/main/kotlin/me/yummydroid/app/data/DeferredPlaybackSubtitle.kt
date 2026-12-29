package me.yummydroid.app.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A playback-owned, single-flight subtitle load. Construction performs no work. */
class DeferredPlaybackSubtitle(private val loader: suspend (PlaybackRuntimeSession?) -> String?) {
    private val mutex = Mutex()
    private val failure = kotlinx.coroutines.flow.MutableStateFlow(false)
    val failed: kotlinx.coroutines.flow.StateFlow<Boolean> get() = failure
    private var completed = false
    private var result: String? = null

    suspend fun resolve(retryFailed: Boolean = false, session: PlaybackRuntimeSession? = null): String? = mutex.withLock {
        currentCoroutineContext().ensureActive()
        if (!completed || (retryFailed && failure.value)) {
            val loaded = try {
                loader(session)
            } catch (failure: Exception) {
                failure.throwIfCancellation()
                null
            }
            currentCoroutineContext().ensureActive()
            result = loaded
            failure.value = loaded == null
            completed = true
        }
        result
    }
}
