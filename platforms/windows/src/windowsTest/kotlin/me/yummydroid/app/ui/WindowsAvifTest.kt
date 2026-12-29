package me.yummydroid.app.ui

import androidx.compose.ui.graphics.asSkiaBitmap
import com.sun.jna.Platform
import java.awt.Color
import java.nio.ByteBuffer
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.junit.Test

class WindowsAvifTest {
    // FFmpeg lavfi: color=red:s=18x12,drawbox=x=10:w=8:h=12:color=blue:t=fill
    // Encoded with libaom-av1 -still-picture 1 -crf 10. The decoded rows have padding.
    private val sample = Base64.getDecoder().decode(
        "AAAAIGZ0eXBhdmlmAAAAAGF2aWZtaWYxbWlhZk1BMUIAAAD5bWV0YQAAAAAAAAAvaGRscgAAAAAAAAAAcGljdAAA" +
            "AAAAAAAAAAAAAFBpY3R1cmVIYW5kbGVyAAAAAA5waXRtAAAAAAABAAAAHmlsb2MAAAAARAAAAQABAAAAAQAAASEA" +
            "AAAgAAAAKGlpbmYAAAAAAAEAAAAaaW5mZQIAAAAAAQAAYXYwMUNvbG9yAAAAAGppcHJwAAAAS2lwY28AAAAUaXNw" +
            "ZQAAAAAAAAASAAAADAAAABBwaXhpAAAAAAMICAgAAAAMYXYxQ4EADAAAAAATY29scm5jbHgAAgACAAIAAAAAF2lw" +
            "bWEAAAAAAAAAAQABBAECgwQAAAAobWRhdAoGGBDjbYBAMhZEoAAAEAAAENpw26R43u7qebpPJIgg"
    )

    @Test
    fun nativeAvifFramesKeepTheirColorsAndAspectRatioAfterRelease() = runBlocking {
        assumeTrue(Platform.isWindows())
        val url = "https://artwork.example.test/frame.jpg"
        var bytes = sample
        val builder = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(bytes.toResponseBody("image/jpeg".toMediaType())).build()
        }
        DesktopImageSource(builder = builder).use { source ->
            val full = assertNotNull(source.fetch(url, null))
            val thumbnail = assertNotNull(source.fetch(url, 9))
            assertEquals(18 to 12, full.width to full.height)
            assertEquals(9 to 6, thumbnail.width to thumbnail.height)
            for (image in listOf(full, thumbnail)) {
                val pixels = image.asSkiaBitmap()
                val left = Color(pixels.getColor(1, image.height - 1), true)
                val right = Color(pixels.getColor(image.width - 2, image.height - 1), true)
                assertTrue(left.red > 240 && left.blue < 15 && left.alpha == 255)
                assertTrue(right.blue > 240 && right.red < 15 && right.alpha == 255)
            }
            bytes = sample.copyOf(32)
            assertNull(source.fetch(url, 9))
            bytes = sample.clone()
            val dimensions = bytes.toString(Charsets.ISO_8859_1).indexOf("ispe") + 8
            ByteBuffer.wrap(bytes).position(dimensions).putInt(4000).putInt(4000)
            assertNull(source.fetch(url, 9))
        }
    }
}
