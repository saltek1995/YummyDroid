package me.yummydroid.app.ui

import java.io.File
import java.nio.file.Files
import me.yummydroid.app.data.OpenSubtitleKeyStore
import me.yummydroid.app.data.OpenSubtitles
import me.yummydroid.app.data.OpenSubtitlesClient

internal fun desktopOpenSubtitles(): OpenSubtitles =
    OpenSubtitlesClient(DesktopOpenSubtitleKeyStore(), System.getProperty("jpackage.app-version", "dev"))

internal class DesktopOpenSubtitleKeyStore(
    root: File = desktopPlatform.shelfDirectory,
    private val protection: DesktopAccountProtection = desktopPlatform.accountProtection,
) : OpenSubtitleKeyStore {
    private val shelf = DesktopShelf(root)
    private val file = File(root, "opensubtitles.dpapi")

    override fun contains(): Boolean = file.isFile

    override fun read(): String? = shelf.update {
        if (Files.notExists(file.toPath())) null else file.readProtected(protection)
    }

    override fun write(value: String) = shelf.update { file.writeProtected(protection, value) }

    override fun clear() {
        shelf.update { Files.deleteIfExists(file.toPath()) }
    }
}
