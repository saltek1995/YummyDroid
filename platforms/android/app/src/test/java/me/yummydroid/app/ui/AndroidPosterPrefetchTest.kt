package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import me.yummydroid.app.IMAGE_RETRY_ENABLED_PARAMETER
import org.junit.After
import org.junit.Test
import org.robolectric.RuntimeEnvironment

class AndroidPosterPrefetchTest : RobolectricComposeFixture() {
    private val app = RuntimeEnvironment.getApplication()
    private val memory = MemoryCache.Builder(app).maxSizeBytes(1_048_576).build()
    private val loader = ImageLoader.Builder(app)
        .memoryCache(memory)
        .okHttpClient { error("Poster fixtures must stay local") }
        .build()
    private val requests = mutableListOf<ImageRequest>()
    private val requestedUrls get() = requests.map { it.data.toString() }
    private val nextRow = mutableStateOf(emptyList<String>())
    private val active = mutableStateOf(true)

    @After
    fun releaseLoader() {
        Coil.reset()
        loader.shutdown()
    }

    @Test
    fun offlineGuestSkipsFailedUrlsAndReusesSuccessfulPostersUntilEviction() {
        val missing = "fixture:missing"
        val cover = "fixture:cover"
        val extra = "fixture:extra"
        showGrid(listOf(missing, missing, cover)) { request ->
            if (request.data == missing) ErrorResult(null, request, IOException("Offline cache miss"))
            else cachePoster(request)
        }
        compose.runOnIdle {
            assertEquals(listOf(missing, cover), requestedUrls)
            for (request in requests) {
                assertEquals(CachePolicy.DISABLED, request.networkCachePolicy)
                assertEquals(false, request.parameters.entry(IMAGE_RETRY_ENABLED_PARAMETER)?.value)
            }
            val card = posterImageRequest(app, cover, 80, CachePolicy.DISABLED)
            assertNotNull(memory[assertNotNull(card.memoryCacheKey)])
            nextRow.value = listOf(missing, cover, extra)
        }
        compose.runOnIdle {
            assertEquals(listOf(missing, cover, extra), requestedUrls)
            memory.clear()
            nextRow.value = listOf(missing, cover, cover)
        }
        compose.runOnIdle { assertEquals(listOf(missing, cover, extra, cover), requestedUrls) }
    }

    @Test
    fun leavingTheShelfCancelsPendingWorkAndReturningUsesTheLatestRow() {
        val pending = "fixture:pending"
        val replacement = "fixture:replacement"
        var cancelled = false
        showGrid(listOf(pending, "fixture:stale", "fixture:old")) { request ->
            if (request.data == pending) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
            cachePoster(request)
        }
        compose.runOnIdle {
            assertEquals(listOf(pending), requestedUrls)
            active.value = false
        }
        compose.runOnIdle {
            assertTrue(cancelled)
            nextRow.value = listOf(" ", replacement, replacement)
        }
        compose.runOnIdle {
            assertEquals(listOf(pending), requestedUrls)
            active.value = true
        }
        compose.runOnIdle { assertEquals(listOf(pending, replacement), requestedUrls) }
    }

    private fun showGrid(row: List<String>, load: suspend (ImageRequest) -> ImageResult) {
        nextRow.value = row
        Coil.setImageLoader(object : ImageLoader by loader {
            override suspend fun execute(request: ImageRequest): ImageResult {
                requests += request
                return load(request)
            }
        })
        setEnglishContent(LocalViewerId provides null, LocalImageNetworkAllowed provides false) {
            val grid = rememberLazyGridState()
            val posters = listOf("fixture:one", "fixture:two", "fixture:three") + nextRow.value
            // Exactly one visible row, so prefetch should only visit the next three posters.
            LazyVerticalGrid(GridCells.Fixed(3), Modifier.requiredSize(240.dp, 120.dp), state = grid) {
                items(posters.size) { Spacer(Modifier.height(120.dp)) }
            }
            CompositionLocalProvider(LocalShelfPrefetchEnabled provides active.value) {
                BrowsePosterPrefetch(grid, posters, { it }, columnsCount = 3, posterWidthPx = 80, enabled = true)
            }
        }
    }

    private fun cachePoster(request: ImageRequest): SuccessResult {
        val bitmap = Bitmap.createBitmap(80, 120, Bitmap.Config.ARGB_8888)
        memory[assertNotNull(request.memoryCacheKey)] = MemoryCache.Value(bitmap)
        return SuccessResult(BitmapDrawable(app.resources, bitmap), request, DataSource.DISK)
    }
}
