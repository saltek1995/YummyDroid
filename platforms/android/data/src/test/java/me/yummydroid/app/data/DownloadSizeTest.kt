package me.yummydroid.app.data

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class DownloadSizeTest {
    @Test
    fun totalSizeBytesCountsFilesRecursivelyAndIgnoresMissingPaths() {
        val root = Files.createTempDirectory("yummydroid-size-test").toFile()
        try {
            val child = root.resolve("child").also { it.mkdirs() }
            root.resolve("one.bin").writeBytes(ByteArray(5))
            child.resolve("two.bin").writeBytes(ByteArray(7))

            assertEquals(12L, root.totalSizeBytes())
            assertEquals(0L, root.resolve("missing").totalSizeBytes())
        } finally {
            root.deleteRecursively()
        }
    }
}
