package me.yummydroid.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import me.yummydroid.app.data.AuthStorage
import me.yummydroid.app.data.ProfileImageChange
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.data.UserProfile
import me.yummydroid.app.data.YummyAnimeRepository
import me.yummydroid.app.data.applyProfileImageChange
import me.yummydroid.app.data.prepareProfileImage
import me.yummydroid.app.isolatedAuthContext
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommunityProfileImagesTest {
    @Test
    fun oddCropCentresOnTheSameSourcePixelAsTheFullDecoder() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("test-picture-", ".png", File(context.cacheDir, "updates").apply { mkdirs() })
        try {
            val source = Bitmap.createBitmap(6, 3, Bitmap.Config.ARGB_8888)
            for (y in 0..2) for (x in 0..5) source.setPixel(x, y, if (x < 3) Color.RED else Color.BLUE)
            file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            source.recycle()
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val preview = prepareProfileImage(context.contentResolver, uri, ProfileImageKind.Avatar).preview
            val center = preview.getPixel(125, 125)
            assertTrue(Color.red(center) > 200 && Color.blue(center) < 55)
            assertTrue(Color.blue(preview.getPixel(210, 125)) > 200)
        } finally {
            file.delete()
        }
    }

    @Test
    fun bothPicturesAreOrientedCroppedAndUploadedAsRawPngWithoutSourceMetadata() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = AuthStorage(isolatedAuthContext("profile_images"))
        val requests = CopyOnWriteArrayList<Request>()
        val repository = YummyAnimeRepository(
            api = profileNavigationApi { requests += it; "true" },
            authStorage = storage,
        )
        // Use the app's existing private FileProvider mapping and a unique, temporary source.
        val file = File.createTempFile("test-picture-", ".jpg", File(context.cacheDir, "updates").apply { mkdirs() })
        try {
            storage.saveSession("fixture", UserProfile(42, "Yuki", ""))
            writeRotatedPhoto(file)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            for (kind in ProfileImageKind.entries) {
                val upload = prepareProfileImage(context.contentResolver, uri, kind)
                repository.applyProfileImageChange(42, kind, upload)
                val put = requests.last()
                val avatar = kind == ProfileImageKind.Avatar
                val path = if (avatar) "/users/42/avatar" else "/users/42/banner"
                assertEquals("PUT", put.method)
                assertEquals(path, put.url.encodedPath)
                assertEquals("Bearer fixture", put.header("Authorization"))
                val body = checkNotNull(put.body)
                assertEquals("application/octet-stream", body.contentType().toString())
                val bytes = Buffer().also { body.writeTo(it) }.readByteArray()
                assertTrue(bytes.size in 1..(if (avatar) 2_000_000 else 4_000_000))
                assertTrue(bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)))
                assertFalse(bytes.decodeToString().contains("fixture-camera"))
                val decoded = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                assertEquals(if (avatar) 250 else 1370, decoded.width)
                assertEquals(if (avatar) 250 else 170, decoded.height)
                assertTrue(decoded.sameAs(upload.preview))
                assertTrue(Color.red(decoded.getPixel(decoded.width / 2, decoded.height / 4)) > 200)
                assertTrue(Color.blue(decoded.getPixel(decoded.width / 2, 3 * decoded.height / 4)) > 200)

                repository.applyProfileImageChange(42, kind, ProfileImageChange.Remove)
                val delete = requests.last()
                assertEquals("DELETE", delete.method)
                assertEquals(path, delete.url.encodedPath)
                assertEquals("Bearer fixture", delete.header("Authorization"))
                assertEquals(0L, delete.body?.contentLength() ?: 0L)
            }
            storage.saveSession("other", UserProfile(73, "Other", ""))
            val staleDelete = runCatching {
                repository.applyProfileImageChange(42, ProfileImageKind.Avatar, ProfileImageChange.Remove)
            }
            assertTrue(staleDelete.exceptionOrNull() is IllegalStateException)
            assertEquals(4, requests.size)
        } finally {
            file.delete()
            storage.clear()
        }
    }

    private fun writeRotatedPhoto(file: File) {
        val source = Bitmap.createBitmap(600, 300, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(source)
        canvas.drawColor(Color.RED)
        canvas.drawRect(300f, 0f, 600f, 300f, Paint().apply { color = Color.BLUE })
        file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.JPEG, 98, it)) }
        source.recycle()
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_MAKE, "fixture-camera")
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
    }
}
