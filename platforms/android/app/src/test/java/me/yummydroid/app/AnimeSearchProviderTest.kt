package me.yummydroid.app

import android.app.Application
import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.BaseColumns
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.yield
import me.yummydroid.app.data.Anime
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowCloseGuard
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AnimeSearchProviderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val base get() = Uri.parse("content://${app.packageName}.search/search_suggest_query")

    @Test
    fun suggestionsContainPublicMetadataAndOpenOnlyTheSelectedCatalogId() {
        val uri = base.buildUpon().appendPath("  星 / Space  ").appendQueryParameter("limit", "2").build()
        val result = animeSuggestions(app.packageName, uri, null, null) { query, limit ->
            assertEquals("星 / Space", query)
            assertEquals(2, limit)
            listOf(
                title(0), title(1).copy(title = ""), title(12), title(12),
                title(13).copy(posterUrl = "https://images.example/file?token=private"), title(14),
            )
        }
        result.use {
            assertFalse(it.isClosed)
            assertEquals(2, it.count)
            assertTrue(it.moveToFirst())
            assertEquals(12L, it.getLong(it.getColumnIndexOrThrow(BaseColumns._ID)))
            assertEquals("Public 12", it.getString(it.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_TEXT_1)))
            assertEquals("https://images.example/12.webp", it.getString(it.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_RESULT_CARD_IMAGE)))
            val action = it.getString(it.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_INTENT_ACTION))
            val data = it.getString(it.getColumnIndexOrThrow(SearchManager.SUGGEST_COLUMN_INTENT_DATA))
            assertEquals(Intent.ACTION_VIEW, action)
            val request = Intent(action, Uri.parse(data)).toMainActivityRequest()
            assertEquals(AnimeOpenTarget(12), request.animeTarget)
            assertNull(request.video)
            do {
                for (column in 0 until it.columnCount) assertFalse(it.getString(column).orEmpty().contains("private"))
            } while (it.moveToNext())
        }
    }

    @Test
    fun selectionArgsSupportBoundedSuggestionsAndRejectUnrelatedPaths() {
        val uri = base.buildUpon().appendQueryParameter("limit", "1000").build()
        animeSuggestions(app.packageName, uri, arrayOf("  Test  "), null) { query, limit ->
            assertEquals("Test", query)
            assertEquals(8, limit)
            (1L..16L).map(::title)
        }.use { assertEquals(8, it.count) }
        val invalid = listOf(
            base, Uri.withAppendedPath(base, "a"), Uri.withAppendedPath(base, "x".repeat(129)),
            Uri.parse("$base/a/b"), Uri.parse("$base/text?limit=0"),
            Uri.parse("content://other/search_suggest_query/text"),
            Uri.parse("content://${app.packageName}.search/history/text"),
        )
        for (request in invalid) {
            animeSuggestions(app.packageName, request, null, null) { _, _ ->
                throw AssertionError("Unexpected search for $request")
            }.use { assertEquals(0, it.count) }
        }
    }

    @Test
    fun networkFailureReturnsAnOpenEmptyCursor() {
        val uri = Uri.withAppendedPath(base, "example")
        animeSuggestions(app.packageName, uri, null, null) { _, _ -> throw IOException("offline") }
            .use {
                assertFalse(it.isClosed)
                assertEquals(0, it.count)
            }
    }

    @Test
    fun cancellationBeforeOrDuringSearchClosesTheUnreturnedCursor() {
        val uri = Uri.withAppendedPath(base, "example")
        val guards = ShadowCloseGuard.getErrors().size
        val canceled = CancellationSignal().apply { cancel() }
        assertFailsWith<OperationCanceledException> {
            animeSuggestions(app.packageName, uri, null, canceled) { _, _ ->
                throw AssertionError("Search started after cancellation")
            }
        }
        assertEquals(guards, ShadowCloseGuard.getErrors().size)

        val signal = CancellationSignal()
        assertFailsWith<OperationCanceledException> {
            animeSuggestions(app.packageName, uri, null, signal) { _, _ ->
                signal.cancel()
                yield()
                throw AssertionError("Search continued after cancellation")
            }
        }
        assertEquals(guards, ShadowCloseGuard.getErrors().size)
    }

    @Test
    @Config(sdk = [24])
    fun systemSearchRemainsAvailableBeforeLauncherShortcuts() {
        val activity = ComponentName(app, MainActivity::class.java)
        val info = app.packageManager.getActivityInfo(activity, PackageManager.GET_META_DATA)
        val metadata = assertNotNull(info.metaData)
        app.resources.getXml(metadata.getInt("android.app.searchable")).use { xml ->
            var event = xml.next()
            while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT) event = xml.next()
            assertEquals(XmlPullParser.START_TAG, event)
            assertEquals("searchable", xml.name)
            val authority = xml.getAttributeResourceValue(
                "http://schemas.android.com/apk/res/android", "searchSuggestAuthority", 0,
            )
            assertEquals("${app.packageName}.search", app.getString(authority))
        }
        val search = Intent(Intent.ACTION_SEARCH).setPackage(app.packageName)
        val target = assertNotNull(app.packageManager.resolveActivity(search, 0)).activityInfo
        assertEquals(activity, ComponentName(target.packageName, target.name))
    }

    @Test
    @Config(sdk = [25, 35])
    fun searchableProviderAndLauncherShortcutUseTheCurrentApplicationId() {
        val manager = app.packageManager
        val provider = assertNotNull(manager.resolveContentProvider("${app.packageName}.search", 0))
        assertEquals(AnimeSearchProvider::class.java.name, provider.name)
        assertTrue(provider.exported)
        assertEquals("android.permission.GLOBAL_SEARCH", provider.readPermission)
        assertEquals(provider.authority, app.getString(R.string.search_suggest_authority))
        val activity = ComponentName(app, MainActivity::class.java)
        val metadata = assertNotNull(manager.getActivityInfo(activity, PackageManager.GET_META_DATA).metaData)
        assertEquals(R.xml.searchable, metadata.getInt("android.app.searchable"))
        app.resources.getXml(metadata.getInt("android.app.shortcuts")).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == XmlPullParser.START_TAG && xml.name == "intent") {
                    val shortcut = Intent.parseIntent(app.resources, xml, xml)
                    assertEquals(activity, shortcut.component)
                    assertTrue(shortcut.toMainActivityRequest().openSearch)
                    return
                }
            }
            throw AssertionError("Missing search shortcut")
        }
    }

    @Test
    fun submittedSearchIgnoresUnrelatedNavigationExtras() {
        val intent = Intent(Intent.ACTION_SEARCH)
            .putExtra(SearchManager.QUERY, "  Star  ")
            .putExtra("anime_id", 5L)
            .putExtra("video_url", "https://example.test/video")
        val request = intent.toMainActivityRequest()
        assertEquals("Star", request.searchQuery)
        assertFalse(request.openSearch)
        assertNull(request.animeTarget)
        assertNull(request.video)
    }

    private fun title(id: Long) = Anime(
        id = id, title = "Public $id", description = "private", posterUrl = "https://images.example/$id.webp",
        animeUrl = "intent://private", year = 2025, rating = 9.0, userRating = 8, views = 123,
        status = "Released", type = "TV", genres = emptyList(), blockedIn = emptyList(),
    )
}
