package eu.kanade.tachiyomi.ui.reader.epub

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EpubReaderHtmlBuilderTest {

    @Test
    fun `allows virtual host and local inline schemes while blocking external hosts`() {
        assertFalse(EpubReaderHtmlBuilder.shouldBlockRequest("https", EpubReaderHtmlBuilder.VIRTUAL_HOST))
        assertFalse(EpubReaderHtmlBuilder.shouldBlockRequest("data", null))
        assertFalse(EpubReaderHtmlBuilder.shouldBlockRequest("about", null))
        assertFalse(EpubReaderHtmlBuilder.shouldBlockRequest("blob", null))

        assertTrue(EpubReaderHtmlBuilder.shouldBlockRequest("https", "example.com"))
        assertTrue(EpubReaderHtmlBuilder.shouldBlockRequest("http", "analytics.example.org"))
        assertTrue(EpubReaderHtmlBuilder.shouldBlockRequest("file", null))
        assertTrue(EpubReaderHtmlBuilder.shouldBlockRequest("content", null))
    }

    @Test
    fun `builds virtual chapter url with encoded segments and render token`() {
        val url = EpubReaderHtmlBuilder.buildChapterUrl("OEBPS/Text/chapter 10.xhtml", 7L)
        assertEquals(
            "https://epub.tankobon.local/OEBPS/Text/chapter%2010.xhtml?__tb_render=7",
            url,
        )
    }
}
