package me.yummydroid.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.ProfileImageChange
import me.yummydroid.app.data.ProfileImageKind.Avatar
import me.yummydroid.app.data.ProfileImageKind.Banner
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.applyProfileImageChange
import me.yummydroid.app.data.prepareProfileImage
import okhttp3.Request
import okio.Buffer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CommunityProfileImagePreparationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val resolver get() = app.contentResolver
    private val selection = Uri.parse("content://pictures.test/selected")

    @Test
    @ConscryptMode(ConscryptMode.Mode.OFF)
    fun avatarCropsTheOuterBandsAndSendsOnlyThePreviewPixels() = runBlocking {
        val source = stripedPng()
        shadowOf(resolver).registerInputStreamSupplier(selection) { source.inputStream() }
        val upload = prepareProfileImage(resolver, selection, Avatar)
        val auth = GuiAuditSession.create(app).apply { saveSession("fixture", UserProfile(42, "Viewer", "")) }
        val requests = mutableListOf<Request>()
        val repository = YummyAnimeRepository(
            api = profileNavigationApi { requests += it; "true" },
            authStorage = auth,
        )
        try {
            assertEquals(Avatar, upload.kind)
            assertEquals(250, upload.preview.width)
            assertEquals(250, upload.preview.height)
            assertEquals(Color.RED, upload.preview.getPixel(50, 125))
            assertEquals(Color.BLUE, upload.preview.getPixel(200, 125))
            assertFailsWith<IllegalArgumentException> { repository.applyProfileImageChange(42, Banner, upload) }
            assertTrue(requests.isEmpty())

            repository.applyProfileImageChange(42, Avatar, upload)
            val put = requests.single()
            assertEquals("PUT", put.method)
            assertEquals("/users/42/avatar", put.url.encodedPath)
            val bytes = Buffer().also { assertNotNull(put.body).writeTo(it) }.readByteArray()
            val decoded = assertNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            try {
                assertTrue(upload.preview.sameAs(decoded))
            } finally {
                decoded.recycle()
            }
            repository.applyProfileImageChange(42, Banner, ProfileImageChange.Remove)
            assertEquals("DELETE", requests.last().method)
            assertEquals("/users/42/banner", requests.last().url.encodedPath)
            auth.clear()
            assertFailsWith<IllegalStateException> { repository.applyProfileImageChange(42, Avatar, upload) }
            assertEquals(2, requests.size)
        } finally {
            upload.preview.recycle()
            auth.clear()
        }
    }

    @Test
    fun rejectsFileUrisAndPropagatesLossOfAccessBetweenMetadataAndDecode() = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            prepareProfileImage(resolver, Uri.parse("file:///private/avatar.png"), Avatar)
        }
        val source = stripedPng()
        var opens = 0
        shadowOf(resolver).registerInputStreamSupplier(selection) {
            if (++opens > 1) throw FileNotFoundException("Selection expired")
            source.inputStream()
        }
        assertFailsWith<FileNotFoundException> { prepareProfileImage(resolver, selection, Banner) }
        assertEquals(2, opens)
    }

    private fun stripedPng(): ByteArray {
        val bitmap = Bitmap.createBitmap(1200, 600, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.GREEN)
            val canvas = Canvas(bitmap)
            canvas.drawRect(300f, 0f, 600f, 600f, Paint().apply { color = Color.RED })
            canvas.drawRect(600f, 0f, 900f, 600f, Paint().apply { color = Color.BLUE })
            val bytes = ByteArrayOutputStream()
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            return bytes.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
