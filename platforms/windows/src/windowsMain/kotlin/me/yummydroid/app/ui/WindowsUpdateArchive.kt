package me.yummydroid.app.ui

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_IMAGE_BYTES = 1024L * 1024 * 1024
private val packageFolders = setOf("app", "runtime", "vlc")
private val deviceName = Regex("""(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\..*)?""")
private val packageName = Regex("""[a-zA-Z0-9_.+() -]{1,128}""")

internal fun checkWindowsImage(root: Path, version: String) {
    for (name in packageFolders) check(Files.isDirectory(root.resolve(name), NOFOLLOW_LINKS))
    for (name in listOf(
        "YummyDroid.exe", "app/desktop.jar", "app/client-data.jar", "app/client-player.jar",
        "app/libheif.dll", "app/YummyWebView.dll", "runtime/bin/server/jvm.dll", "vlc/libvlc.dll", "vlc/libvlccore.dll",
        "vlc/plugins/video_output/libvmem_plugin.dll", "vlc/plugins/audio_output/libdirectsound_plugin.dll",
    )) {
        val file = root.resolve(name)
        check(Files.isRegularFile(file, NOFOLLOW_LINKS) && Files.size(file) > 0)
    }
    checkLauncherConfig(root.resolve("app/YummyDroid.cfg"), version)
}

private fun checkLauncherConfig(config: Path, version: String) {
    check(Files.isRegularFile(config, NOFOLLOW_LINKS) && Files.size(config) <= 1024 * 1024)
    val prefix = "java-options=-Djpackage.app-version="
    var mainClassFound = false
    var versionLine: String? = null
    Files.newBufferedReader(config).useLines { lines ->
        for (line in lines) {
            if (line == "app.mainclass=me.yummydroid.app.ui.DesktopMainKt") mainClassFound = true
            if (line.startsWith(prefix)) {
                check(versionLine == null)
                versionLine = line
            }
        }
    }
    check(mainClassFound && versionLine == prefix + version)
}

private fun validPackagePath(path: String, parts: List<String>, directory: Boolean): Boolean =
    (parts.size == 1 && directory) ||
        (parts.size >= 2 && parts[1] in packageFolders && (directory || parts.size > 2)) ||
        (path == "YummyDroid/YummyDroid.exe" && !directory)

private fun updateTarget(stage: Path, name: String, names: MutableSet<String>): Path {
    val path = name.removeSuffix("/")
    val parts = path.split('/')
    require(path.length <= 240 && names.add(path.lowercase()))
    require(parts.first() == "YummyDroid")
    require(parts.all { part ->
        packageName.matches(part) && !part.endsWith('.') && !part.endsWith(' ') && !deviceName.matches(part)
    })
    require(validPackagePath(path, parts, name.endsWith('/')))
    val target = stage.resolve(path).normalize()
    require(target.startsWith(stage))
    return target
}

private suspend fun ZipFile.extractUpdateFile(entry: ZipEntry, target: Path, buffer: ByteArray) {
    val context = currentCoroutineContext()
    var written = 0L
    val crc = CRC32()
    getInputStream(entry).use { input ->
        Files.newOutputStream(target, CREATE_NEW).use { output ->
            while (true) {
                context.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                written += count
                require(written <= entry.size)
                output.write(buffer, 0, count)
                crc.update(buffer, 0, count)
            }
        }
    }
    require(written == entry.size && crc.value == entry.crc)
}

internal suspend fun unpackWindowsUpdate(archive: Path, stage: Path, version: String) {
    val context = currentCoroutineContext()
    val buffer = ByteArray(64 * 1024)
    val names = mutableSetOf<String>()
    val directories = mutableSetOf<Path>()

    fun ensureDirectory(directory: Path) {
        if (directory in directories) return
        Files.createDirectories(directory)
        // A ZIP can list a nested file before its parent directory entries.
        var current = directory
        while (current != stage && directories.add(current)) current = current.parent
    }

    var remaining = MAX_IMAGE_BYTES
    ZipFile(archive.toFile()).use { zip ->
        require(zip.size() in 1..8192)
        for (entry in zip.entries()) {
            context.ensureActive()
            // .NET Framework's ZipFile can emit backslashes, including for directory entries.
            val name = entry.name.replace('\\', '/')
            val target = updateTarget(stage, name, names)
            if (name.endsWith('/')) {
                require(entry.size == 0L)
                ensureDirectory(target)
                continue
            }
            require(entry.size in 0..remaining)
            remaining -= entry.size
            ensureDirectory(target.parent)
            zip.extractUpdateFile(entry, target, buffer)
        }
    }
    checkWindowsImage(stage.resolve("YummyDroid"), version)
}
