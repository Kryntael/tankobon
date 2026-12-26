package mihon.core.archive

import org.jsoup.nodes.Document
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Wrapper over ArchiveReader to load files, metadata, TOC, and images from epub format.
 */
class EpubReader(private val reader: ArchiveReader) : Closeable by reader {

    private val entryNames: Set<String> by lazy {
        reader.useEntries { entries ->
            entries.filter { it.isFile }.map { it.name }.toSet()
        }
    }

    private var cachedEntries: Map<String, ByteArray>? = null

    private val parser: EpubParser by lazy {
        EpubParser(
            entryNames = entryNames,
            openStream = { name -> openRawEntry(name) },
        )
    }

    /**
     * Preloads archive entries in one linear pass for fast offline WebView chapter and asset serving.
     */
    fun preloadEntries(
        maxTotalBytes: Long = ArchiveReader.DEFAULT_MAX_TOTAL_BYTES,
        maxEntryBytes: Long = ArchiveReader.DEFAULT_MAX_ENTRY_BYTES,
    ) {
        if (cachedEntries == null) {
            cachedEntries = reader.readAllEntries(maxTotalBytes, maxEntryBytes)
        }
    }

    /**
     * Returns an input stream for reading the contents of the specified zip file entry.
     * Supports URL-encoded, fragment-bearing, or normalized paths.
     */
    fun getInputStream(entryName: String): InputStream? {
        val resolved = parser.resolveEntryName(entryName) ?: entryName
        return openRawEntry(resolved)
    }

    private fun openRawEntry(entryName: String): InputStream? {
        cachedEntries?.get(entryName)?.let { return ByteArrayInputStream(it) }
        return reader.getInputStream(entryName)
    }

    fun readEntryBytes(entryName: String): ByteArray? {
        val resolved = parser.resolveEntryName(entryName) ?: return null
        cachedEntries?.get(resolved)?.let { return it }
        return reader.getInputStream(resolved)?.use { it.readBytes() }
    }

    fun readTextEntry(entryName: String): String? {
        val bytes = readEntryBytes(entryName) ?: return null
        return String(bytes, StandardCharsets.UTF_8)
    }

    fun resolveEntryName(rawPath: String): String? = parser.resolveEntryName(rawPath)

    fun listEntryNames(): Set<String> = entryNames

    /**
     * Returns true when this EPUB contains substantial reflowable text across its opening spine items,
     * distinguishing books/light novels from image-only manga EPUBs.
     */
    fun isReflowableTextEpub(): Boolean = parser.isReflowableTextEpub()

    /**
     * Returns parsed OPF metadata, cover image path, ordered spine items, and table of contents.
     */
    fun getBookMetadata(): EpubBookMetadata = parser.getBookMetadata()

    /**
     * Returns the path of all the images found in the epub file.
     */
    fun getImagesFromPages(): List<String> = parser.getImagesFromPages()

    /**
     * Returns the path to the package document.
     */
    fun getPackageHref(): String = parser.getPackageHref()

    /**
     * Returns the package document where all the files are listed.
     */
    fun getPackageDocument(ref: String): Document {
        return parser.getPackageDocument(ref)
            ?: throw IllegalStateException("Package document not found: $ref")
    }
}
