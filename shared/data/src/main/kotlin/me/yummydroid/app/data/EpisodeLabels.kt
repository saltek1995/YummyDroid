package me.yummydroid.app.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

data class EpisodeLabels(val fillers: Set<Int> = emptySet(), val recaps: Set<Int> = emptySet())

private val episodeSource by lazy { TenraiEpisodeSource() }

suspend fun loadEpisodeLabels(myAnimeListId: Long): EpisodeLabels = withContext(Dispatchers.IO) {
    episodeSource.labels(myAnimeListId)
}

// Separate client: no app session, provider headers, cookies or redirects.
internal class TenraiEpisodeSource(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(5, TimeUnit.SECONDS)
        .build(),
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Cached(val labels: EpisodeLabels, val expiresAt: Long)

    private val lock = Mutex()
    private val cache = LinkedHashMap<Long, Cached>(32, 0.75f, true)
    private var nextRequestAt = Long.MIN_VALUE
    private var retryAfter = Long.MIN_VALUE

    suspend fun labels(myAnimeListId: Long): EpisodeLabels = lock.withLock {
        if (myAnimeListId <= 0L) return@withLock EpisodeLabels()
        cache[myAnimeListId]?.takeIf { it.expiresAt > nowMs() }?.let { return@withLock it.labels }
        if (nowMs() < retryAfter) return@withLock EpisodeLabels()
        val fillers = mutableSetOf<Int>()
        val recaps = mutableSetOf<Int>()
        val complete = try {
            withTimeoutOrNull(12_000L) {
                // Ask for marked episodes only, even when the title has thousands of episodes.
                for (filter in listOf("filler", "recap")) {
                    for (page in 1..3) {
                        if (!readPage(myAnimeListId, filter, page, fillers, recaps)) break
                    }
                }
                true
            } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        currentCoroutineContext().ensureActive()
        // Keep verified rows on partial failure, but allow another attempt sooner.
        val labels = EpisodeLabels(fillers, recaps)
        val ttl = if (complete) TimeUnit.HOURS.toMillis(12) else TimeUnit.MINUTES.toMillis(5)
        cache[myAnimeListId] = Cached(labels, nowMs() + ttl)
        if (cache.size > 64) cache.remove(cache.keys.first())
        labels
    }

    // https://api.tenrai.org/documentation/endpoints/anime-id-episodes
    // The path takes the MAL anime ID. Each row's mal_id is the episode number.
    private suspend fun readPage(
        malId: Long,
        filter: String,
        page: Int,
        fillers: MutableSet<Int>,
        recaps: MutableSet<Int>,
    ): Boolean {
        val request = Request.Builder()
            .url("https://api.tenrai.org/v1/anime/$malId/episodes?$filter=true&page=$page")
            .header("Accept", "application/json")
            .build()
        val now = nowMs()
        if (nextRequestAt > now) delay(nextRequestAt - now)
        nextRequestAt = nowMs() + 550L
        return client.withCancellableResponse(request) { response ->
            if (response.code == 429 || response.code == 503) {
                val seconds = response.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 86_400L) ?: 60L
                retryAfter = nowMs() + seconds * 1_000L
            }
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val source = response.body.source()
            if (source.request(1_048_577L)) throw IOException("Episode metadata too large")
            val result = Json.parseToJsonElement(source.readUtf8()).jsonObject
            val marked = JsonPrimitive(true)
            for (item in result.getValue("data").jsonArray) {
                val row = item as? JsonObject ?: continue
                val number = (row["mal_id"] as? JsonPrimitive)?.takeUnless { it.isString }
                    ?.content?.toIntOrNull()?.takeIf { it > 0 } ?: continue
                if (row["filler"] == marked) fillers += number
                if (row["recap"] == marked) recaps += number
            }
            result["pagination"]?.jsonObject?.get("has_next_page") == marked
        }
    }
}
