package me.yummydroid.app.ui

import java.awt.Component
import java.awt.KeyboardFocusManager
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.prefs.Preferences
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.yummydroid.app.AutoExportDocuments
import me.yummydroid.app.ExportFolder
import me.yummydroid.app.downloadOwnerKey

internal class DesktopExportFolder(
    private val store: Preferences?,
    profileId: Long?,
) : ExportFolder<File> {
    private val key = "autoExportFolder.${profileId.downloadOwnerKey}"
    @Volatile private var memory: File? = null

    override val tree: File?
        get() = if (store == null) memory else store.readClientValue(key)?.let(::File)?.takeIf { it.isAbsolute }
    override val name: String
        get() = tree?.let { it.name.ifEmpty { it.path } }.orEmpty()

    override fun hasAccess(uri: File): Boolean = uri.isDirectory && uri.canRead() && uri.canWrite()

    override suspend fun select(uri: File?) = withContext(Dispatchers.IO) {
        val directory = uri?.absoluteFile
        if (directory != null) require(hasAccess(directory))
        if (store == null) memory = directory else store.writeClientValue(key, directory?.path)
    }

    fun documents(tree: File): AutoExportDocuments<File> = object : AutoExportDocuments<File> {
        override fun contains(suffix: String): Boolean = Files.newDirectoryStream(tree.toPath()).use { entries ->
            entries.any { it.fileName.toString().endsWith(suffix, ignoreCase = true) }
        }

        override fun createTemporary(): File = Files.createTempFile(tree.toPath(), "YummyDroid-", ".part").toFile()

        override fun publish(temporary: File, name: String) {
            // Same-directory move without REPLACE_EXISTING also protects files added during the copy.
            Files.move(temporary.toPath(), tree.resolve(name).toPath())
        }

        override fun delete(temporary: File): Boolean = temporary.delete()
    }

    suspend fun copy(source: File, temporary: File, isCurrent: () -> Boolean) = withContext(Dispatchers.IO) {
        FileChannel.open(source.toPath(), READ, NOFOLLOW_LINKS).use { input ->
            FileChannel.open(temporary.toPath(), WRITE, NOFOLLOW_LINKS).use { output ->
                val size = input.size()
                if (size <= 0L || output.size() != 0L) throw IOException()
                val buffer = ByteBuffer.allocate(256 * 1024)
                while (true) {
                    ensureActive()
                    if (!isCurrent()) throw IOException()
                    buffer.clear()
                    if (input.read(buffer) < 0) break
                    buffer.flip()
                    while (buffer.hasRemaining()) output.write(buffer)
                }
                if (output.size() != size) throw IOException()
                output.force(true)
            }
        }
    }
}

internal fun chooseDesktopExportDirectory(
    title: String,
    initial: File?,
    showDialog: (JFileChooser, Component?) -> Int = JFileChooser::showOpenDialog,
): File? {
    if (!SwingUtilities.isEventDispatchThread()) {
        var result: File? = null
        SwingUtilities.invokeAndWait { result = chooseDesktopExportDirectory(title, initial, showDialog) }
        return result
    }
    val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
    val picker = JFileChooser(initial).apply {
        dialogTitle = title
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        isAcceptAllFileFilterUsed = false
    }
    return when (showDialog(picker, owner)) {
        JFileChooser.APPROVE_OPTION -> checkNotNull(picker.selectedFile)
        JFileChooser.CANCEL_OPTION -> null
        else -> throw IOException()
    }
}
