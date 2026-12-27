package eu.kanade.tachiyomi.ui.main

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FileImportHelperTest {

    @Test
    fun `recognizes supported comic and ebook extensions`() {
        assertTrue(FileImportHelper.isSupportedFileName("book.epub"))
        assertTrue(FileImportHelper.isSupportedFileName("manga.CBZ"))
        assertTrue(FileImportHelper.isSupportedFileName("issue.cbr"))
        assertTrue(FileImportHelper.isSupportedFileName("archive.cb7"))
        assertTrue(FileImportHelper.isSupportedFileName("bundle.cbt"))
        assertTrue(FileImportHelper.isSupportedFileName("vol1.zip"))
        assertTrue(FileImportHelper.isSupportedFileName("vol1.rar"))
        assertTrue(FileImportHelper.isSupportedFileName("vol1.7z"))
        assertTrue(FileImportHelper.isSupportedFileName("vol1.tar"))
        assertFalse(FileImportHelper.isSupportedFileName("backup.tachibk"))
        assertFalse(FileImportHelper.isSupportedFileName("photo.jpg"))
        assertFalse(FileImportHelper.isSupportedFileName("notes.txt"))
    }

    @Test
    fun `derives clean series title from volume filename`() {
        assertEquals("Dungeon Meshi", FileImportHelper.deriveSeriesTitle("Dungeon_Meshi_Vol. 01 [Digital].cbz"))
        assertEquals("The Hobbit", FileImportHelper.deriveSeriesTitle("The Hobbit (2024).epub"))
        assertEquals("One Piece", FileImportHelper.deriveSeriesTitle("One Piece v01-03.cbr"))
        assertEquals("Standalone Novel", FileImportHelper.deriveSeriesTitle("Standalone Novel.epub"))
    }

    @Test
    fun `sanitizes illegal characters and resolves duplicates`() {
        assertEquals("My Book 1", FileImportHelper.sanitizeFileName("My: Book / 1?."))
        assertEquals(
            "Book (2).epub",
            FileImportHelper.ensureUniqueFileName("Book.epub", setOf("Book.epub")),
        )
        assertEquals(
            "Book (3).epub",
            FileImportHelper.ensureUniqueFileName("Book.epub", setOf("Book.epub", "Book (2).epub")),
        )
    }

    @Test
    fun `maps MIME types to extensions`() {
        assertEquals("epub", FileImportHelper.extensionFromMime("application/epub+zip"))
        assertEquals("cbz", FileImportHelper.extensionFromMime("application/vnd.comicbook+zip"))
        assertEquals("cbr", FileImportHelper.extensionFromMime("application/x-cbr; charset=utf-8"))
        assertEquals(null, FileImportHelper.extensionFromMime("image/png"))
    }
}
