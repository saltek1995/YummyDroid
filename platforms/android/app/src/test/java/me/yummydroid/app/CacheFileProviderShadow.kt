package me.yummydroid.app

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

// AndroidX checks for '/' at the root boundary even on Windows test hosts.
@Implements(value = FileProvider::class, isInAndroidSdk = false)
class CacheFileProviderShadow {
    companion object {
        @JvmStatic
        @Implementation
        fun getUriForFile(context: Context, authority: String, file: File): Uri {
            require(file.isFile)
            val parent = requireNotNull(file.parentFile)
            val root = when {
                parent == File(context.cacheDir, "updates") -> "update_cache"
                parent == File(context.cacheDir, "tv_channel") -> "tv_channel"
                else -> error("Unrecognised cache directory")
            }
            return Uri.Builder().scheme("content").authority(authority)
                .appendPath(root).appendPath(file.name).build()
        }
    }
}
