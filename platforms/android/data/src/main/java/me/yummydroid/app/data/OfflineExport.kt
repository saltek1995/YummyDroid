package me.yummydroid.app.data

import java.io.File

/** Recheck the selected download after returning from the system document picker. */
fun OfflineVideoFile.completedExportSource(root: File, animeId: Long): File? = synchronized(OfflineStorageAccess) {
    if (animeId <= 0 || !canExportOfflineVideo()) return null
    val source = playbackUrl.toOfflineLocalFile()?.canonicalFile ?: return null
    val directory = File(root.canonicalFile, animeId.toString())
    if (!source.toPath().startsWith(directory.toPath()) || !source.isFile || source.length() != bytes ||
        !source.isCompletedOfflineDownloadFile()
    ) return null
    val records = OfflineDownloadRegistry(root).completedFilesBySlot(animeId, cleanup = false)
    source.takeIf {
        records.values.any { files -> files.any { it.playbackUrl == playbackUrl && it.bytes == bytes } }
    }
}
