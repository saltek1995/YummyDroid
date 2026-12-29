package me.yummydroid.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OfflineMimeTypeTest {
    @Test
    fun savedFilesUseTheSharedContainerTypesIncludingDashSegments() {
        assertEquals("video/mp4", "segment.M4S".offlineMimeType())
        for (name in listOf("master.m3u8", "video.mpd", "file.mp4", "video.mkv", "file.webm", "segment.ts")) {
            assertEquals(name.mimeTypeFromFileName(), name.offlineMimeType(), name)
        }
        assertNull("movie.mp4.part".offlineMimeType())
    }
}
