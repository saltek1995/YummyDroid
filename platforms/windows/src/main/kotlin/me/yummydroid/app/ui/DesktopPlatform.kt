package me.yummydroid.app.ui

import java.awt.Window
import java.io.File

/** The selected desktop source set supplies one desktopPlatform instance. */
internal interface DesktopPlatform {
    val displayName: String
    val shelfDirectory: File
    val downloadsDirectory: File
    val imageCacheDirectory: File?
    val accountProtection: DesktopAccountProtection

    fun initializeProcess()
    fun isNetworkAvailable(): Boolean
    fun enableWindowSnap(window: Window): DesktopWindowSnap?
    fun clearTopmost(window: Window)
    fun createPlayer(options: () -> DesktopPlayerOptions): DesktopVideoPlayer
}

/** Native video size becomes known only after decoding the first frame. */
internal interface DesktopVideoGeometry {
    val videoAspect: kotlinx.coroutines.Deferred<Double>
}

/** A native move loop lets the desktop offer its own window layouts. */
internal interface DesktopWindowSnap : AutoCloseable {
    fun beginDrag()
    fun enterFullscreen(): (() -> Unit)? = null
    fun fitVideo(aspect: Double) = Unit
}

/** Return a fresh buffer. The vault clears both buffers after each operation. */
internal interface DesktopAccountProtection {
    val vaultFileName: String
    val legacyFileName: String
    fun protect(plaintext: ByteArray): ByteArray
    fun unprotect(ciphertext: ByteArray): ByteArray
}
