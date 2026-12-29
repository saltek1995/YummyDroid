package me.yummydroid.app

import java.io.ByteArrayOutputStream
import java.io.SequenceInputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import me.yummydroid.app.data.LibraryEntry
import me.yummydroid.app.data.LibraryFormat
import me.yummydroid.app.data.UserAnimeListMark

class LibraryTransferTest {
    private val entries = UserAnimeListMark.entries.map {
        LibraryEntry(10L + it.id, 100L + it.id, "A < B & C \"旅\"", it)
    }

    @Test
    fun bothFormatsPreserveAllFiveStatusesAndExternalIds() {
        for (format in LibraryFormat.entries) {
            val export = libraryExportPreview(format, entries)
            assertEquals(0, export.skipped)
            val encoded = export.encode()
            val parsed = readLibraryFile(encoded.byteInputStream())
            assertEquals(format, parsed.format)
            assertEquals(entries.associate { it.externalId!! to it.status!! }, parsed.statuses)
            assertEquals(5, parsed.preview(entries).unchanged)
            if (format == LibraryFormat.MyAnimeList) {
                assertTrue("A &lt; B &amp; C" in encoded)
                assertTrue("<my_status>On-Hold</my_status>" in encoded)
            } else {
                assertTrue("\"target_type\":\"Anime\"" in encoded)
                assertTrue("\"status\":\"on_hold\"" in encoded)
            }
        }
    }

    @Test
    fun gzipMalAcceptsCdataAndNumericStatusesAndSkipsMissingIds() {
        val xml = """<?xml version="1.0"?>
            <myanimelist>
              <anime><series_animedb_id>44</series_animedb_id><my_status><![CDATA[Plan to Watch]]></my_status></anime>
              <anime><series_animedb_id>45</series_animedb_id><my_status>3</my_status></anime>
              <anime><series_title>Same title</series_title><my_status>Completed</my_status></anime>
            </myanimelist>"""
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(xml.encodeToByteArray()) }
        val file = readLibraryFile(bytes.toByteArray().inputStream())
        assertEquals(3, file.count)
        assertEquals(mapOf(44L to UserAnimeListMark.Planned, 45L to UserAnimeListMark.Postponed), file.statuses)
    }

    @Test
    fun previewSkipsUnverifiedTitlesMangaUnknownStatusesAndConflictingRows() {
        val input = """[
            {"target_type":"Anime","target_id":10,"status":"watching"},
            {"target_type":"Anime","target_id":10,"status":"completed"},
            {"target_type":"Manga","target_id":11,"status":"completed"},
            {"target_type":"Anime","target_title":"Same title","status":"planned"},
            {"target_type":"Anime","target_id":13,"status":"unknown"},
            {"target_type":"Anime","target_id":14,"status":"planned"},
            {"target_type":"Anime","target_id":15,"status":"on_hold"},
            {"target_type":"Anime","target_id":16,"status":"completed"},
            {"target_type":"Anime","target_id":16,"status":"completed"},
            {"target_type":"Anime","target_id":17,"status":"rewatching"},
            {"target_type":"Anime","target_id":18,"status":"planned"}
        ]"""
        val file = readLibraryFile(input.byteInputStream())
        val preview = file.preview(listOf(
            LibraryEntry(1, 14, "Same title", null),
            LibraryEntry(2, 15, "Same title", UserAnimeListMark.Planned),
            LibraryEntry(3, 16, "Same title", UserAnimeListMark.Watched),
            LibraryEntry(4, 17, "Same title", null),
            LibraryEntry(5, 17, "Same title", null),
        ))
        assertEquals(8, preview.skipped)
        assertEquals(1, preview.unchanged)
        assertEquals(listOf(1L), preview.changes(replace = false).map { it.entry.animeId })
        assertEquals(listOf(1L, 2L), preview.changes(replace = true).map { it.entry.animeId })
        assertEquals(UserAnimeListMark.Postponed, preview.conflicts.single().requested)
    }

    @Test
    fun exportSkipsFavoritesOnlyAndMissingOrAmbiguousRemoteIds() {
        val export = libraryExportPreview(LibraryFormat.Shikimori, listOf(
            LibraryEntry(1, 51, "Favorite", null),
            LibraryEntry(2, null, "Missing", UserAnimeListMark.Watching),
            LibraryEntry(3, 53, "First", UserAnimeListMark.Watched),
            LibraryEntry(4, 53, "Second", UserAnimeListMark.Watched),
            LibraryEntry(5, 54, "Unique", UserAnimeListMark.Dropped),
        ))
        assertEquals(4, export.skipped)
        assertEquals(54L, export.entries.single().externalId)
    }

    @Test
    fun twoExternalIdsForTheSameAnimeCannotBeAppliedEvenWhenReplacingConflicts() {
        val file = readLibraryFile(
            """[{"anime_id":13,"status":"planned"},{"anime_id":14,"status":"watching"}]""".byteInputStream(),
        )
        val preview = file.preview(listOf(
            LibraryEntry(1, 13, "First", null),
            LibraryEntry(1, 14, "Second", UserAnimeListMark.Watched),
        ))
        assertEquals(2, preview.skipped)
        assertTrue(preview.changes(replace = true).isEmpty())
    }

    @Test
    fun gzipLimitsBothTheSourceFileAndTheInflatedPayload() {
        val limit = 16 * 1024 * 1024
        val gzip = ByteArrayOutputStream()
        GZIPOutputStream(gzip).use { it.write("[]".encodeToByteArray()) }
        val oversizedFile = SequenceInputStream(gzip.toByteArray().inputStream(), ByteArray(limit).inputStream())
        assertFailsWith<IllegalArgumentException> { readLibraryFile(oversizedFile) }

        gzip.reset()
        GZIPOutputStream(gzip).use { stream ->
            val spaces = ByteArray(8192) { ' '.code.toByte() }
            repeat(limit / spaces.size) { stream.write(spaces) }
            stream.write("[]".encodeToByteArray())
        }
        assertFailsWith<IllegalArgumentException> { readLibraryFile(gzip.toByteArray().inputStream()) }
    }

    @Test
    fun invalidRowsStillCountTowardsTheFileLimit() {
        val json = "[" + "{},".repeat(20_000) + "{}]"
        val xml = "<myanimelist>" + "<anime/>".repeat(20_001) + "</myanimelist>"
        assertFailsWith<IllegalArgumentException> { readLibraryFile(json.byteInputStream()) }
        assertFailsWith<IllegalArgumentException> { readLibraryFile(xml.byteInputStream()) }
    }

    @Test
    fun xmlDoesNotMatchRepeatedFieldsOrThePrefixOfLongFields() {
        val xml = """<myanimelist>
            <anime><series_animedb_id>42${" ".repeat(128)}7</series_animedb_id><my_status>1</my_status></anime>
            <anime><series_animedb_id>43</series_animedb_id><my_status>1</my_status><my_status>2</my_status></anime>
        </myanimelist>"""
        val parsed = readLibraryFile(xml.byteInputStream())
        assertEquals(2, parsed.count)
        assertTrue(parsed.statuses.isEmpty())
    }

    @Test
    fun malformedOrEntityBearingXmlIsRejectedWithoutAnyLookup() {
        assertFailsWith<IllegalArgumentException> {
            readLibraryFile("""<!DOCTYPE myanimelist [<!ENTITY x "x">]><myanimelist/>""".byteInputStream())
        }
        assertFailsWith<IllegalArgumentException> {
            readLibraryFile("""<!DOCTYPE myanimelist SYSTEM "file:///missing.dtd"><myanimelist/>""".byteInputStream())
        }
        assertFailsWith<Exception> { readLibraryFile("<myanimelist><anime>".byteInputStream()) }
        assertFailsWith<Exception> { readLibraryFile("<unrelated/>".byteInputStream()) }
    }
}
