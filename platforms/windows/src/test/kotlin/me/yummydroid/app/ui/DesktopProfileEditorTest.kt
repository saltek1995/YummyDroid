package me.yummydroid.app.ui

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.data.ProfileLink
import me.yummydroid.app.data.ProfileListsVisibility
import me.yummydroid.app.data.YummyAnimeApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class DesktopProfileEditorTest {
    @get:Rule val temporary = TemporaryFolder()
    private val requests = mutableListOf<Request>()

    private fun editor(reply: (Int) -> String): DesktopProfileEditorState {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            assertEquals("Bearer session", request.header("Authorization"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"response":${reply(requests.size)}}""".toResponseBody()).build()
        }.build()
        return DesktopProfileEditorState(YummyAnimeApi(client), "session", 42)
    }

    @Test
    fun patchIncludesOnlyChangesAndFailedRefreshDoesNotRepeatWrites() = runBlocking {
        val state = editor { index ->
            when (index) {
                1 -> """{"id":42,"about":"  raw &amp; text  ","lists_privacy":"public",
                    "privacy":{"vk_public":true,"tg_public":false,"discord_public":null,"other_public":true}}"""
                2 -> "true"
                3 -> """{"id":7,"nickname":"other"}"""
                else -> """{"id":42,"nickname":"me","about":"server value"}"""
            }
        }
        state.runStage()
        val draft = checkNotNull(state.draft)
        assertEquals("  raw &amp; text  ", draft.about)
        assertEquals(mapOf(ProfileLink.VK to true, ProfileLink.Telegram to false), draft.publicLinks)
        state.save()
        assertEquals(ProfileEditorStage.Editing, state.stage)
        state.edit(draft.copy(listsVisibility = ProfileListsVisibility.OnlyMe, publicLinks = draft.publicLinks + (ProfileLink.VK to false)))
        state.save()
        state.runStage()
        assertEquals(ProfileEditorStage.Refreshing, state.stage)
        assertNull(state.runStage())
        assertEquals(ProfileEditorStage.RefreshFailed, state.stage)
        assertFalse(state.dirty)
        state.retry()
        assertEquals("server value", state.runStage()?.about)
        assertEquals(listOf("GET", "PATCH", "GET", "GET"), requests.map { it.method })
        assertTrue(requests.all { it.url.encodedPath == "/profile" })
        val body = Buffer().also { requests[1].body!!.writeTo(it) }
        assertEquals(
            Json.parseToJsonElement("""{"lists_privacy":"none","hide":{"vk":true}}"""),
            Json.parseToJsonElement(body.readUtf8()),
        )
    }

    @Test
    fun rejectsMismatchedViewerAndPreservesDraftAfterRejectedPatch() = runBlocking {
        val state = editor { index ->
            when (index) {
                1 -> """{"id":43}"""
                2 -> """{"id":42,"about":"before","lists_privacy":"unknown"}"""
                3 -> "false"
                4 -> "true"
                else -> """{"id":42,"nickname":"me","about":""}"""
            }
        }
        state.runStage()
        assertEquals(ProfileEditorStage.LoadFailed, state.stage)
        assertNull(state.draft)
        state.retry()
        state.runStage()
        val draft = checkNotNull(state.draft)
        assertNull(draft.listsVisibility)
        assertFailsWith<IllegalStateException> { state.edit(draft.copy(profileId = 43)) }
        state.edit(draft.copy(about = ""))
        state.save()
        state.runStage()
        assertTrue(state.saveFailed && state.dirty)
        assertEquals("", state.draft?.about)
        state.save()
        state.runStage()
        assertEquals("", state.runStage()?.about)
        assertEquals(listOf("GET", "GET", "PATCH", "PATCH", "GET"), requests.map { it.method })
        val body = Buffer().also { requests[3].body!!.writeTo(it) }
        assertEquals("""{"about":""}""", body.readUtf8())
    }

    @Test
    fun retryKeepsConfirmedImageAndSendsOnlyRemainingChanges() = runBlocking {
        val state = editor { index ->
            when (index) {
                1 -> """{"id":42,"banner":{"full":"//example.invalid/cover.png"}}"""
                3 -> throw IOException("offline")
                6 -> """{"id":42,"nickname":"me","about":"new"}"""
                else -> "true"
            }
        }
        state.runStage()
        val png = picture(ProfileImageKind.Avatar)
        state.changeImage(ProfileImageKind.Avatar, png)
        state.undoImage(ProfileImageKind.Avatar)
        assertFalse(state.dirty)
        state.changeImage(ProfileImageKind.Avatar, png)
        state.changeImage(ProfileImageKind.Banner, null)
        state.edit(checkNotNull(state.draft).copy(about = "new"))
        state.save()
        state.runStage()
        assertEquals(ProfileEditorStage.Partial, state.stage)
        assertEquals(setOf(ProfileImageKind.Banner), state.images.keys)
        state.retry()
        state.runStage()
        assertEquals("new", state.runStage()?.about)
        assertEquals(
            listOf("GET /profile", "PUT /users/42/avatar", "DELETE /users/42/banner",
                "DELETE /users/42/banner", "PATCH /profile", "GET /profile"),
            requests.map { "${it.method} ${it.url.encodedPath}" },
        )
        val body = Buffer().also { requests[1].body!!.writeTo(it) }
        assertContentEquals(png, body.readByteArray())
    }

    @Test
    fun closingAfterPartialSaveRefreshesWithoutResendingDiscardedDraft() = runBlocking {
        val state = editor { index ->
            when (index) {
                1 -> """{"id":42,"about":"before"}"""
                2 -> "true"
                3 -> "false"
                else -> """{"id":42,"nickname":"me","about":"before"}"""
            }
        }
        state.runStage()
        state.changeImage(ProfileImageKind.Avatar, null)
        state.edit(checkNotNull(state.draft).copy(about = "discard"))
        state.save()
        state.runStage()
        assertEquals(ProfileEditorStage.Partial, state.stage)
        state.discardPartial()
        assertFalse(state.dirty)
        assertEquals("before", state.runStage()?.about)
        assertEquals(listOf("GET", "DELETE", "PATCH", "GET"), requests.map { it.method })
    }

    @Test
    fun refusesMismatchedImageDimensionsBeforeSendingBytes() = runBlocking {
        val state = editor { """{"id":42}""" }
        state.runStage()
        state.changeImage(ProfileImageKind.Banner, picture(ProfileImageKind.Avatar))
        state.save()
        state.runStage()
        assertTrue(state.saveFailed && state.dirty)
        assertEquals(listOf("GET"), requests.map { it.method })
    }

    @Test
    fun oddCropCentresOnTheSameSourcePixelAsTheRegionDecoder() {
        val file = temporary.newFile()
        val source = BufferedImage(6, 3, BufferedImage.TYPE_INT_RGB)
        for (y in 0..2) for (x in 0..5) source.setRGB(x, y, if (x < 3) Color.RED.rgb else Color.BLUE.rgb)
        assertTrue(ImageIO.write(source, "png", file))
        val preview = ImageIO.read(prepareDesktopProfileImage(file, ProfileImageKind.Avatar).inputStream())
        // The middle pixel of source columns 1..3 is red. A fractional crop blends red with blue.
        val center = Color(preview.getRGB(125, 125))
        assertTrue(center.red > 200 && center.blue < 55)
        assertTrue(Color(preview.getRGB(210, 125)).blue > 200)
    }

    @Test
    fun rotatedJpegUsesTheEncodedOriginBeforeCroppingTheBanner() {
        val file = temporary.newFile()
        val source = BufferedImage(600, 300, BufferedImage.TYPE_INT_RGB)
        val graphics = source.createGraphics()
        try {
            graphics.color = Color.RED
            graphics.fillRect(0, 0, 300, 300)
            graphics.color = Color.BLUE
            graphics.fillRect(300, 0, 300, 300)
        } finally {
            graphics.dispose()
        }
        assertTrue(ImageIO.write(source, "jpeg", file))
        val jpeg = file.readBytes()
        // APP1 with a single big-endian TIFF entry, orientation = 6 (clockwise 90 degrees).
        val exif = ByteBuffer.allocate(36).putShort(0xffe1.toShort()).putShort(34)
            .put("Exif\u0000\u0000".encodeToByteArray()).putShort(0x4d4d).putShort(42).putInt(8)
            .putShort(1).putShort(0x0112).putShort(3).putInt(1).putShort(6).putShort(0).putInt(0)
        file.writeBytes(jpeg.copyOf(2) + exif.array() + jpeg.copyOfRange(2, jpeg.size))
        for (kind in ProfileImageKind.entries) {
            val preview = ImageIO.read(prepareDesktopProfileImage(file, kind).inputStream())
            assertTrue(Color(preview.getRGB(kind.width / 2, kind.height / 4)).red > 200)
            assertTrue(Color(preview.getRGB(kind.width / 2, 3 * kind.height / 4)).blue > 200)
        }
    }

    @Test
    fun rejectsUnsupportedOrOversizedImageEvenWithAnAllowedExtension() {
        val file = temporary.newFile("picture.png")
        assertTrue(ImageIO.write(BufferedImage(5, 5, BufferedImage.TYPE_INT_RGB), "gif", file))
        assertFailsWith<IllegalArgumentException> { prepareDesktopProfileImage(file, ProfileImageKind.Avatar) }
        assertTrue(ImageIO.write(BufferedImage(16_385, 1, BufferedImage.TYPE_INT_RGB), "png", file))
        assertFailsWith<IllegalArgumentException> { prepareDesktopProfileImage(file, ProfileImageKind.Avatar) }
    }

    @Test
    fun picturesAreCroppedReencodedAndBoundedBeforeUpload() {
        val source = markedPicture()
        for (kind in ProfileImageKind.entries) {
            val png = prepareDesktopProfileImage(source, kind)
            val preview = ImageIO.read(png.inputStream())
            assertEquals(kind.width, preview.width)
            assertEquals(kind.height, preview.height)
            assertEquals(Color.RED.rgb, preview.getRGB(preview.width / 2, preview.height / 2))
            val avatar = kind == ProfileImageKind.Avatar
            assertEquals(
                if (avatar) Color.RED.rgb else Color.BLACK.rgb,
                preview.getRGB(preview.width / 10, preview.height / 2),
            )
            assertEquals(
                if (avatar) Color.BLACK.rgb else Color.RED.rgb,
                preview.getRGB(preview.width / 2, preview.height / 10),
            )
            assertFalse(png.toString(Charsets.ISO_8859_1).contains("private marker"))
        }
        val invalid = temporary.newFile()
        invalid.writeText("a text file")
        assertFailsWith<Exception> { prepareDesktopProfileImage(invalid, ProfileImageKind.Avatar) }
        RandomAccessFile(invalid, "rw").use { it.setLength(21L * 1024 * 1024) }
        assertFailsWith<IllegalArgumentException> { prepareDesktopProfileImage(invalid, ProfileImageKind.Avatar) }
    }

    private fun picture(kind: ProfileImageKind): ByteArray = prepareDesktopProfileImage(markedPicture(), kind)

    private fun markedPicture(): java.io.File {
        val file = temporary.newFile()
        val source = BufferedImage(80, 40, BufferedImage.TYPE_INT_RGB)
        val graphics = source.createGraphics()
        try {
            graphics.color = Color.RED
            graphics.fillRect(20, 10, 40, 20)
        } finally {
            graphics.dispose()
        }
        ImageIO.write(source, "png", file)
        file.appendText("private marker")
        return file
    }
}
