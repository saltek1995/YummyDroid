package me.yummydroid.app

import coil.intercept.Interceptor
import coil.network.HttpException
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import java.time.Clock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import me.yummydroid.app.data.ImageRetryPolicy

internal const val IMAGE_RETRY_ENABLED_PARAMETER = "yummydroid.imageRetryEnabled"

/** Retries one visible image request without restarting its Compose painter or lifecycle. */
internal class ImageRetryInterceptor(
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val clock: Clock = Clock.systemUTC(),
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        currentCoroutineContext().ensureActive()
        var result = chain.proceed(request)
        if (!request.canRetry()) return result

        val retry = ImageRetryPolicy(pause, clock)
        while (true) {
            val failure = (result as? ErrorResult)?.throwable ?: return result
            if (!retry.retry(failure, (failure as? HttpException)?.response)) return result
            // Failed I/O may have left unusable bytes on disk. Fetch afresh while
            // preserving cache keys and allowing a successful response to repair that entry.
            val retryRequest = request.newBuilder()
                .diskCachePolicy(if (request.diskCachePolicy.writeEnabled) CachePolicy.WRITE_ONLY else CachePolicy.DISABLED)
                .build()
            result = chain.proceed(retryRequest)
        }
    }

    private fun ImageRequest.canRetry(): Boolean {
        val url = data.toString()
        return (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) &&
            networkCachePolicy.readEnabled && parameters.entry(IMAGE_RETRY_ENABLED_PARAMETER)?.value != false
    }
}
