package me.yummydroid.app.ui

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.yummydroid.app.CardMarksSnapshot
import me.yummydroid.app.ContentContext
import me.yummydroid.app.LibraryPage
import me.yummydroid.app.LibrarySectionCache
import me.yummydroid.app.LibrarySelection
import me.yummydroid.app.OfflineLibraryPage
import me.yummydroid.app.data.Anime
import me.yummydroid.app.data.OfflineAccountAction
import me.yummydroid.app.data.OfflineTitle
import me.yummydroid.app.data.UserAnimeMark
import me.yummydroid.app.recoverOfflineLibrary

internal class DesktopOfflineLibrary(directory: File) {
    private val cache = LibrarySectionCache(directory)
    private val writes = Mutex()

    suspend fun save(
        context: ContentContext,
        selection: LibrarySelection,
        page: LibraryPage,
        marks: Map<Long, UserAnimeMark>,
    ) {
        val filters = selection.settings.filters(selection.section) ?: return
        // Take the lock before dispatch so a slow first page cannot supersede a later one.
        writes.withLock {
            withContext(Dispatchers.IO) {
                cache.save(context, selection.section, filters, page, page.marks ?: marks)
            }
        }
    }

    suspend fun read(
        context: ContentContext,
        selection: LibrarySelection,
        history: List<DesktopProgress>,
        marks: CardMarksSnapshot,
        pending: List<OfflineAccountAction>,
        downloads: List<OfflineTitle>,
        extra: List<Anime> = emptyList(),
    ): OfflineLibraryPage = withContext(Dispatchers.IO) {
        val section = selection.section
        recoverOfflineLibrary(
            context = context,
            section = section,
            filters = selection.settings.filters(section),
            snapshot = writes.withLock { cache.read(context, section) },
            viewerMarks = marks,
            pending = pending,
            history = history.map { it.anime },
            progress = history.map { it.asProgress() },
            metadata = extra.asSequence() + downloads.asSequence().map { it.anime },
        ) { missing -> cache.readOtherSections(context, section, missing) }
    }
}
