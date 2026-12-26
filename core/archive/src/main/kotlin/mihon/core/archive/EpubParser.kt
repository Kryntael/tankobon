package mihon.core.archive

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class EpubChapter(
    val index: Int,
    val title: String,
    val href: String,
    val entryPath: String,
    val fragment: String? = null,
)

data class EpubBookMetadata(
    val title: String?,
    val author: String?,
    val description: String?,
    val coverEntry: String?,
    val spine: List<EpubChapter>,
    val toc: List<EpubChapter>,
)

/**
 * Pure-JVM EPUB metadata, TOC, spine, and image parser backed by entry-name lookup
 * and an on-demand stream opener so it can be unit-tested without Android mmap APIs.
 */
class EpubParser(
    entryNames: Collection<String>,
    private val openStream: (String) -> InputStream?,
) {
    private val exactEntries: Set<String> = entryNames.toSet()

    private val slashEntries: Map<String, String> = buildMap {
        entryNames.forEach { name ->
            val normalized = normalizePath(name)
            putIfAbsent(normalized, name)
            putIfAbsent(decodeHref(normalized), name)
        }
    }

    private val lowerEntries: Map<String, String> = buildMap {
        entryNames.forEach { name ->
            val key = decodeHref(normalizePath(name)).lowercase(Locale.ROOT)
            putIfAbsent(key, name)
        }
    }

    val pathSeparator: String = if (exactEntries.any { it.contains('\\') } &&
        resolveEntryName("META-INF\\container.xml") != null
    ) {
        "\\"
    } else {
        "/"
    }

    /**
     * Resolves a potentially URL-encoded, relative, or backslash-separated path to an actual
     * entry name present in the archive, or null if no matching entry exists.
     */
    fun resolveEntryName(rawPath: String): String? {
        val stripped = stripFragmentAndQuery(rawPath).trim()
        if (stripped.isEmpty()) return null

        val candidates = linkedSetOf<String>()
        candidates.add(stripped)
        candidates.add(stripped.trimStart('/', '\\'))
        candidates.add(decodeHref(stripped))
        candidates.add(decodeHref(stripped).trimStart('/', '\\'))

        for (candidate in candidates) {
            if (candidate in exactEntries) return candidate
        }
        for (candidate in candidates) {
            val normalized = normalizePath(candidate)
            slashEntries[normalized]?.let { return it }
            slashEntries[decodeHref(normalized)]?.let { return it }
        }
        for (candidate in candidates) {
            val key = decodeHref(normalizePath(candidate)).lowercase(Locale.ROOT)
            lowerEntries[key]?.let { return it }
        }
        return null
    }

    fun getPackageHref(): String {
        val containerPath = resolveEntryName("META-INF/container.xml")
        if (containerPath != null) {
            val path = openStream(containerPath)?.use { input ->
                val metaDoc = Jsoup.parse(input, null, "", Parser.xmlParser())
                metaDoc.getElementsByTag("rootfile").first()?.attr("full-path")
            }
            if (!path.isNullOrBlank()) {
                return resolveEntryName(path) ?: path
            }
        }
        return resolveEntryName("OEBPS/content.opf")
            ?: exactEntries.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
            ?: "OEBPS/content.opf"
    }

    fun getPackageDocument(ref: String = getPackageHref()): Document? {
        val resolved = resolveEntryName(ref) ?: return null
        return openStream(resolved)?.use { Jsoup.parse(it, null, "", Parser.xmlParser()) }
    }

    fun getSpineEntries(document: Document, packageHref: String = getPackageHref()): List<String> {
        val manifest = document.select("manifest > item")
            .filter { node ->
                val mediaType = node.attr("media-type").lowercase(Locale.ROOT)
                val href = node.attr("href").lowercase(Locale.ROOT)
                mediaType == "application/xhtml+xml" ||
                    mediaType == "text/html" ||
                    (mediaType.isEmpty() && isHtmlFile(href)) ||
                    (mediaType == "application/octet-stream" && isHtmlFile(href))
            }
            .associateBy { it.attr("id") }

        val basePath = getParentDirectory(packageHref)
        val spine = document.select("spine > itemref").mapNotNull { itemref ->
            val idref = itemref.attr("idref")
            val item = manifest[idref] ?: return@mapNotNull null
            val resolved = resolveRelativePath(basePath, item.attr("href"))
            resolveEntryName(resolved) ?: resolved
        }
        if (spine.isNotEmpty()) return spine

        // Fallback if OPF spine was empty or used non-standard namespaces.
        return exactEntries
            .filter { isHtmlFile(it.lowercase(Locale.ROOT)) }
            .sorted()
    }

    fun getImagesFromPages(): List<String> {
        val packageHref = getPackageHref()
        val doc = getPackageDocument(packageHref) ?: return emptyList()
        val pages = getSpineEntries(doc, packageHref)
        val result = mutableListOf<String>()

        pages.forEach { pagePath ->
            val resolvedPage = resolveEntryName(pagePath) ?: return@forEach
            val document = openStream(resolvedPage)?.use { Jsoup.parse(it, null, "") } ?: return@forEach
            val imageBasePath = getParentDirectory(resolvedPage)

            document.allElements.forEach { element ->
                val rawSrc = when (element.tagName().lowercase(Locale.ROOT)) {
                    "img" -> element.attr("src")
                    "image" -> element.attr("xlink:href").ifBlank { element.attr("href") }
                    else -> ""
                }
                if (rawSrc.isNotBlank() && !isExternalOrDataUri(rawSrc)) {
                    val candidate = resolveRelativePath(imageBasePath, rawSrc)
                    result.add(resolveEntryName(candidate) ?: candidate)
                }
            }
        }

        return result
    }

    /**
     * Heuristic to distinguish reflowable text books/light novels from image-only manga EPUBs.
     * Checks up to the first 8 spine documents without decoding any image payloads.
     */
    fun isReflowableTextEpub(): Boolean {
        val packageHref = getPackageHref()
        val doc = getPackageDocument(packageHref) ?: return false
        val spine = getSpineEntries(doc, packageHref)
        if (spine.isEmpty()) return false

        var totalTextChars = 0
        var totalImages = 0
        var sampledDocs = 0
        var textBearingDocs = 0

        for (entry in spine.take(MAX_PROBED_SPINE_DOCS)) {
            val resolved = resolveEntryName(entry) ?: continue
            val xhtml = openStream(resolved)?.use { input ->
                Jsoup.parse(input, null, "")
            } ?: continue

            sampledDocs++
            val body = xhtml.body()
            val imgCount = body.select("img, image").size
            totalImages += imgCount

            body.select("script, style, svg, title").remove()
            val text = body.text().replace(WHITESPACE_REGEX, " ").trim()
            totalTextChars += text.length
            if (text.length >= 120) {
                textBearingDocs++
            }
            if (totalTextChars >= 400 || textBearingDocs >= 2) {
                return true
            }
        }

        if (sampledDocs == 0) return false
        val charsPerImage = totalTextChars.toFloat() / maxOf(totalImages, 1)
        return totalTextChars >= 120 && charsPerImage >= 60f
    }

    fun getBookMetadata(): EpubBookMetadata {
        val packageHref = getPackageHref()
        val doc = getPackageDocument(packageHref)
            ?: return EpubBookMetadata(
                title = null,
                author = null,
                description = null,
                coverEntry = null,
                spine = emptyList(),
                toc = emptyList(),
            )

        val title = firstNonBlankText(doc, "dc|title", "title")
        val author = firstNonBlankText(doc, "dc|creator", "creator")
        val description = firstNonBlankText(doc, "dc|description", "description")
            ?.let { raw -> Jsoup.parse(raw).text().trim().takeIf(String::isNotEmpty) }

        val basePath = getParentDirectory(packageHref)
        val coverEntry = findCoverEntry(doc, basePath)

        val spineEntries = getSpineEntries(doc, packageHref)
        val spinePathToIndex = LinkedHashMap<String, Int>()
        val resolvedSpine = spineEntries.mapIndexed { index, entry ->
            val resolved = resolveEntryName(entry) ?: entry
            spinePathToIndex.putIfAbsent(resolved, index)
            resolved
        }

        // Parse the explicit TOC first (nav.xhtml / toc.ncx) so opening a 60-chapter novel
        // only parses 1 document instead of 60 full HTML documents.
        val explicitToc = parseToc(doc, basePath, packageHref, spinePathToIndex)
        val tocTitleByIndex = explicitToc.associateBy({ it.index }, { it.title })

        val spineChapters = resolvedSpine.mapIndexed { index, resolved ->
            val chapterTitle = tocTitleByIndex[index]
                ?: if (explicitToc.isEmpty()) {
                    extractChapterTitle(resolved) ?: formatEntryTitle(resolved, index)
                } else {
                    formatEntryTitle(resolved, index)
                }
            EpubChapter(
                index = index,
                title = chapterTitle,
                href = resolved,
                entryPath = resolved,
            )
        }

        val toc = explicitToc.ifEmpty { spineChapters }

        return EpubBookMetadata(
            title = title,
            author = author,
            description = description,
            coverEntry = coverEntry,
            spine = spineChapters,
            toc = toc,
        )
    }

    private fun parseToc(
        packageDoc: Document,
        packageBasePath: String,
        packageHref: String,
        spinePathToIndex: Map<String, Int>,
    ): List<EpubChapter> {
        // 1. EPUB 3 navigation document (manifest item with properties="nav")
        val navItem = packageDoc.select("manifest > item")
            .firstOrNull { item ->
                item.attr("properties").split(WHITESPACE_REGEX).any { it == "nav" }
            }
        if (navItem != null) {
            val navPath = resolveEntryName(resolveRelativePath(packageBasePath, navItem.attr("href")))
            if (navPath != null) {
                val navEntries = parseEpub3Nav(navPath, spinePathToIndex)
                if (navEntries.isNotEmpty()) return navEntries
            }
        }

        // 2. EPUB 2 NCX table of contents
        val spineTocId = packageDoc.selectFirst("spine")?.attr("toc").orEmpty()
        val ncxItem = (
            spineTocId.takeIf(String::isNotEmpty)?.let { id ->
                packageDoc.selectFirst("manifest > item[id=$id]")
            }
                ?: packageDoc.selectFirst("manifest > item[media-type=application/x-dtbncx+xml]")
            )
        if (ncxItem != null) {
            val ncxPath = resolveEntryName(resolveRelativePath(packageBasePath, ncxItem.attr("href")))
            if (ncxPath != null) {
                val ncxEntries = parseEpub2Ncx(ncxPath, spinePathToIndex)
                if (ncxEntries.isNotEmpty()) return ncxEntries
            }
        }

        // Fallback: look for any .ncx file near package doc
        val fallbackNcx = resolveEntryName(resolveRelativePath(getParentDirectory(packageHref), "toc.ncx"))
            ?: exactEntries.firstOrNull { it.endsWith(".ncx", ignoreCase = true) }
        if (fallbackNcx != null) {
            return parseEpub2Ncx(fallbackNcx, spinePathToIndex)
        }

        return emptyList()
    }

    private fun parseEpub3Nav(navPath: String, spinePathToIndex: Map<String, Int>): List<EpubChapter> {
        val doc = openStream(navPath)?.use { Jsoup.parse(it, null, "") } ?: return emptyList()
        val navDir = getParentDirectory(navPath)
        val tocNav = doc.select("nav").firstOrNull { nav ->
            val epubType = nav.attr("epub:type").ifBlank { nav.attr("type") }
            epubType.split(WHITESPACE_REGEX).any { it.equals("toc", ignoreCase = true) }
        } ?: doc.selectFirst("nav") ?: return emptyList()

        return tocNav.select("a[href]").mapNotNull { link ->
            val rawHref = link.attr("href")
            if (rawHref.isBlank() || isExternalOrDataUri(rawHref)) return@mapNotNull null
            val fragment = rawHref.substringAfter('#', missingDelimiterValue = "").takeIf(String::isNotEmpty)
            val resolved = resolveEntryName(resolveRelativePath(navDir, rawHref)) ?: return@mapNotNull null
            val spineIndex = spinePathToIndex[resolved] ?: return@mapNotNull null
            val label = link.text().replace(WHITESPACE_REGEX, " ").trim()
                .ifEmpty { formatEntryTitle(resolved, spineIndex) }
            EpubChapter(
                index = spineIndex,
                title = label,
                href = rawHref,
                entryPath = resolved,
                fragment = fragment,
            )
        }.distinctBy { "${it.entryPath}#${it.fragment.orEmpty()}" }
    }

    private fun parseEpub2Ncx(ncxPath: String, spinePathToIndex: Map<String, Int>): List<EpubChapter> {
        val doc = openStream(ncxPath)?.use { Jsoup.parse(it, null, "", Parser.xmlParser()) } ?: return emptyList()
        val ncxDir = getParentDirectory(ncxPath)
        return doc.select("navPoint").mapNotNull { point ->
            val src = point.selectFirst("> content")?.attr("src").orEmpty()
            if (src.isBlank() || isExternalOrDataUri(src)) return@mapNotNull null
            val fragment = src.substringAfter('#', missingDelimiterValue = "").takeIf(String::isNotEmpty)
            val resolved = resolveEntryName(resolveRelativePath(ncxDir, src)) ?: return@mapNotNull null
            val spineIndex = spinePathToIndex[resolved] ?: return@mapNotNull null
            val label = point.selectFirst("> navLabel > text")?.text()?.replace(WHITESPACE_REGEX, " ")?.trim()
                .orEmpty()
                .ifEmpty { formatEntryTitle(resolved, spineIndex) }
            EpubChapter(
                index = spineIndex,
                title = label,
                href = src,
                entryPath = resolved,
                fragment = fragment,
            )
        }.distinctBy { "${it.entryPath}#${it.fragment.orEmpty()}" }
    }

    private fun findCoverEntry(doc: Document, basePath: String): String? {
        val coverProp = doc.select("manifest > item")
            .firstOrNull { item ->
                item.attr("properties").split(WHITESPACE_REGEX).any { it == "cover-image" }
            }
        if (coverProp != null) {
            resolveEntryName(resolveRelativePath(basePath, coverProp.attr("href")))?.let { return it }
        }
        val coverMetaId = doc.selectFirst("meta[name=cover]")?.attr("content")?.trim().orEmpty()
        if (coverMetaId.isNotEmpty()) {
            val coverItem = doc.selectFirst("manifest > item[id=$coverMetaId]")
            if (coverItem != null) {
                resolveEntryName(resolveRelativePath(basePath, coverItem.attr("href")))?.let { return it }
            }
        }
        return null
    }

    private fun extractChapterTitle(entryPath: String): String? {
        val resolved = resolveEntryName(entryPath) ?: return null
        val doc = openStream(resolved)?.use { Jsoup.parse(it, null, "") } ?: return null
        val heading = doc.selectFirst("h1, h2")?.text()?.replace(WHITESPACE_REGEX, " ")?.trim()
        if (!heading.isNullOrBlank() && heading.length in 2..120) {
            return heading
        }
        val title = doc.title().replace(WHITESPACE_REGEX, " ").trim()
        if (title.isNotBlank() && title.length in 2..120 && !GENERIC_TITLE_REGEX.matches(title)) {
            return title
        }
        return null
    }

    private fun firstNonBlankText(doc: Document, vararg selectors: String): String? {
        for (selector in selectors) {
            val text = doc.selectFirst(selector)?.text()?.trim()
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    companion object {
        private const val MAX_PROBED_SPINE_DOCS = 8
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val GENERIC_TITLE_REGEX =
            Regex("^(untitled|unknown|page\\s*\\d+|index|xhtml|document)$", RegexOption.IGNORE_CASE)

        fun normalizePath(path: String): String {
            return path.replace('\\', '/')
                .replace(Regex("/+"), "/")
                .trimStart('/')
        }

        fun stripFragmentAndQuery(rawPath: String): String {
            return rawPath.substringBefore('#').substringBefore('?')
        }

        fun decodeHref(rawPath: String): String {
            // Preserve literal '+' signs per RFC 3986 path semantics before URL-decoding.
            return try {
                URLDecoder.decode(rawPath.replace("+", "%2B"), StandardCharsets.UTF_8.name())
            } catch (_: IllegalArgumentException) {
                rawPath
            }
        }

        fun resolveRelativePath(baseDir: String, relativeRaw: String): String {
            val cleanedRelative = stripFragmentAndQuery(decodeHref(relativeRaw)).replace('\\', '/')
            val cleanedBase = baseDir.replace('\\', '/').trim('/')
            val combined = when {
                cleanedRelative.startsWith('/') -> cleanedRelative.trimStart('/')
                cleanedBase.isEmpty() -> cleanedRelative
                else -> "$cleanedBase/$cleanedRelative"
            }
            val segments = ArrayDeque<String>()
            combined.split('/').forEach { part ->
                when (part) {
                    "", "." -> Unit
                    ".." -> if (segments.isNotEmpty()) segments.removeLast()
                    else -> segments.addLast(part)
                }
            }
            return segments.joinToString("/")
        }

        fun getParentDirectory(path: String): String {
            val normalized = normalizePath(path)
            val idx = normalized.lastIndexOf('/')
            return if (idx >= 0) normalized.substring(0, idx) else ""
        }

        private fun isHtmlFile(path: String): Boolean {
            return path.endsWith(".xhtml", true) || path.endsWith(".html", true) || path.endsWith(".htm", true)
        }

        private fun isExternalOrDataUri(raw: String): Boolean {
            val lower = raw.trim().lowercase(Locale.ROOT)
            return lower.startsWith("http://") ||
                lower.startsWith("https://") ||
                lower.startsWith("data:") ||
                lower.startsWith("mailto:") ||
                lower.startsWith("javascript:")
        }

        private fun formatEntryTitle(entryPath: String, index: Int): String {
            val name = normalizePath(entryPath).substringAfterLast('/').substringBeforeLast('.')
            val readable = name.replace(Regex("[_-]+"), " ").trim()
            return if (readable.isNotEmpty()) readable else "Section ${index + 1}"
        }
    }
}
