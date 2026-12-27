package eu.kanade.tachiyomi.ui.main

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import eu.kanade.domain.chapter.interactor.SyncVolumesWithSource
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.copyFrom
import eu.kanade.domain.manga.model.toSManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetVolumesByMangaId
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.toMangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.LocalSourceFileSystem
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale

data class ImportFileInfo(
    val uri: Uri,
    val fileName: String,
    val extension: String,
    val sizeBytes: Long,
    val suggestedSeriesTitle: String,
)

sealed interface ImportResult {
    data class Success(
        val mangaId: Long,
        val volumeId: Long,
        val seriesTitle: String,
        val fileName: String,
    ) : ImportResult

    data object NoStorageConfigured : ImportResult
    data object UnsupportedFormat : ImportResult
    data class Error(val message: String) : ImportResult
}

/**
 * Handles opening and importing local readable files (EPUB, CBZ, CBR, CB7, CBT, ZIP, RAR, 7Z, TAR)
 * directly into Tankobon's local library folder without requiring manual file moves.
 */
object FileImportHelper {

    val SUPPORTED_EXTENSIONS: Set<String> = setOf(
        "epub",
        "cbz",
        "cbr",
        "cb7",
        "cbt",
        "zip",
        "rar",
        "7z",
        "tar",
    )

    private val MIME_TO_EXTENSION: Map<String, String> = mapOf(
        "application/epub+zip" to "epub",
        "application/vnd.comicbook+zip" to "cbz",
        "application/x-cbz" to "cbz",
        "application/vnd.comicbook-rar" to "cbr",
        "application/x-cbr" to "cbr",
        "application/x-cb7" to "cb7",
        "application/x-cbt" to "cbt",
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "application/x-rar-compressed" to "rar",
        "application/vnd.rar" to "rar",
        "application/x-7z-compressed" to "7z",
        "application/x-tar" to "tar",
    )

    private val TRAILING_NOISE_REGEX = Regex(
        """(?i)(\s*[\[(][^\]\)]*[\])]\s*$|\s*[-_.]?\s*(vol(?:ume)?|ch(?:apter)?|book|bk|v)\s*\.?\s*\d+(?:\s*[-–~]\s*\d+)?\s*$|\s*#\s*\d+\s*$)""",
    )
    private val INVALID_FILENAME_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val MULTI_SPACE_REGEX = Regex("""\s{2,}""")

    fun isSupportedFileName(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in SUPPORTED_EXTENSIONS
    }

    fun extensionFromMime(mimeType: String?): String? {
        if (mimeType.isNullOrBlank()) return null
        return MIME_TO_EXTENSION[mimeType.lowercase(Locale.ROOT).substringBefore(';').trim()]
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .replace(INVALID_FILENAME_CHARS, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim('.', ' ')
        return cleaned.ifEmpty { "Imported Book" }
    }

    /**
     * Derives a clean series folder name from a volume filename so multiple volumes of the same
     * series group automatically under one library entry.
     */
    fun deriveSeriesTitle(fileName: String): String {
        var base = fileName.substringBeforeLast('.', fileName).replace('_', ' ').trim()
        // Repeatedly strip trailing tags like "[Digital]", "(2025)", "Vol. 01", "#03"
        repeat(4) {
            val next = base.replace(TRAILING_NOISE_REGEX, "").trim()
            if (next.length >= 2 && next != base) {
                base = next
            } else {
                return@repeat
            }
        }
        return sanitizeFileName(base)
    }

    fun ensureUniqueFileName(desired: String, existingNames: Set<String>): String {
        if (desired !in existingNames) return desired
        val ext = desired.substringAfterLast('.', "")
        val base = if (ext.isNotEmpty() && desired.contains('.')) {
            desired.substringBeforeLast('.')
        } else {
            desired
        }
        var counter = 2
        while (counter < 1000) {
            val candidate = if (ext.isNotEmpty()) "$base ($counter).$ext" else "$base ($counter)"
            if (candidate !in existingNames) return candidate
            counter++
        }
        return "${System.currentTimeMillis()}_$desired"
    }

    fun inspectUri(context: Context, uri: Uri, intentMimeType: String? = null): ImportFileInfo? {
        var displayName: String? = null
        var sizeBytes = -1L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
        }

        val rawName = displayName?.takeIf(String::isNotBlank)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank)
            ?: return null

        val lowerName = rawName.lowercase(Locale.ROOT)
        if (lowerName.endsWith(".tachibk")) return null

        val extFromName = rawName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val resolvedMime = intentMimeType ?: runCatching { context.contentResolver.getType(uri) }.getOrNull()
        val ext = when {
            extFromName in SUPPORTED_EXTENSIONS -> extFromName
            else -> extensionFromMime(resolvedMime) ?: return null
        }

        val sanitizedBase = sanitizeFileName(rawName.substringBeforeLast('.', rawName))
        val normalizedFileName = if (rawName.substringAfterLast('.', "").lowercase(Locale.ROOT) == ext) {
            sanitizeFileName(rawName)
        } else {
            "$sanitizedBase.$ext"
        }

        return ImportFileInfo(
            uri = uri,
            fileName = normalizedFileName,
            extension = ext,
            sizeBytes = sizeBytes,
            suggestedSeriesTitle = deriveSeriesTitle(normalizedFileName),
        )
    }

    suspend fun importToLocalLibrary(
        context: Context,
        info: ImportFileInfo,
        seriesTitleOverride: String? = null,
    ): ImportResult = withContext(Dispatchers.IO) {
        if (info.extension !in SUPPORTED_EXTENSIONS) {
            return@withContext ImportResult.UnsupportedFormat
        }
        try {
            val fileSystem: LocalSourceFileSystem = Injekt.get()
            val baseDir = fileSystem.getBaseDirectory()
                ?: return@withContext ImportResult.NoStorageConfigured

            val seriesFolderName = sanitizeFileName(
                seriesTitleOverride?.takeIf(String::isNotBlank) ?: info.suggestedSeriesTitle,
            )
            val seriesDir = baseDir.findFile(seriesFolderName)?.takeIf { it.isDirectory }
                ?: baseDir.createDirectory(seriesFolderName)
                ?: return@withContext ImportResult.Error("Unable to create folder \"$seriesFolderName\"")

            val existingNames = seriesDir.listFiles()
                .orEmpty()
                .mapNotNull { it.name }
                .toSet()
            val targetFileName = ensureUniqueFileName(info.fileName, existingNames)
            val targetFile = seriesDir.createFile(targetFileName)
                ?: return@withContext ImportResult.Error("Unable to create file \"$targetFileName\"")

            val input = context.contentResolver.openInputStream(info.uri)
                ?: run {
                    targetFile.delete()
                    return@withContext ImportResult.Error("Unable to read source file")
                }

            val output = targetFile.openOutputStream()
            input.use { src ->
                output.use { dst ->
                    src.copyTo(dst, bufferSize = 64 * 1024)
                }
            }

            val sourceManager: SourceManager = Injekt.get()
            val localSource = sourceManager.get(LocalSource.ID) as? LocalSource
                ?: return@withContext ImportResult.Error("Local library source unavailable")

            val networkToLocalManga: NetworkToLocalManga = Injekt.get()
            val getMangaByUrlAndSourceId: GetMangaByUrlAndSourceId = Injekt.get()
            val updateManga: UpdateManga = Injekt.get()
            val syncVolumesWithSource: SyncVolumesWithSource = Injekt.get()
            val getVolumesByMangaId: GetVolumesByMangaId = Injekt.get()

            val initialManga = getMangaByUrlAndSourceId.await(seriesFolderName, LocalSource.ID)
                ?: networkToLocalManga(
                    Manga.create().copy(
                        url = seriesFolderName,
                        title = seriesFolderName,
                        source = LocalSource.ID,
                        favorite = true,
                        dateAdded = System.currentTimeMillis(),
                    ),
                )

            val dbManga = if (!initialManga.favorite) {
                updateManga.awaitUpdateFavorite(initialManga.id, true)
                initialManga.copy(favorite = true)
            } else {
                initialManga
            }

            val sManga = dbManga.toSManga().apply {
                url = seriesFolderName
                if (title.isBlank()) title = seriesFolderName
            }
            val update = localSource.getMangaUpdate(
                manga = sManga,
                volumes = emptyList(),
                fetchDetails = true,
                fetchVolumes = true,
            )
            updateManga.await(
                dbManga.copyFrom(update.manga).copy(initialized = true).toMangaUpdate(),
            )
            syncVolumesWithSource.await(
                rawSourceChapters = update.volumes,
                manga = dbManga,
                source = localSource,
                manualFetch = true,
            )

            val targetUrl = "$seriesFolderName/$targetFileName"
            val volumes = getVolumesByMangaId.await(dbManga.id)
            val importedVolume = volumes.firstOrNull { it.url == targetUrl }
                ?: volumes.firstOrNull { it.url.endsWith("/$targetFileName") }
                ?: volumes.firstOrNull()
                ?: return@withContext ImportResult.Error("Imported file could not be indexed")

            ImportResult.Success(
                mangaId = dbManga.id,
                volumeId = importedVolume.id,
                seriesTitle = seriesFolderName,
                fileName = targetFileName,
            )
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Direct file import failed for ${info.fileName}" }
            ImportResult.Error(e.message ?: "Unexpected import error")
        }
    }
}
