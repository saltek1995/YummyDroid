package me.yummydroid.app.ui

import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.yummydroid.app.data.ScheduleAnime
import me.yummydroid.app.hostAnime

class UiTextEncodingTest {
    @Test
    fun scheduleKeepsOnlyFutureEpisodes() {
        val now = 2_000L
        val past = scheduleItem(id = 1L, nextEpisodeAtSeconds = now - 60L)
        val missingDate = scheduleItem(id = 2L, nextEpisodeAtSeconds = 0L)
        val future = scheduleItem(id = 3L, nextEpisodeAtSeconds = now + 60L)

        assertEquals(listOf(future), upcomingScheduleItems(listOf(past, missingDate, future), nowSeconds = now))
    }

    @Test
    fun sourceFilesDoNotContainCommonCp1251Mojibake() {
        val project = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .first { Files.isRegularFile(it.resolve("settings.gradle.kts")) }
        val roots = listOf(
            "shared/ui", "shared/resources", "shared/core/src/main", "shared/data/src/main", "shared/player/src/main",
            "platforms/android/app/src/main", "platforms/android/data/src/main",
            "platforms/windows/src/main", "platforms/windows/src/windowsMain",
        ).map(project::resolve)
        roots.forEach { assertTrue(Files.isDirectory(it), "Missing source root $it") }

        val badFiles = mutableListOf<String>()
        Files.walkFileTree(project, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                val onSourcePath = roots.any { dir.startsWith(it) || it.startsWith(dir) }
                return if (onSourcePath) FileVisitResult.CONTINUE else FileVisitResult.SKIP_SUBTREE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                val root = roots.firstOrNull { file.startsWith(it) } ?: return FileVisitResult.CONTINUE
                val source = file.toFile()
                if (source.extension !in sourceExtensions) return FileVisitResult.CONTINUE
                // Match regular files reached through a link without following linked directories.
                if (attrs.isRegularFile || (attrs.isSymbolicLink && Files.isRegularFile(file))) {
                    val broken = source.useLines(Charsets.UTF_8) { lines -> lines.any(::containsCp1251Mojibake) }
                    if (broken) badFiles += root.relativize(file).toString()
                }
                return FileVisitResult.CONTINUE
            }
        })

        assertFalse(
            badFiles.isNotEmpty(),
            "Found broken Russian text encoding in: ${badFiles.joinToString()}",
        )
    }

    private val sourceExtensions = setOf("kt", "xml")
    private val suspiciousPairRegex = Regex("""[\u0413\u0420\u0421][\u00a0-\u00ff\u0400-\u040f\u2010-\u202f\u20ac]""")
    private val brokenUtf8PunctuationPrefix = "\u0432\u0402"

    private fun containsCp1251Mojibake(text: String): Boolean {
        return suspiciousPairRegex.containsMatchIn(text) || brokenUtf8PunctuationPrefix in text
    }

    private fun scheduleItem(id: Long, nextEpisodeAtSeconds: Long): ScheduleAnime {
        return ScheduleAnime(
            anime = hostAnime(id).copy(year = null),
            airedEpisodes = 0,
            totalEpisodes = 0,
            previousEpisodeAtSeconds = 0L,
            nextEpisodeAtSeconds = nextEpisodeAtSeconds,
        )
    }
}
