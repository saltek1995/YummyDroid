package me.yummydroid.app.ui

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference
import java.io.File
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Pixmap

private const val heifColorspaceRgb = 1
private const val heifChromaRgba = 11
private const val heifChannelInterleaved = 10

private val windowsHeifApi: WindowsHeifApi? by lazy {
    val dll = System.getProperty("yummydroid.heif.path")?.let(::File)
        ?: System.getProperty("jpackage.app-path")?.let { File(File(it).parentFile, "app/libheif.dll") }
        ?: return@lazy null
    if (!dll.isAbsolute || !dll.isFile) return@lazy null
    // dav1d is built in. No need to search for external decoder plugins.
    Native.load(dll.absolutePath, WindowsHeifApi::class.java, mapOf(
        Library.OPTION_STRING_ENCODING to "UTF-8",
        // LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_DEFAULT_DIRS
        Library.OPTION_OPEN_FLAGS to 0x1100,
    ))
}

internal fun Bitmap.decodeWindowsAvif(bytes: ByteArray): Boolean = try {
    windowsHeifApi?.decode(bytes, this) == true
} catch (_: UnsatisfiedLinkError) {
    false
}

private fun WindowsHeifApi.decode(bytes: ByteArray, bitmap: Bitmap): Boolean =
    Memory(bytes.size.toLong()).use { encoded ->
        // libheif retains the compressed input until the context is released.
        encoded.write(0, bytes, 0, bytes.size)
        val context = heif_context_alloc() ?: return false
        var handle: Pointer? = null
        var image: Pointer? = null
        try {
            heif_context_set_maximum_image_size_limit(context, desktopImageMaxEdge)
            if (heif_context_read_from_memory_without_copy(context, encoded, encoded.size(), null).code != 0) return false
            val out = PointerByReference()
            if (heif_context_get_primary_image_handle(context, out).code != 0) return false
            handle = out.value ?: return false
            val width = heif_image_handle_get_width(handle)
            val height = heif_image_handle_get_height(handle)
            if (!validDesktopImageSize(width, height)) return false
            if (heif_decode_image(handle, out, heifColorspaceRgb, heifChromaRgba, null).code != 0) return false
            image = out.value ?: return false
            copyRgbaPlane(image, width, height, bitmap)
        } finally {
            image?.let(::heif_image_release)
            handle?.let(::heif_image_handle_release)
            heif_context_free(context)
        }
    }

private fun WindowsHeifApi.copyRgbaPlane(image: Pointer, width: Int, height: Int, bitmap: Bitmap): Boolean {
    if (heif_image_get_width(image, heifChannelInterleaved) != width ||
        heif_image_get_height(image, heifChannelInterleaved) != height) return false
    val stride = LongByReference()
    val plane = heif_image_get_plane_readonly2(image, heifChannelInterleaved, stride) ?: return false
    if (stride.value !in width * 4L..Int.MAX_VALUE.toLong() / height) return false
    val alpha = if (heif_image_is_premultiplied_alpha(image) != 0) ColorAlphaType.PREMUL else ColorAlphaType.UNPREMUL
    val info = ImageInfo(width, height, ColorType.RGBA_8888, alpha)
    // Copy and convert directly into Skia-owned premultiplied pixels before releasing the plane.
    if (!bitmap.allocN32Pixels(width, height)) return false
    return Pixmap.make(info, Pointer.nativeValue(plane), stride.value.toInt()).use { from ->
        checkNotNull(bitmap.peekPixels()).use { to -> from.readPixels(to) }
    }
}

/** libheif 1.20, Windows x64. size_t is 64-bit and heif_error is returned by value. */
internal interface WindowsHeifApi : Library {
    @Structure.FieldOrder("code", "subcode", "message")
    class Error : Structure(), Structure.ByValue {
        @JvmField var code = 0
        @JvmField var subcode = 0
        @JvmField var message: Pointer? = null
    }

    fun heif_context_alloc(): Pointer?
    fun heif_context_free(context: Pointer)
    fun heif_context_set_maximum_image_size_limit(context: Pointer, width: Int)
    fun heif_context_read_from_memory_without_copy(context: Pointer, data: Pointer, size: Long, options: Pointer?): Error
    fun heif_context_get_primary_image_handle(context: Pointer, handle: PointerByReference): Error
    fun heif_image_handle_get_width(handle: Pointer): Int
    fun heif_image_handle_get_height(handle: Pointer): Int
    fun heif_image_handle_release(handle: Pointer)
    fun heif_decode_image(handle: Pointer, image: PointerByReference, space: Int, chroma: Int, options: Pointer?): Error
    fun heif_image_get_width(image: Pointer, channel: Int): Int
    fun heif_image_get_height(image: Pointer, channel: Int): Int
    fun heif_image_get_plane_readonly2(image: Pointer, channel: Int, stride: LongByReference): Pointer?
    fun heif_image_is_premultiplied_alpha(image: Pointer): Int
    fun heif_image_release(image: Pointer)
}
