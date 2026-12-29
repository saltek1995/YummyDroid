package me.yummydroid.app.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

sealed interface ProfileImageChange {
    data object Remove : ProfileImageChange
    class Upload internal constructor(
        val kind: ProfileImageKind,
        val preview: Bitmap,
        internal val png: ByteArray,
    ) : ProfileImageChange
}

/** Only re-encoded pixels leave the device. Never upload the original stream, its name or EXIF. */
suspend fun prepareProfileImage(
    resolver: ContentResolver,
    uri: Uri,
    kind: ProfileImageKind,
): ProfileImageChange.Upload = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    fun open() = resolver.openInputStream(uri) ?: throw IOException("Cannot open selected picture")
    val orientation = open().use { stream ->
        try {
            ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (_: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }
    ensureActive()
    val (plan, pixels) = open().use { stream ->
        @Suppress("DEPRECATION") // The one-argument overload requires API 31.
        val decoder = BitmapRegionDecoder.newInstance(stream, false) ?: throw IOException("Unsupported picture")
        try {
            val plan = ProfileImagePlan(kind, decoder.width, decoder.height, orientation)
            val crop = Rect(plan.left, plan.top, plan.right, plan.bottom)
            val bitmap = decoder.decodeRegion(crop, BitmapFactory.Options().apply {
                inSampleSize = plan.sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: throw IOException("Cannot decode selected picture")
            plan to bitmap
        } finally {
            decoder.recycle()
        }
    }
    val preview = createBitmap(kind.width, kind.height, Bitmap.Config.ARGB_8888)
    try {
        ensureActive()
        val canvas = Canvas(preview)
        canvas.translate(plan.centerX, plan.centerY)
        canvas.rotate(plan.rotation)
        canvas.scale(plan.scaleX, plan.scaleY)
        val bounds = plan.destination(pixels.width, pixels.height).run { RectF(left, top, right, bottom) }
        canvas.drawBitmap(pixels, null, bounds, Paint(Paint.FILTER_BITMAP_FLAG))
    } finally {
        pixels.recycle()
    }
    val encoded = ByteArrayOutputStream()
    check(preview.compress(Bitmap.CompressFormat.PNG, 100, encoded))
    ProfileImageChange.Upload(kind, preview, kind.validatedPng(encoded.toByteArray()))
}

suspend fun YummyAnimeRepository.applyProfileImageChange(
    profileId: Long,
    kind: ProfileImageKind,
    change: ProfileImageChange,
) = withContext(Dispatchers.IO) {
    val token = authStorage?.tokenForProfile(profileId) ?: error("Profile session unavailable")
    val png = when (change) {
        ProfileImageChange.Remove -> null
        is ProfileImageChange.Upload -> {
            require(change.kind == kind)
            change.png
        }
    }
    api.applyProfileImageChange(profileId, kind, png, token)
}
