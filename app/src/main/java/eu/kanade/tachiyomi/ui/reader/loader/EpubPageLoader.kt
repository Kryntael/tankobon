package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import mihon.core.archive.EpubReader

/**
 * Loader used to load a chapter from a .epub file.
 */
internal class EpubPageLoader(private val reader: EpubReader) : PageLoader() {

    override var isLocal: Boolean = true

    override suspend fun getPages(): List<ReaderPage> {
        val entryNames = reader.listEntryNames()
        return reader.getImagesFromPages()
            .filter { path -> reader.resolveEntryName(path)?.let { it in entryNames } == true }
            .mapIndexed { i, path ->
                ReaderPage(i).apply {
                    stream = {
                        reader.getInputStream(path)
                            ?: throw java.io.FileNotFoundException("EPUB entry not found: $path")
                    }
                    status = Page.State.Ready
                }
            }
    }

    override suspend fun loadPage(page: ReaderPage) {
        check(!isRecycled)
    }

    override fun recycle() {
        super.recycle()
        reader.close()
    }
}
