package me.yummydroid.app.data

import java.io.IOException
import java.nio.ByteBuffer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

enum class ProfileImageKind(
    internal val path: String,
    val width: Int,
    val height: Int,
    val maxBytes: Int,
) {
    Avatar("avatar", 250, 250, 2_000_000),
    Banner("banner", 1370, 170, 4_000_000),
}

/** Check the PNG signature and IHDR both before preview and immediately before the write. */
fun ProfileImageKind.validatedPng(png: ByteArray): ByteArray {
    require(png.size in 24..maxBytes)
    val header = ByteBuffer.wrap(png)
    require(header.long == 0x89504E470D0A1A0AuL.toLong() && header.int == 13 && header.int == 0x49484452)
    require(header.int == width && header.int == height)
    return png
}

/** Pass a freshly rendered PNG at the target size, or null to remove the image. */
suspend fun YummyAnimeApi.applyProfileImageChange(
    profileId: Long,
    kind: ProfileImageKind,
    png: ByteArray?,
    token: String,
) {
    require(token.isNotBlank() && profileId > 0)
    val path = "/users/$profileId/${kind.path}"
    val success = if (png == null) {
        transport.delete<Boolean>(path, token)
    } else {
        kind.validatedPng(png)
        // This endpoint takes raw bytes, unlike the usual JSON PUT requests.
        transport.read<Boolean> {
            transport.requests.write(ApiWriteMethod.Put, path, token) {
                png.toRequestBody("application/octet-stream".toMediaType())
            }
        }
    }
    if (!success) throw IOException("Profile image update rejected")
}
