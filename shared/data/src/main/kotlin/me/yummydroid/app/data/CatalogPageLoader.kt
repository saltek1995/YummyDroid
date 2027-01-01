package me.yummydroid.app.data

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One source per result set. A network cursor never applies to saved titles.
 * Explicit offline requests also cover continuations of a local first page. */
suspend fun CatalogPageRequest.loadCatalogPage(
    saved: suspend () -> List<OfflineAnimeEntry>,
    connected: () -> Boolean = { true },
    remote: suspend () -> RepositoryContent<List<Anime>>,
): RepositoryContent<List<Anime>> {
    val operation = currentCoroutineContext()
    operation.ensureActive()
    suspend fun local(fallback: Boolean): RepositoryContent<List<Anime>> {
        val entries = saved()
        operation.ensureActive()
        return withContext(Dispatchers.Default) { entries.offlineCatalogPage(this@loadCatalogPage, fallback) }
    }
    if (filters.offlineOnly) return local(!connected())
    if (!connected()) {
        if (offset > 0) throw IOException("Нет подключения к сети.")
        return local(true)
    }
    return try {
        remote()
    } catch (failure: Exception) {
        failure.throwIfCancellation()
        operation.ensureActive()
        if (!canFallBackToSaved(failure)) throw failure
        val fallback = local(true)
        if (fallback.value.isEmpty() && connected()) throw failure
        fallback
    }
}

// A local copy cannot answer an access challenge or correct a bad request.
private fun CatalogPageRequest.canFallBackToSaved(failure: Exception): Boolean =
    offset == 0 && failure !is CaptchaRequiredException &&
        (failure !is ApiHttpException || failure.statusCode !in 400..499)
