package me.yummydroid.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.yummydroid.app.data.OfflineVideoFile
import me.yummydroid.app.data.VideoVariant
import me.yummydroid.app.data.canExportOfflineVideo

/** Only completed downloads enter here, outside the transfer permit. An export error is a warning. */
internal suspend fun <T : Any> exportCompletedDownload(
    folder: ExportFolder<T>,
    title: String,
    video: VideoVariant,
    episodeTitle: () -> String,
    active: () -> Boolean,
    documents: (T) -> AutoExportDocuments<T>,
    write: suspend (OfflineVideoFile, T, () -> Boolean) -> Unit,
): Int? = withContext(Dispatchers.IO) {
    try {
        if (!active()) return@withContext null
        val tree = folder.tree ?: return@withContext null
        val file = video.offlineFiles.firstOrNull { it.playbackUrl == video.localPlaybackUrl }
            ?: return@withContext R.string.export_source_error
        if (!file.canExportOfflineVideo()) return@withContext R.string.export_format_error
        if (!folder.hasAccess(tree)) return@withContext R.string.auto_export_folder_error
        val name = autoExportName(video.animeId, title, episodeTitle(), file)
        val current = { active() && folder.tree == tree }
        documents(tree).exportOnce(name, current) { temporary -> write(file, temporary, current) }
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: ExportFailure) {
        failure.problem.autoExportMessage()
    } catch (_: Exception) {
        R.string.auto_export_failed
    }
}

private fun ExportProblem.autoExportMessage() = when (this) {
    ExportProblem.Incomplete -> R.string.export_incomplete
    ExportProblem.Unsupported -> R.string.export_format_error
    ExportProblem.Source -> R.string.export_source_error
    else -> R.string.auto_export_failed
}
