package me.yummydroid.app

import android.app.SearchManager
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Looper
import android.provider.BaseColumns
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.AppSettingsStorage
import me.yummydroid.app.data.BrowseFilters
import me.yummydroid.app.data.DEFAULT_SITE_BASE_URL
import me.yummydroid.app.data.YummyAnimeApi
import me.yummydroid.app.data.hasInternetConnection
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val ACTION_OPEN_SEARCH = "me.yummydroid.app.action.OPEN_SEARCH"

private const val MAX_RESULTS = 8
private const val SEARCH_TIMEOUT_MS = 2_500L

private val suggestionColumns = arrayOf(
    BaseColumns._ID,
    SearchManager.SUGGEST_COLUMN_TEXT_1,
    SearchManager.SUGGEST_COLUMN_TEXT_2,
    SearchManager.SUGGEST_COLUMN_INTENT_ACTION,
    SearchManager.SUGGEST_COLUMN_INTENT_DATA,
    SearchManager.SUGGEST_COLUMN_QUERY,
    SearchManager.SUGGEST_COLUMN_PRODUCTION_YEAR,
    SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE,
    SearchManager.SUGGEST_COLUMN_SHORTCUT_ID,
)

/** SearchManager calls this provider on a worker thread, including from the system search UI. */
class AnimeSearchProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri): String? =
        if (uri.isSuggestionUri(context?.packageName)) SearchManager.SUGGEST_MIME_TYPE else null

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor = query(uri, projection, selection, selectionArgs, sortOrder, null)

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
        cancellationSignal: CancellationSignal?,
    ): Cursor {
        val app = context ?: return MatrixCursor(suggestionColumns)
        if (Looper.myLooper() == Looper.getMainLooper()) return MatrixCursor(suggestionColumns)
        return animeSuggestions(app.packageName, uri, selectionArgs, cancellationSignal) { query, limit ->
            if (!app.hasInternetConnection()) return@animeSuggestions emptyList()
            // Deliberately use the anonymous API. Repository searches can include account or offline data.
            val language = AppSettingsStorage(app).read().contentLanguage
            YummyAnimeApi(initialContentLanguage = language).search(query, limit, 0, BrowseFilters(), authToken = null)
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}

private fun Uri.isSuggestionUri(packageName: String?): Boolean =
    packageName != null && scheme == ContentResolver.SCHEME_CONTENT && authority == "$packageName.search" &&
        pathSegments.size in 1..2 && pathSegments.first() == SearchManager.SUGGEST_URI_PATH_QUERY

private inline fun suggestionCursor(populate: (MatrixCursor) -> Unit): Cursor {
    val cursor = MatrixCursor(suggestionColumns, MAX_RESULTS)
    return try {
        cursor.also(populate)
    } catch (failure: Throwable) {
        cursor.close()
        throw failure
    }
}

internal fun animeSuggestions(
    packageName: String,
    uri: Uri,
    selectionArgs: Array<out String>?,
    signal: CancellationSignal?,
    search: suspend (String, Int) -> List<Anime>,
): Cursor = suggestionCursor { cursor ->
    if (!uri.isSuggestionUri(packageName)) return@suggestionCursor
    val query = uri.suggestionQuery(selectionArgs) ?: return@suggestionCursor
    val limit = uri.suggestionLimit()
    if (limit <= 0) return@suggestionCursor
    signal?.throwIfCanceled()
    val titles = try {
        runBlocking {
            val job = coroutineContext.job
            signal?.setOnCancelListener { job.cancel() }
            withTimeoutOrNull(SEARCH_TIMEOUT_MS) { search(query, limit) }.orEmpty()
        }
    } catch (_: Exception) {
        signal?.throwIfCanceled()
        return@suggestionCursor
    } finally {
        signal?.setOnCancelListener(null)
    }
    signal?.throwIfCanceled()
    titles.asSequence().filter { it.id > 0 && it.title.isNotBlank() }.distinctBy { it.id }.take(limit).forEach {
        cursor.addRow(it.suggestionRow())
    }
}

private fun Uri.suggestionQuery(selectionArgs: Array<out String>?): String? {
    val query = (pathSegments.getOrNull(1) ?: selectionArgs?.singleOrNull())?.trim() ?: return null
    return query.takeIf { it.length in 2..128 && it.none(Char::isISOControl) }
}

private fun Uri.suggestionLimit(): Int {
    val requested = getQueryParameter(SearchManager.SUGGEST_PARAMETER_LIMIT) ?: return MAX_RESULTS
    return requested.toIntOrNull()?.coerceAtMost(MAX_RESULTS) ?: 0
}

private fun Anime.suggestionRow(): Array<Any?> {
    // A selected result always targets the app's validated catalog route. Never forward a server URL as an intent.
    val link = "${DEFAULT_SITE_BASE_URL.trimEnd('/')}/catalog/item/$id"
    val poster = posterUrl.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }
    return arrayOf(
        id, title, meta, Intent.ACTION_VIEW, link, title, year,
        poster?.toString(), SearchManager.SUGGEST_NEVER_MAKE_SHORTCUT,
    )
}
