package me.yummydroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.Dialog
import java.awt.FileDialog
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.R
import me.yummydroid.app.data.BufferedProfileImage
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.ProfileImageKind
import me.yummydroid.app.data.ProfileImagePlan
import me.yummydroid.app.data.validatedPng
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Image as SkiaImage

internal typealias DesktopFileChooser = (String, String, Int) -> File?

internal suspend fun chooseProfilePicture(
    kind: ProfileImageKind, language: ContentLanguage, choose: DesktopFileChooser = ::chooseDesktopFile,
): ByteArray? {
    val title = if (kind == ProfileImageKind.Avatar) R.string.profile_choose_avatar else R.string.profile_choose_banner
    val filter = BufferedProfileImage.extensions.joinToString(";") { "*.$it" }
    val file = choose(desktopText(language, title), filter, FileDialog.LOAD) ?: return null
    return withContext(Dispatchers.IO) { prepareDesktopProfileImage(file, kind) }
}

internal fun chooseDesktopFile(title: String, filter: String, mode: Int = FileDialog.LOAD): File? {
    val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
    val picker = if (owner is Dialog) FileDialog(owner, title, mode) else FileDialog(owner as? Frame, title, mode)
    return try {
        picker.file = filter
        picker.isVisible = true
        picker.files.firstOrNull()
    } finally {
        picker.dispose()
    }
}

/** Decode bounded local images, then write only the pixels the user reviews, without file metadata. */
internal fun prepareDesktopProfileImage(file: File, kind: ProfileImageKind): ByteArray {
    require(file.isFile)
    BufferedProfileImage.requireLength(file.length())
    val bytes = file.inputStream().use { it.readNBytes(BufferedProfileImage.maxBytes + 1) }
    BufferedProfileImage.requireLength(bytes.size.toLong())
    Data.makeFromBytes(bytes).use { data ->
        Codec.makeFromData(data).use { codec ->
            BufferedProfileImage.requireSource(codec.encodedImageFormat.name, codec.width, codec.height)
            // Skia's EncodedOrigin starts with UNUSED (0) and follows EXIF values 1 through 8.
            val plan = ProfileImagePlan(kind, codec.width, codec.height, codec.encodedOrigin.ordinal)
            codec.readPixels().use { pixels ->
                SkiaImage.makeFromBitmap(pixels.setImmutable()).use { source ->
                    Surface.makeRasterN32Premul(kind.width, kind.height).use { surface ->
                        surface.canvas.drawProfilePicture(source, plan)
                        return surface.makeImageSnapshot().use { result ->
                            checkNotNull(result.encodeToData(EncodedImageFormat.PNG)).use { kind.validatedPng(it.bytes) }
                        }
                    }
                }
            }
        }
    }
}

private fun Canvas.drawProfilePicture(image: SkiaImage, plan: ProfileImagePlan) {
    translate(plan.centerX, plan.centerY)
    rotate(plan.rotation)
    scale(plan.scaleX, plan.scaleY)
    val source = Rect(plan.left.toFloat(), plan.top.toFloat(), plan.right.toFloat(), plan.bottom.toFloat())
    val destination = plan.destination().run { Rect(left, top, right, bottom) }
    drawImageRect(image, source, destination, SamplingMode.MITCHELL, null, true)
}

internal typealias SelectedProfileImage = ByteArray

@Composable
internal fun profileImageBitmap(image: SelectedProfileImage) = remember(image) {
    SkiaImage.makeFromEncoded(image).use { it.toComposeImageBitmap() }
}

@Composable
internal fun rememberProfileImagePicker(
    state: ProfileEditorState, choose: DesktopFileChooser = ::chooseDesktopFile,
): ProfileImagePicker {
    val scope = rememberCoroutineScope()
    val language = LocalUiLanguage.current
    return ProfileImagePicker(uiText(R.string.profile_image_invalid_bounds)) { kind ->
        state.prepareImage(scope, kind) { chooseProfilePicture(kind, language, choose) }
    }
}
