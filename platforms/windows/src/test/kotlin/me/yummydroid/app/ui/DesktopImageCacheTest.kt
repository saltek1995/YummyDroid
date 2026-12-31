package me.yummydroid.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withTimeout
import me.yummydroid.app.ContentContext
import me.yummydroid.app.data.AppSettings
import me.yummydroid.app.data.SiteHistoryMode
import org.jetbrains.skia.Bitmap

class DesktopImageCacheTest {
    // Construct native pixels just like the decoder, even before a window exists.
    private fun bitmap(width: Int, height: Int, color: Color = Color.Black): ImageBitmap {
        val pixels = Bitmap()
        check(pixels.allocN32Pixels(width, height))
        return pixels.erase(color.toArgb()).setImmutable().asComposeImageBitmap()
    }

    @Test fun smallResizesReuseTheSameDecodeButFullSizeIsSeparate() = runBlocking {
        val widths = mutableListOf<Int?>()
        val cache = DesktopImageCache { _, width, _ ->
            widths += width
            bitmap(2, 3)
        }
        for (width in listOf(36, 44, 58, 64, 65, 87, 96, 116, 128, 144, 192)) {
            cache.load(desktopImageKey("cover", width))
        }
        val poster = cache.load(desktopImageKey("cover", 220))
        assertSame(poster, cache.load(desktopImageKey("cover", 256)))
        for (width in listOf(257, 384, 385, 513, 769, 1100, null)) {
            cache.load(desktopImageKey("cover", width))
        }
        assertEquals(listOf(64, 96, 128, 192, 256, 384, 512, 768, 1024, null), widths)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun rowImagesUsePhysicalPixelsBeforeTheFirstFetch() = runBlocking(Dispatchers.Swing) {
        val requests = ConcurrentLinkedQueue<DesktopImageKey>()
        val cache = DesktopImageCache { url, width, _ ->
            requests.add(DesktopImageKey(url, width))
            val pixels = width ?: 1024
            bitmap(pixels, if (url == "avatar") pixels else pixels * 3 / 2)
        }
        val scene = ImageComposeScene(320, 240, Density(2f), coroutineContext = coroutineContext) {
            Box(Modifier.fillMaxSize()) {
                PosterImage("avatar", null, Modifier.size(44.dp), cornerRadius = 22.dp, cache = cache)
                PosterImage("download", null, Modifier.width(58.dp).aspectRatio(2f / 3f), cache = cache)
            }
        }
        try {
            var time = 0L
            withTimeout(5_000) {
                do {
                    scene.render(time).close()
                    time += 16_000_000L
                    delay(10)
                } while (requests.size < 2 || requests.any { cache.peek(it) == null })
            }
            assertEquals(
                listOf(DesktopImageKey("avatar", 96), DesktopImageKey("download", 128)),
                requests.sortedBy { it.url },
            )
            assertEquals((96L * 96 + 128L * 192) * 4, cache.memoryBytes())
        } finally {
            scene.close()
        }
    }

    @Test fun entryAndPixelBudgetsEvictInAccessOrderAndSkipOversizedImages() = runBlocking {
        val small = bitmap(2, 2)
        val medium = bitmap(3, 3)
        val oversized = bitmap(4, 4)
        val cache = DesktopImageCache(posterBytes = 48, posterEntries = 2) { url, _, _ ->
            when (url) {
                "medium" -> medium
                "oversized" -> oversized
                else -> small
            }
        }
        val a = desktopImageKey("a", 220)
        val b = desktopImageKey("b", 220)
        val c = desktopImageKey("c", 220)
        cache.load(a)
        cache.load(b)
        assertSame(small, cache.peek(a))
        cache.load(c)
        assertNull(cache.peek(b))
        assertEquals(32L, cache.memoryBytes())
        val huge = desktopImageKey("oversized", 220)
        assertSame(oversized, cache.load(huge))
        assertNull(cache.peek(huge))
        assertSame(small, cache.peek(a))
        assertSame(small, cache.peek(c))
        cache.load(desktopImageKey("medium", 220))
        assertNull(cache.peek(a))
        assertNull(cache.peek(c))
        assertEquals(36L, cache.memoryBytes())
    }

    @Test fun highDpiCatalogSurvivesOpeningALargeGallery() = runBlocking {
        // Reuse test pixels while charging each key its full decoded size.
        val poster = bitmap(512, 768)
        val screenshot = bitmap(1920, 1080)
        val cache = DesktopImageCache { _, width, _ -> if (width == null) screenshot else poster }
        val catalog = List(100) { desktopImageKey("poster-$it", 420) }
        catalog.forEach { cache.load(it) }
        repeat(24) { cache.load(desktopImageKey("screenshot-$it", null)) }
        assertNull(cache.peek(desktopImageKey("screenshot-0", null)))
        assertSame(screenshot, cache.peek(desktopImageKey("screenshot-23", null)))
        catalog.forEach { assertSame(poster, cache.peek(it)) }
        assertEquals(100L * 512 * 768 * 4 + 4L * 1920 * 1080 * 4, cache.memoryBytes())
    }

    @Test fun unsuccessfulLoadsAreNotCached() = runBlocking {
        val key = desktopImageKey("cover", 210)
        val bitmap = bitmap(4, 6)
        var attempts = 0
        val cache = DesktopImageCache { _, _, _ -> if (++attempts == 1) null else bitmap }
        assertNull(cache.load(key))
        assertNull(cache.peek(key))
        assertSame(bitmap, cache.load(key))
        assertSame(bitmap, cache.peek(key))
        assertEquals(2, attempts)
    }

    @Test fun offlineCardSharesPixelsButNeverSubscribesToAPendingNetworkRequest() = runBlocking {
        withTimeout(5_000) {
            val key = desktopImageKey("cover", 210)
            val started = CompletableDeferred<Unit>()
            val available = CompletableDeferred<ImageBitmap>()
            val attempts = ConcurrentLinkedQueue<Boolean>()
            val cache = DesktopImageCache { _, _, allowNetwork ->
                attempts.add(allowNetwork)
                if (!allowNetwork) null else {
                    started.complete(Unit)
                    available.await()
                }
            }
            val online = async { cache.load(key) }
            started.await()
            assertNull(cache.load(key, allowNetwork = false))
            val image = bitmap(2, 3)
            available.complete(image)
            assertSame(image, online.await())
            assertSame(image, cache.load(key, allowNetwork = false))
            assertEquals(listOf(true, false), attempts.toList())
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun savedLibraryCancelsOnlineCoverAndReconnectRetriesTheOriginalFrame() = runBlocking(Dispatchers.Swing) {
        val calls = ConcurrentLinkedQueue<Pair<String, Boolean>>()
        val cancelled = CompletableDeferred<Unit>()
        val image = bitmap(8, 8)
        val cache = DesktopImageCache { url, _, allowNetwork ->
            calls.add(url to allowNetwork)
            when {
                !allowNetwork -> null
                calls.size == 1 -> try { awaitCancellation() } finally { cancelled.complete(Unit) }
                else -> image
            }
        }
        var saved by mutableStateOf(false)
        var session by mutableStateOf(ContentContext(profileId = 1L))
        var gallery by mutableStateOf(false)
        val scene = ImageComposeScene(8, 8, Density(1f), coroutineContext = coroutineContext) {
            ClientApp(AppSettings(), session, emptyMap(), null, SiteHistoryMode.Disabled, { _, _ -> }) {
                CompositionLocalProvider(imageNetworkAccess(saved)) {
                    if (gallery) {
                        CompositionLocalProvider(LocalScreenshotFallbacks provides mapOf("full" to "small")) {
                            PosterImage(
                                "full", null, Modifier.fillMaxSize(), cache = cache,
                                artwork = ArtworkFrame(ArtworkPage.Current, 0, null) {},
                            )
                        }
                    } else PosterImage("cover", null, Modifier.fillMaxSize(), fallbackId = 1L, cache = cache)
                }
            }
        }
        var time = 0L
        suspend fun renderUntil(done: () -> Boolean) = withTimeout(5_000) {
            do {
                scene.render(time).close()
                time += 16_000_000L
                delay(10)
            } while (!done())
        }
        try {
            renderUntil { calls.isNotEmpty() }
            saved = true
            renderUntil { cancelled.isCompleted && calls.size >= 2 }
            saved = false
            renderUntil { cache.peek(desktopImageKey("cover", 8)) != null }
            session = ContentContext(offline = true)
            gallery = true
            renderUntil { calls.size >= 5 }
            session = ContentContext(offline = false)
            renderUntil { cache.peek(desktopImageKey("full", null)) != null }
            assertEquals(listOf(
                "cover" to true, "cover" to false, "cover" to true,
                "full" to false, "small" to false, "full" to true,
            ), calls.toList())
        } finally {
            scene.close()
        }
    }

    @Test fun oneCardLeavingDoesNotCancelAnotherCardsRequest() = runBlocking {
        withTimeout(5_000) {
            val key = desktopImageKey("cover", 210)
            val started = CompletableDeferred<Unit>()
            val available = CompletableDeferred<ImageBitmap>()
            val attempts = AtomicInteger()
            val cache = DesktopImageCache { _, _, _ ->
                attempts.incrementAndGet()
                started.complete(Unit)
                available.await()
            }
            val first = async(start = CoroutineStart.UNDISPATCHED) { cache.load(key) }
            started.await()
            val second = async(start = CoroutineStart.UNDISPATCHED) { cache.load(key) }
            first.cancelAndJoin()
            val bitmap = bitmap(2, 3)
            available.complete(bitmap)
            assertSame(bitmap, second.await())
            assertSame(bitmap, cache.peek(key))
            assertEquals(1, attempts.get())
        }
    }

    @Test fun leavingCancelsBothActiveAndWaitingRequests() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val fetched = ConcurrentLinkedQueue<String>()
            val bitmap = bitmap(2, 3)
            val cache = DesktopImageCache(parallelism = 1) { url, _, _ ->
                fetched.add(url)
                if (url == "active") {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
                bitmap
            }
            fun subscribe(url: String) = async(start = CoroutineStart.UNDISPATCHED) {
                cache.load(desktopImageKey(url, 240))
            }
            val active = subscribe("active")
            started.await()
            subscribe("queued").cancelAndJoin()
            val next = subscribe("next")
            active.cancelAndJoin()
            cancelled.await()
            assertSame(bitmap, next.await())
            assertEquals(listOf("active", "next"), fetched.toList())
        }
    }

    @Test fun clearingBothPoolsDoesNotCacheLateResultsOrInterruptTheView() = runBlocking {
        withTimeout(5_000) {
            val late = desktopImageKey("loading", 230)
            val available = CompletableDeferred<Unit>()
            val bitmap = bitmap(2, 3)
            val cache = DesktopImageCache { url, _, _ ->
                if (url == late.url) available.await()
                bitmap
            }
            cache.load(desktopImageKey("poster", 230))
            cache.load(desktopImageKey("backdrop", null))
            assertEquals(48L, cache.memoryBytes())
            val loading = async(start = CoroutineStart.UNDISPATCHED) { cache.load(late) }
            cache.clear()
            available.complete(Unit)
            assertSame(bitmap, loading.await())
            assertEquals(0L, cache.memoryBytes())
            assertNull(cache.peek(late))
            cache.load(late)
            assertSame(bitmap, cache.peek(late))
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun firstFrameAfterReentryShowsTheCachedCoverAndNeverARecycledUrl() = runBlocking(Dispatchers.Swing) {
        val red = bitmap(8, 8, Color.Red)
        val blue = bitmap(8, 8, Color.Blue)
        val calls = AtomicInteger()
        val larger = CompletableDeferred<ImageBitmap>()
        val cache = DesktopImageCache { url, width, _ ->
            calls.incrementAndGet()
            if (url == "red" && width == 384) return@DesktopImageCache larger.await()
            when (url) {
                "red" -> red
                "blue" -> blue
                else -> awaitCancellation()
            }
        }
        cache.load(desktopImageKey("red", 220))
        cache.load(desktopImageKey("blue", 220))
        var cover by mutableStateOf<String?>("red")
        var width by mutableStateOf(225)
        val scene = ImageComposeScene(8, 8, Density(1f), coroutineContext = coroutineContext) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                cover?.let {
                    PosterImage(it, null, Modifier.fillMaxSize(), posterWidthPx = width, fallbackId = 1L, cache = cache)
                }
            }
        }
        var time = 0L
        fun frame(expected: Color) {
            scene.render(time).use { image ->
                Bitmap.makeFromImage(image).use { pixels ->
                    assertEquals(expected.toArgb(), pixels.getColor(4, 4), "Cover $cover")
                }
            }
            time += 16_000_000L
        }
        try {
            frame(Color.Red)
            cover = null
            frame(Color.Black)
            cover = "red"
            frame(Color.Red)
            cover = "blue"
            frame(Color.Blue)
            assertEquals(2, calls.get())
            cover = "pending"
            frame(Color.Black)
            cover = "red"
            frame(Color.Red)
            width = 300
            frame(Color.Red)
            frame(Color.Red)
            larger.complete(bitmap(8, 8, Color.Green))
            withTimeout(3_000) {
                while (cache.peek(desktopImageKey("red", width)) == null) kotlinx.coroutines.delay(10)
            }
            kotlinx.coroutines.yield()
            frame(Color.Green)
            cover = "pending"
            frame(Color.Black)
        } finally {
            scene.close()
        }
    }
}
