package me.yummydroid.app.data

/** Limits for codecs that buffer the entire file and then decode every pixel. */
object BufferedProfileImage {
    const val maxBytes = 20 * 1024 * 1024
    private val formats = mapOf("PNG" to listOf("png"), "JPEG" to listOf("jpg", "jpeg"), "WEBP" to listOf("webp"))
    val extensions = formats.values.flatten()

    fun requireLength(bytes: Long) = require(bytes in 1L..maxBytes.toLong())

    fun requireSource(format: String, width: Int, height: Int) {
        require(format in formats)
        require(width in 1..16_384 && height in 1..16_384 && width.toLong() * height <= 24_000_000)
    }
}

/** Source coordinates precede EXIF orientation. Crop before sampling even for a tall photo used as a banner. */
class ProfileImagePlan(kind: ProfileImageKind, sourceWidth: Int, sourceHeight: Int, exifOrientation: Int) {
    init {
        require(sourceWidth > 0 && sourceHeight > 0)
    }

    // Translate to the output centre, rotate clockwise, then reflect the source axes.
    val centerX = kind.width / 2f
    val centerY = kind.height / 2f
    val rotation = when (exifOrientation) {
        3 -> 180f
        5, 6, 7 -> 90f
        8 -> 270f
        else -> 0f
    }
    val scaleX = if (exifOrientation == 2 || exifOrientation == 7) -1f else 1f
    val scaleY = if (exifOrientation == 4 || exifOrientation == 5) -1f else 1f

    private val rotated = exifOrientation in 5..8
    private val width = if (rotated) kind.height else kind.width
    private val height = if (rotated) kind.width else kind.height
    private val cropWidth = (sourceHeight.toLong() * width / height).coerceIn(1, sourceWidth.toLong()).toInt()
    private val cropHeight = (sourceWidth.toLong() * height / width).coerceIn(1, sourceHeight.toLong()).toInt()
    val left = (sourceWidth - cropWidth) / 2
    val top = (sourceHeight - cropHeight) / 2
    val right = left + cropWidth
    val bottom = top + cropHeight
    val sampleSize = Integer.highestOneBit(minOf(cropWidth / width, cropHeight / height).coerceAtLeast(1))

    /** A region decoder may round the sampled size. Fill the output using the pixels it actually returned. */
    fun destination(pixelWidth: Int = cropWidth, pixelHeight: Int = cropHeight): Bounds {
        require(pixelWidth > 0 && pixelHeight > 0)
        val scale = maxOf(width.toFloat() / pixelWidth, height.toFloat() / pixelHeight)
        val x = pixelWidth * scale / 2
        val y = pixelHeight * scale / 2
        return Bounds(-x, -y, x, y)
    }

    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float)
}
