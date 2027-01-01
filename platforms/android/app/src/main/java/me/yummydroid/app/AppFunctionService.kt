package me.yummydroid.app

import android.app.appfunctions.AppFunctionException
import android.app.appfunctions.ExecuteAppFunctionRequest
import android.app.appfunctions.ExecuteAppFunctionResponse
import android.app.appsearch.GenericDocument
import android.content.Context
import android.content.pm.SigningInfo
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.PlaybackProgress
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.toAnimeSummary

internal const val APP_FUNCTION_SEARCH = "searchAnime"
internal const val APP_FUNCTION_DETAILS = "getAnimeDetails"
internal const val APP_FUNCTION_SCHEDULE = "getUpcomingEpisodes"
internal const val APP_FUNCTION_CONTINUE = "getContinueWatching"
private const val MAX_RESULTS = 8

@RequiresApi(36)
class AppFunctionService : android.app.appfunctions.AppFunctionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onExecuteFunction(
        request: ExecuteAppFunctionRequest,
        callingPackage: String,
        callingPackageSigningInfo: SigningInfo,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException>,
    ) {
        scope.launch {
            val job = coroutineContext.job
            cancellationSignal.setOnCancelListener { job.cancel() }
            val response = try {
                ensureActive()
                val result = withTimeout(5_000) {
                    applicationContext.appFunctions().execute(request.functionIdentifier, request.parameters)
                }
                ensureActive()
                result
            } catch (error: Exception) {
                return@launch callback.onError(error.asAppFunctionError())
            } finally {
                cancellationSignal.setOnCancelListener(null)
            }
            callback.onResult(response)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

// Never pass a provider error message through to the caller. It can contain private URLs or response bodies.
@RequiresApi(36)
internal fun Exception.asAppFunctionError(): AppFunctionException = when (this) {
    is AppFunctionException -> this
    is TimeoutCancellationException -> AppFunctionException(AppFunctionException.ERROR_APP_UNKNOWN_ERROR, "Timed out")
    is CancellationException -> AppFunctionException(AppFunctionException.ERROR_CANCELLED, "Cancelled")
    else -> AppFunctionException(AppFunctionException.ERROR_APP_UNKNOWN_ERROR, "Unavailable")
}

@RequiresApi(36)
private fun Context.appFunctions(): AppFunctionRouter {
    // Keep catalog requests anonymous. The repository can mix in account data and local downloads.
    val api by lazy { YummyAnimeApi(initialContentLanguage = AppSettingsStorage(this).read().contentLanguage) }
    val history by lazy { AppFunctionHistory(this) }
    return AppFunctionRouter(
        search = { query, limit -> api.search(query, limit, 0, BrowseFilters(), authToken = null) },
        details = { id -> api.getAnime(id, token = null).toAnimeSummary() },
        schedule = { api.getSchedule() },
        allowedViewer = { history.allowedViewer() },
        latest = { history.latest(it) },
    )
}

@RequiresApi(36)
internal class AppFunctionRouter(
    private val search: suspend (String, Int) -> List<Anime>,
    private val details: suspend (Long) -> Anime,
    private val schedule: suspend () -> List<ScheduleAnime>,
    private val allowedViewer: () -> Long?,
    private val latest: (Long) -> PlaybackProgress?,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    suspend fun execute(function: String, parameters: GenericDocument): ExecuteAppFunctionResponse {
        val cards = when (function) {
            APP_FUNCTION_SEARCH -> searchCards(parameters)
            APP_FUNCTION_DETAILS -> listOf(detailCard(parameters))
            APP_FUNCTION_SCHEDULE -> upcomingCards(parameters)
            APP_FUNCTION_CONTINUE -> continueWatchingCards(parameters)
            else -> throw AppFunctionException(AppFunctionException.ERROR_FUNCTION_NOT_FOUND, "Unknown function")
        }
        val document = GenericDocument.Builder<GenericDocument.Builder<*>>("", "", "")
            .setPropertyDocument(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE, *cards.toTypedArray())
            .build()
        return ExecuteAppFunctionResponse(document)
    }

    private fun GenericDocument.requireFields(vararg names: String) {
        if (propertyNames != names.toSet()) invalid()
    }

    private fun GenericDocument.searchQuery(): String {
        requireFields("query")
        val raw = getPropertyStringArray("query")?.singleOrNull() ?: invalid()
        if (raw.length > 128 || raw.any(Char::isISOControl)) invalid()
        return raw.trim().takeIf { it.length >= 2 } ?: invalid()
    }

    private suspend fun searchCards(parameters: GenericDocument): List<GenericDocument> {
        val query = parameters.searchQuery()
        return search(query, MAX_RESULTS).asSequence()
            .filter { it.isCatalogEntry() }
            .distinctBy { it.id }.take(MAX_RESULTS).map { it.card() }.toList()
    }

    private suspend fun detailCard(parameters: GenericDocument): GenericDocument {
        parameters.requireFields("animeId")
        val id = parameters.getPropertyLongArray("animeId")?.singleOrNull()?.takeIf { it > 0 } ?: invalid()
        val anime = details(id)
        check(anime.id == id && anime.title.isNotBlank())
        return anime.card(includeDescription = true)
    }

    private suspend fun upcomingCards(parameters: GenericDocument): List<GenericDocument> {
        parameters.requireFields()
        val now = nowSeconds()
        return schedule().asSequence()
            .filter { it.nextEpisodeAtSeconds > now && it.anime.isCatalogEntry() }
            .sortedBy { it.nextEpisodeAtSeconds }.distinctBy { it.anime.id }.take(MAX_RESULTS)
            .map { it.anime.card(nextEpisode = it.nextEpisodeAtSeconds) }.toList()
    }

    private fun continueWatchingCards(parameters: GenericDocument): List<GenericDocument> {
        parameters.requireFields()
        val viewer = allowedViewer() ?: disabled()
        val progress = latest(viewer)
        val cards = listOfNotNull(progress?.toAnimeSummary()?.card(episode = progress.episode))
        if (allowedViewer() != viewer) disabled()
        return cards
    }

    private fun Anime.isCatalogEntry() = id > 0 && title.isNotBlank()

    private fun invalid(): Nothing =
        throw AppFunctionException(AppFunctionException.ERROR_INVALID_ARGUMENT, "Invalid parameters")

    private fun disabled(): Nothing =
        throw AppFunctionException(AppFunctionException.ERROR_DISABLED, "Continue watching is unavailable")

    private fun GenericDocument.Builder<*>.optionalText(name: String, value: String?, limit: Int) {
        if (!value.isNullOrBlank()) setPropertyString(name, value.take(limit))
    }

    // Only allowlisted text and a validated catalog route can leave the app.
    private fun Anime.card(
        includeDescription: Boolean = false,
        nextEpisode: Long? = null,
        episode: String? = null,
    ): GenericDocument {
        val card = GenericDocument.Builder<GenericDocument.Builder<*>>("", id.toString(), "me.yummydroid.app.AppFunctionAnime")
        card.setPropertyLong("animeId", id)
        card.setPropertyString("title", title.trim().take(256))
        card.setPropertyString("url", "${DEFAULT_SITE_BASE_URL.trimEnd('/')}/catalog/item/$id")
        card.optionalText("meta", meta, 256)
        if (includeDescription) card.optionalText("description", description, 1500)
        if (nextEpisode != null) card.setPropertyLong("nextEpisodeAtSeconds", nextEpisode)
        card.optionalText("episode", episode, 32)
        return card.build()
    }
}
