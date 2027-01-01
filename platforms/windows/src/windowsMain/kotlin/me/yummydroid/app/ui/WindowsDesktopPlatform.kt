package me.yummydroid.app.ui

import com.sun.jna.WString
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.Shell32
import com.sun.jna.platform.win32.WinCrypt.CRYPTPROTECT_UI_FORBIDDEN
import java.awt.Window
import java.io.File

internal val desktopPlatform: DesktopPlatform = WindowsDesktopPlatform(
    localAppData = System.getenv("LOCALAPPDATA"),
    userHome = System.getProperty("user.home"),
)

internal class WindowsDesktopPlatform(localAppData: String?, userHome: String) : DesktopPlatform {
    private val local = localAppData?.takeIf(String::isNotBlank)?.let(::File)
    override val displayName = "Windows x64"
    override val shelfDirectory = File(local ?: File(userHome, "AppData/Local"), "YummyDroid/shelf")
    override val downloadsDirectory = File(userHome, "Downloads/YummyDroid")
    override val imageCacheDirectory = local?.resolve("YummyDroid/cache/images")
    override val accountProtection: DesktopAccountProtection = WindowsAccountProtection

    override fun isNetworkAvailable() = WindowsConnectivity.available()

    override fun initializeProcess() {
        System.setProperty("skiko.rendering.windows.direct3DSynchronousLiveResize", "true")
        Shell32.INSTANCE.SetCurrentProcessExplicitAppUserModelID(WString("YummyDroid.Desktop"))
    }

    override fun enableWindowSnap(window: Window): DesktopWindowSnap? = WindowsWindowSnap.attach(window)
    override fun clearTopmost(window: Window) = clearWindowsTopmost(window)

    override fun createPlayer(options: () -> DesktopPlayerOptions): DesktopVideoPlayer =
        DesktopPlayback(options = options)
}

// DPAPI defaults to the current Windows user. No credential prompts during startup or account changes.
private object WindowsAccountProtection : DesktopAccountProtection {
    override val vaultFileName = "accounts.dpapi"
    override val legacyFileName = "session.dpapi"

    override fun protect(plaintext: ByteArray): ByteArray =
        Crypt32Util.cryptProtectData(plaintext, CRYPTPROTECT_UI_FORBIDDEN)

    override fun unprotect(ciphertext: ByteArray): ByteArray =
        Crypt32Util.cryptUnprotectData(ciphertext, CRYPTPROTECT_UI_FORBIDDEN)
}
