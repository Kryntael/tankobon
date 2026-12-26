package mihon.core.archive

import org.jsoup.nodes.Document
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Wrapper over ArchiveReader to load files, metadata, TOC, and images from epub format.
 *
 * Uses selective text/metadata preloading plus a bounded thread-safe LRU cache for binary assets
 * so large illustrated novels open quickly without decompressing the entire archive upfront.
 */
class EpubReader(private val reader: ArchiveReader) : Closeable by reader {

    private val cacheLock = Any()
    private val entryNames: Set<String> by lazy {
        reader.useEntries { entries ->
            entries.filter { it.isFile }.map { it.name }.toSet()
        }
    }

    private var textEntries: Map<String, ByteArray>? = null

    private val assetCache = object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {}
    private var assetCacheBytes = 0L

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
        if (textEntries == null) {
            textEntries = reader.readAllEntries(maxTotalBytes, maxEntryBytes)
        }
    }

    /**
     * Fast preload for novel reading: reads only XML/OPF/NCX/XHTML/HTML/CSS/SVG files in one
     * linear pass so books with large embedded illustrations open almost instantaneously.
     * Images and fonts are loaded lazily on demand and kept in a bounded LRU cache.
     */
    fun preloadTextEntries(
        maxTotalBytes: Long = DEFAULT_TEXT_PRELOAD_BYTES,
        maxEntryBytes: Long = DEFAULT_TEXT_ENTRY_BYTES,
    ) {
        if (textEntries == null) {
            textEntries = reader.readEntriesMatching(maxTotalBytes, maxEntryBytes) { entry ->
                isFastPreloadEntry(entry.name)
            }
        }
    }

    private fun isFastPreloadEntry(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext == "xml" ||
            ext == "opf" ||
            ext == "ncx" ||
            ext == "xhtml" ||
            ext == "html" ||
            ext == "htm" ||
            ext == "css" ||
            ext == "svg"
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
        textEntries?.get(entryName)?.let { return ByteArrayInputStream(it) }
        synchronized(cacheLock) {
            assetCache[entryName]?.let { return ByteArrayInputStream(it) }
        }
        return reader.getInputStream(entryName)
    }

    fun readEntryBytes(entryName: String): ByteArray? {
        val resolved = parser.resolveEntryName(entryName) ?: return null
        textEntries?.get(resolved)?.let { return it }
        synchronized(cacheLock) {
            assetCache[resolved]?.let { return it }
        }
        val bytes = reader.getInputStream(resolved)?.use { it.readBytes() } ?: return null
        if (bytes.size <= MAX_CACHED_ASSET_BYTES) {
            synchronized(cacheLock) {
                val existing = assetCache.remove(resolved)
                if (existing != null) assetCacheBytes -= existing.size
                assetCache[resolved] = bytes
                assetCacheBytes += bytes.size
                val iterator = assetCache.entries.iterator()
                while (assetCacheBytes > MAX_ASSET_CACHE_BYTES && iterator.hasNext()) {
                    val evicted = iterator.next()
                    assetCacheBytes -= evicted.value.size
                    iterator.remove()
                }
            }
        }
        return bytes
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

    companion object {
        private const val DEFAULT_TEXT_PRELOAD_BYTES = 24L * 1024 * 1024
        private const val DEFAULT_TEXT_ENTRY_BYTES = 4L * 1024 * 1024
        private const val MAX_ASSET_CACHE_BYTES = 16L * 1024 * 1024
        private const val MAX_CACHED_ASSET_BYTES = 4L * 1024 * 1024
    }
}
