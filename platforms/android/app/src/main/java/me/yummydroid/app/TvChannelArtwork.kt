package me.yummydroid.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import coil.Coil
import java.io.File
import java.io.IOException
import java.util.UUID
import me.yummydroid.app.data.ContentLanguage
import me.yummydroid.app.data.PlaybackProgress

internal class TvChannelArtwork(private val app: Context) {
    private val directory = File(app.cacheDir, "tv_channel")
    private val fallback = "android.resource://${app.packageName}/drawable/app_banner_full"
    private val launcher by lazy {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        app.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            ?.takeIf { it.isNotBlank() && it != "android" }
    }

    fun poster(entry: PlaybackProgress, language: ContentLanguage): String {
        return try {
            val home = launcher ?: return fallback
            val identity = listOf(home, language, entry.animeId, entry.episode, entry.animeTitle, entry.posterUrl)
            val name = UUID.nameUUIDFromBytes(identity.joinToString("\u0000").toByteArray())
            val file = File(directory, "$name.jpg")
            if (!file.isFile || file.length() == 0L) {
                directory.mkdirs()
                val temporary = File(directory, "$name.tmp")
                val card = render(entry, language)
                try {
                    if (!temporary.outputStream().use { card.compress(Bitmap.CompressFormat.JPEG, 90, it) } ||
                        !temporary.renameTo(file)
                    ) return fallback
                } finally {
                    temporary.delete()
                    card.recycle()
                }
            }
            val uri = uriFor(file)
            app.grantUriPermission(home, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            uri.toString()
        } catch (_: IOException) {
            fallback
        } catch (_: RuntimeException) {
            fallback
        }
    }

    fun retain(uris: Set<String>) {
        directory.listFiles().orEmpty().filter { it.isFile }.forEach { file ->
            val uri = runCatching { uriFor(file) }.getOrNull()
            if (uri != null && uri.toString() in uris) return@forEach
            if (uri != null) runCatching { app.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            file.delete()
        }
    }

    private fun uriFor(file: File) = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)

    // Read a disk snapshot directly. Never submit the poster URL to a loader or a launcher.
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    private fun cachedPoster(url: String): Bitmap? {
        if (url.isBlank()) return null
        return runCatching {
            Coil.imageLoader(app).diskCache?.openSnapshot(url)?.use { snapshot ->
                val file = snapshot.data.toFile()
                fun decode(options: BitmapFactory.Options) = file.inputStream().use {
                    BitmapFactory.decodeStream(it, null, options)
                }
                val options = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                    inSampleSize = 1
                }
                decode(options)
                options.inJustDecodeBounds = false
                while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 768) {
                    options.inSampleSize *= 2
                }
                decode(options)
            }
        }.getOrNull()
    }

    internal fun render(entry: PlaybackProgress, language: ContentLanguage): Bitmap {
        val card = createBitmap(480, 270, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val base = Color.HSVToColor(floatArrayOf((entry.animeId % 360).toFloat(), 0.58f, 0.39f))
        paint.shader = LinearGradient(0f, 0f, 440f, 155f, base, app.getColor(R.color.shelf_base), Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        paint.shader = null
        val poster = cachedPoster(entry.posterUrl)
        val image = poster ?: BitmapFactory.decodeResource(app.resources, R.drawable.app_logo_foreground)
        if (image != null) {
            val size = if (poster != null) Rect(0, 0, 180, 270) else Rect(14, 59, 166, 211)
            val scale = maxOf(size.width().toFloat() / image.width, size.height().toFloat() / image.height)
            val dx = ((image.width - size.width() / scale) / 2).toInt().coerceAtLeast(0)
            val dy = ((image.height - size.height() / scale) / 2).toInt().coerceAtLeast(0)
            canvas.drawBitmap(image, Rect(dx, dy, image.width - dx, image.height - dy), size, paint)
            image.recycle()
        }
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = app.getColor(R.color.shelf_text)
            textSize = 29f
            typeface = Typeface.DEFAULT_BOLD
        }
        val title = entry.animeTitle.ifBlank { app.localizedString(R.string.ui_anime, language) }.take(240)
        val layout = StaticLayout.Builder.obtain(title, 0, title.length, text, 255)
            .setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        canvas.translate(203f, (225f - layout.height) / 2)
        layout.draw(canvas)
        text.color = app.getColor(R.color.shelf_accent)
        text.textSize = 21f
        val subtitle = if (entry.episode.isBlank()) app.localizedString(R.string.ui_anime, language)
        else app.localizedString(R.string.player_cast_episode_format, language, entry.episode)
        canvas.drawText(TextUtils.ellipsize(subtitle, text, 255f, TextUtils.TruncateAt.END).toString(), 0f, layout.height + 30f, text)
        return card
    }
}
