package mihon.core.archive

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import me.zhanghai.android.libarchive.ArchiveException
import java.io.Closeable
import java.io.InputStream

class ArchiveReader(pfd: ParcelFileDescriptor) : Closeable {
    private val size = pfd.statSize
    private val address = Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, pfd.fileDescriptor, 0)

    fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T = ArchiveInputStream(address, size).use {
        block(generateSequence { it.getNextEntry() })
    }

    fun getInputStream(entryName: String): InputStream? {
        val archive = ArchiveInputStream(address, size)
        try {
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (entry.name == entryName) {
                    return archive
                }
            }
        } catch (e: ArchiveException) {
            archive.close()
            throw e
        }
        archive.close()
        return null
    }

    /**
     * Reads regular file entries in a single linear pass up to [maxTotalBytes] total
     * and [maxEntryBytes] per file. Skipped entries can still be read via [getInputStream].
     */
    fun readAllEntries(
        maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
        maxEntryBytes: Long = DEFAULT_MAX_ENTRY_BYTES,
    ): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        var totalBytes = 0L
        val buffer = ByteArray(16 * 1024)
        ArchiveInputStream(address, size).use { archive ->
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (!entry.isFile) continue
                if (totalBytes >= maxTotalBytes) break
                val out = java.io.ByteArrayOutputStream()
                var entryBytes = 0L
                var exceeded = false
                while (true) {
                    val read = archive.read(buffer)
                    if (read <= 0) break
                    entryBytes += read
                    if (entryBytes > maxEntryBytes || totalBytes + entryBytes > maxTotalBytes) {
                        exceeded = true
                        break
                    }
                    out.write(buffer, 0, read)
                }
                if (!exceeded) {
                    entries[entry.name] = out.toByteArray()
                    totalBytes += entryBytes
                }
            }
        }
        return entries
    }

    /**
     * Reads regular file entries matching [predicate] in a single linear pass up to [maxTotalBytes]
     * total and [maxEntryBytes] per file. Non-matching or oversized entries remain accessible via
     * [getInputStream] on demand.
     */
    fun readEntriesMatching(
        maxTotalBytes: Long = DEFAULT_PRELOAD_TEXT_BYTES,
        maxEntryBytes: Long = DEFAULT_PRELOAD_SINGLE_BYTES,
        predicate: (ArchiveEntry) -> Boolean,
    ): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        var totalBytes = 0L
        val buffer = ByteArray(16 * 1024)
        ArchiveInputStream(address, size).use { archive ->
            while (true) {
                val entry = archive.getNextEntry() ?: break
                if (!entry.isFile || !predicate(entry)) continue
                if (totalBytes >= maxTotalBytes) break
                val out = java.io.ByteArrayOutputStream()
                var entryBytes = 0L
                var exceeded = false
                while (true) {
                    val read = archive.read(buffer)
                    if (read <= 0) break
                    entryBytes += read
                    if (entryBytes > maxEntryBytes || totalBytes + entryBytes > maxTotalBytes) {
                        exceeded = true
                        break
                    }
                    out.write(buffer, 0, read)
                }
                if (!exceeded) {
                    entries[entry.name] = out.toByteArray()
                    totalBytes += entryBytes
                }
            }
        }
        return entries
    }

    override fun close() {
        Os.munmap(address, size)
    }

    companion object {
        const val DEFAULT_MAX_TOTAL_BYTES = 96L * 1024 * 1024
        const val DEFAULT_MAX_ENTRY_BYTES = 24L * 1024 * 1024
        const val DEFAULT_PRELOAD_TEXT_BYTES = 24L * 1024 * 1024
        const val DEFAULT_PRELOAD_SINGLE_BYTES = 4L * 1024 * 1024
    }
}
