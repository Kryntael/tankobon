package mihon.core.archive

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class EpubParserTest {

    private fun parserFor(files: Map<String, String>): EpubParser {
        return EpubParser(
            entryNames = files.keys,
            openStream = { name ->
                files[name]?.toByteArray(StandardCharsets.UTF_8)?.let(::ByteArrayInputStream)
            },
        )
    }

    @Test
    fun `detects reflowable text epub and parses epub3 nav toc and metadata`() {
        val longProse = (
            "The evening lanterns flickered above Kamo River " +
                "as the rain began to soften into mist. "
            ).repeat(12)
        val files = mapOf(
            "META-INF/container.xml" to """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent(),
            "OEBPS/content.opf" to """
                <?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Lanterns Over Kamo River</dc:title>
                    <dc:creator>A. Takahashi</dc:creator>
                    <dc:description>A quiet tale about paper lanterns.</dc:description>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="cover" href="images/cover.jpg" media-type="image/jpeg" properties="cover-image"/>
                    <item id="c1" href="text/chapter%201.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="text/chapter2.xhtml" media-type="text/html"/>
                  </manifest>
                  <spine>
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                  </spine>
                </package>
            """.trimIndent(),
            "OEBPS/nav.xhtml" to """
                <html><body>
                  <nav epub:type="toc">
                    <ol>
                      <li><a href="text/chapter%201.xhtml#start">Chapter 1: Rain</a></li>
                      <li><a href="text/chapter2.xhtml">Chapter 2: Lanterns</a></li>
                    </ol>
                  </nav>
                </body></html>
            """.trimIndent(),
            "OEBPS/text/chapter 1.xhtml" to "<html><body><h1 id=\"start\">Rain</h1><p>$longProse</p></body></html>",
            "OEBPS/text/chapter2.xhtml" to "<html><body><h1>Lanterns</h1><p>$longProse</p></body></html>",
            "OEBPS/images/cover.jpg" to "fakejpg",
        )

        val parser = parserFor(files)
        assertTrue(parser.isReflowableTextEpub())

        val meta = parser.getBookMetadata()
        assertEquals("Lanterns Over Kamo River", meta.title)
        assertEquals("A. Takahashi", meta.author)
        assertEquals("A quiet tale about paper lanterns.", meta.description)
        assertEquals("OEBPS/images/cover.jpg", meta.coverEntry)
        assertEquals(2, meta.spine.size)
        assertEquals(2, meta.toc.size)
        assertEquals("Chapter 1: Rain", meta.toc[0].title)
        assertEquals("start", meta.toc[0].fragment)
        assertEquals("OEBPS/text/chapter 1.xhtml", meta.toc[0].entryPath)
        assertEquals("OEBPS/text/chapter2.xhtml", meta.toc[1].entryPath)
    }

    @Test
    fun `detects image-only manga epub as non-reflowable and extracts images safely`() {
        val files = mapOf(
            "META-INF/container.xml" to """
                <container version="1.0"><rootfiles>
                  <rootfile full-path="OEBPS/content.opf"/>
                </rootfiles></container>
            """.trimIndent(),
            "OEBPS/content.opf" to """
                <package version="2.0">
                  <manifest>
                    <item id="p1" href="page1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="p2" href="page2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="p1"/>
                    <itemref idref="p2"/>
                  </spine>
                </package>
            """.trimIndent(),
            "OEBPS/toc.ncx" to """
                <ncx><navMap>
                  <navPoint id="n1"><navLabel><text>Cover</text></navLabel><content src="page1.xhtml"/></navPoint>
                  <navPoint id="n2"><navLabel><text>Page 2</text></navLabel><content src="page2.xhtml"/></navPoint>
                </navMap></ncx>
            """.trimIndent(),
            "OEBPS/page1.xhtml" to
                "<html><head><title>Page 1</title></head><body><img src=\"images/001%20cover.png\"/></body></html>",
            "OEBPS/page2.xhtml" to "<html><body><svg><image xlink:href=\"images/002.png\"/></svg></body></html>",
            "OEBPS/images/001 cover.png" to "pngdata1",
            "OEBPS/images/002.png" to "pngdata2",
        )

        val parser = parserFor(files)
        assertFalse(parser.isReflowableTextEpub())
        assertEquals(listOf("OEBPS/images/001 cover.png", "OEBPS/images/002.png"), parser.getImagesFromPages())
        assertEquals("Cover", parser.getBookMetadata().toc.first().title)
    }

    @Test
    fun `handles missing package document and url-encoded or fragment paths without throwing`() {
        val parser = parserFor(mapOf("OEBPS/chapter+1 file.xhtml" to "<html><body>hi</body></html>"))
        assertFalse(parser.isReflowableTextEpub())
        assertTrue(parser.getImagesFromPages().isEmpty())
        assertNull(parser.resolveEntryName("OEBPS/missing.xhtml"))
        assertEquals(
            "OEBPS/chapter+1 file.xhtml",
            parser.resolveEntryName("OEBPS/chapter+1%20file.xhtml#sec1"),
        )
    }

    @Test
    fun `resolves relative paths with parent traversal and strips fragments`() {
        assertEquals(
            "OEBPS/images/fig 1.png",
            EpubParser.resolveRelativePath("OEBPS/text", "../images/fig%201.png#top"),
        )
        assertEquals(
            "content/style.css",
            EpubParser.resolveRelativePath("content/chapters", "../style.css?v=1"),
        )
    }

    @Test
    fun `toc-first metadata parsing avoids opening spine xhtml files`() {
        val opened = mutableListOf<String>()
        val files = mapOf(
            "META-INF/container.xml" to """
                <container version="1.0"><rootfiles>
                  <rootfile full-path="OEBPS/content.opf"/>
                </rootfiles></container>
            """.trimIndent(),
            "OEBPS/content.opf" to """
                <package version="2.0">
                  <manifest>
                    <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                  </spine>
                </package>
            """.trimIndent(),
            "OEBPS/toc.ncx" to """
                <ncx><navMap>
                  <navPoint id="n1"><navLabel><text>Chapter One</text></navLabel><content src="ch1.xhtml"/></navPoint>
                  <navPoint id="n2"><navLabel><text>Chapter Two</text></navLabel><content src="ch2.xhtml"/></navPoint>
                </navMap></ncx>
            """.trimIndent(),
            "OEBPS/ch1.xhtml" to "<html><body><p>Should not be parsed during metadata load</p></body></html>",
            "OEBPS/ch2.xhtml" to "<html><body><p>Should not be parsed during metadata load</p></body></html>",
        )
        val parser = EpubParser(
            entryNames = files.keys,
            openStream = { name ->
                opened.add(name)
                files[name]?.toByteArray(StandardCharsets.UTF_8)?.let(::ByteArrayInputStream)
            },
        )
        val meta = parser.getBookMetadata()
        assertEquals(listOf("Chapter One", "Chapter Two"), meta.toc.map { it.title })
        assertFalse(opened.contains("OEBPS/ch1.xhtml"))
        assertFalse(opened.contains("OEBPS/ch2.xhtml"))
    }
}
