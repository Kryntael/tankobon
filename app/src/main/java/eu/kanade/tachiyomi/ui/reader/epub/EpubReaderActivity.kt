package eu.kanade.tachiyomi.ui.reader.epub

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FormatAlignJustify
import androidx.compose.material.icons.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import eu.kanade.domain.chapter.model.toDbVolume
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PageCurlView
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.core.archive.EpubBookMetadata
import mihon.core.archive.EpubChapter
import mihon.core.archive.EpubParser
import mihon.core.archive.EpubReader
import mihon.core.archive.epubReader
import org.jsoup.Jsoup
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetVolume
import tachiyomi.domain.chapter.interactor.UpdateVolume
import tachiyomi.domain.chapter.model.VolumeUpdate
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Offline Google Play Books-style reflowable EPUB reader (pre-alpha).
 *
 * Serves chapter XHTML and embedded assets strictly from the local EPUB archive through a
 * virtual origin (`https://epub.tankobon.local/`) with all external network requests blocked.
 */
class EpubReaderActivity : BaseActivity() {

    companion object {
        private const val EXTRA_MANGA_ID = "manga_id"
        private const val EXTRA_VOLUME_ID = "volume_id"

        fun newIntent(context: Context, mangaId: Long, volumeId: Long): Intent {
            return Intent(context, EpubReaderActivity::class.java).apply {
                putExtra(EXTRA_MANGA_ID, mangaId)
                putExtra(EXTRA_VOLUME_ID, volumeId)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }

    private val readerPreferences: ReaderPreferences = Injekt.get()
    private val getManga: GetManga = Injekt.get()
    private val getVolume: GetVolume = Injekt.get()
    private val updateVolume: UpdateVolume = Injekt.get()
    private val sourceManager: SourceManager = Injekt.get()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val windowInsetsController by lazy { WindowInsetsControllerCompat(window, window.decorView) }

    private var epubReader: EpubReader? = null
    private var webViewRef: WebView? = null
    private var curlDriver: EpubPageCurlDriver? = null
    private var persistJob: Job? = null
    private val chapterHtmlCache = object : LinkedHashMap<String, String>(6, 0.75f, true) {}
    private var mangaId: Long = -1L
    private var volumeId: Long = -1L

    private var isLoading by mutableStateOf(true)
    private var errorMessage by mutableStateOf<String?>(null)
    private var bookTitle by mutableStateOf("")
    private var bookAuthor by mutableStateOf("")
    private var spineChapters by mutableStateOf<List<EpubChapter>>(emptyList())
    private var tocChapters by mutableStateOf<List<EpubChapter>>(emptyList())
    private var currentChapterIndex by mutableIntStateOf(0)
    private var currentPageIndex by mutableIntStateOf(0)
    private var currentTotalPages by mutableIntStateOf(1)
    private var currentRatio by mutableFloatStateOf(0f)
    private var currentSnippet by mutableStateOf("")
    private var menuVisible by mutableStateOf(true)
    private var activeSheet by mutableStateOf(ActiveSheet.NONE)

    private var theme by mutableStateOf(EpubTheme.fromId(readerPreferences.epubTheme.get()))
    private var fontFamily by mutableStateOf(EpubFontFamily.fromKey(readerPreferences.epubFontFamily.get()))
    private var fontSizeSp by mutableIntStateOf(readerPreferences.epubFontSizeSp.get().coerceIn(13, 26))
    private var lineHeight by mutableFloatStateOf(readerPreferences.epubLineHeight.get().coerceIn(1.3f, 2.1f))
    private var marginDp by mutableIntStateOf(readerPreferences.epubMarginDp.get().coerceIn(16, 48))
    private var textAlign by mutableStateOf(readerPreferences.epubTextAlign.get())
    private var pageMode by mutableStateOf(readerPreferences.epubPageMode.get())
    private var pageAnim by mutableStateOf(readerPreferences.epubPageAnim.get())
    private var tapNavMode by mutableStateOf(readerPreferences.epubTapNavMode.get())
    private var warmth by mutableFloatStateOf(readerPreferences.epubWarmth.get().coerceIn(0f, 1f))
    private var brightness by mutableFloatStateOf(readerPreferences.epubBrightness.get().coerceIn(0f, 1f))

    @Volatile
    private var renderedChapterBytes: ByteArray? = null

    @Volatile
    private var renderedChapterToken: Long = 0L
    private var renderCounter: Long = 0L
    private var pendingChapterUrl: String? = null

    private var bookmarks by mutableStateOf<List<EpubBookmark>>(emptyList())
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf<List<EpubSearchResult>>(emptyList())
    private var isSearching by mutableStateOf(false)
    private var searchJob: Job? = null

    private var topInsetDp: Int = 24
    private var bottomInsetDp: Int = 24

    private enum class ActiveSheet {
        NONE,
        DISPLAY,
        CONTENTS,
        SEARCH,
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        registerSecureActivity(this)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        super.onCreate(savedInstanceState)

        mangaId = intent.getLongExtra(EXTRA_MANGA_ID, -1L)
        volumeId = intent.getLongExtra(EXTRA_VOLUME_ID, -1L)
        if (mangaId == -1L || volumeId == -1L) {
            finish()
            return
        }

        applyBrightness(brightness)
        applySystemBars()
        if (readerPreferences.epubKeepScreenOn.get() || readerPreferences.keepScreenOn.get()) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        bookmarks = loadBookmarks(volumeId)

        setComposeContent {
            val statusBarPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val navBarPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val computedTop = statusBarPad.value.roundToInt()
            val computedBottom = navBarPad.value.roundToInt()
            LaunchedEffect(computedTop, computedBottom) {
                if (computedTop != topInsetDp || computedBottom != bottomInsetDp) {
                    topInsetDp = computedTop
                    bottomInsetDp = computedBottom
                    webViewRef?.evaluateJavascript(
                        "window.__tbUpdateInsets && window.__tbUpdateInsets($topInsetDp, $bottomInsetDp);",
                        null,
                    )
                }
            }

            BackHandler(enabled = activeSheet != ActiveSheet.NONE) {
                activeSheet = ActiveSheet.NONE
            }

            EpubReaderScreen()
        }

        loadBook()
    }

    override fun onPause() {
        super.onPause()
        persistProgress()
    }

    override fun onDestroy() {
        searchJob?.cancel()
        persistJob?.cancel()
        persistProgress()
        pendingChapterUrl = null
        renderedChapterBytes = null
        chapterHtmlCache.clear()
        curlDriver?.release()
        curlDriver = null
        webViewRef?.apply {
            stopLoading()
            removeJavascriptInterface("TankobonEpub")
            destroy()
        }
        webViewRef = null
        epubReader?.close()
        epubReader = null
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val useVolumeKeys = readerPreferences.epubVolumeKeys.get() || readerPreferences.readWithVolumeKeys.get()
        if (useVolumeKeys && activeSheet == ActiveSheet.NONE) {
            val inverted = readerPreferences.readWithVolumeKeysInverted.get()
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (inverted) turnNextPage() else turnPrevPage()
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (inverted) turnPrevPage() else turnNextPage()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun loadBook() {
        lifecycleScope.launch {
            isLoading = true
            errorMessage = null
            try {
                val loaded = withContext(Dispatchers.IO) {
                    val manga = getManga.await(mangaId) ?: error("Book not found")
                    val volume = getVolume.await(volumeId) ?: error("Volume not found")
                    val source = sourceManager.get(manga.source)
                    if (source !is LocalSource) error("Only local EPUB files are supported")
                    val format = source.getFormat(volume.toDbVolume())
                    if (format !is Format.Epub) error("Selected file is not an EPUB archive")

                    val reader = format.file.epubReader(this@EpubReaderActivity)
                    reader.preloadTextEntries()
                    val metadata: EpubBookMetadata = reader.getBookMetadata()
                    if (metadata.spine.isEmpty()) {
                        reader.close()
                        error("This EPUB contains no readable chapters")
                    }
                    Triple(reader, manga.title, metadata)
                }

                epubReader?.close()
                epubReader = loaded.first
                val fallbackTitle = loaded.second
                val metadata = loaded.third
                bookTitle = metadata.title?.takeIf(String::isNotBlank) ?: fallbackTitle
                bookAuthor = metadata.author.orEmpty()
                spineChapters = metadata.spine
                tocChapters = metadata.toc

                val saved = loadPosition(volumeId)
                val startIdx = saved.chapterIndex.coerceIn(0, metadata.spine.lastIndex)
                isLoading = false
                loadChapter(index = startIdx, initialRatio = saved.ratio)
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Failed to open EPUB" }
                errorMessage = e.message ?: "Unable to open EPUB"
                isLoading = false
            }
        }
    }

    private fun loadChapter(
        index: Int,
        initialRatio: Float = 0f,
        initialFragment: String? = null,
        highlightQuery: String? = null,
        highlightOccurrence: Int = 0,
    ) {
        val reader = epubReader ?: return
        val chapter = spineChapters.getOrNull(index) ?: return
        currentChapterIndex = index
        currentPageIndex = 0
        currentTotalPages = 1
        currentRatio = initialRatio.coerceIn(0f, 1f)
        curlDriver?.cancelActiveImmediately()

        val canUseCache = initialFragment == null && highlightQuery == null && initialRatio == 0f
        val opts = currentRenderOptions()
        val prevTitle = spineChapters.getOrNull(index - 1)?.let { ch ->
            tocChapters.lastOrNull { it.index <= ch.index }?.title ?: ch.title
        }
        val nextTitle = spineChapters.getOrNull(index + 1)?.let { ch ->
            tocChapters.lastOrNull { it.index <= ch.index }?.title ?: ch.title
        }
        val cacheKey = "${index}_${opts.hashCode()}_${topInsetDp}_$bottomInsetDp"

        lifecycleScope.launch {
            val cached = if (canUseCache) synchronized(chapterHtmlCache) { chapterHtmlCache[cacheKey] } else null
            val html = cached ?: withContext(Dispatchers.IO) {
                val raw = reader.readTextEntry(chapter.entryPath)
                    ?: "<html><body><p>Unable to read section: ${chapter.title}</p></body></html>"
                EpubReaderHtmlBuilder.buildChapterHtml(
                    rawXhtml = raw,
                    chapterEntryPath = chapter.entryPath,
                    options = opts,
                    initialRatio = initialRatio,
                    initialFragment = initialFragment,
                    searchQuery = highlightQuery,
                    searchOccurrence = highlightOccurrence,
                    topInsetDp = topInsetDp,
                    bottomInsetDp = bottomInsetDp,
                    prevChapterTitle = prevTitle,
                    nextChapterTitle = nextTitle,
                ).also { built ->
                    if (canUseCache) {
                        synchronized(chapterHtmlCache) {
                            chapterHtmlCache[cacheKey] = built
                            while (chapterHtmlCache.size > 4) {
                                val firstKey = chapterHtmlCache.keys.firstOrNull() ?: break
                                chapterHtmlCache.remove(firstKey)
                            }
                        }
                    }
                }
            }
            val token = ++renderCounter
            renderedChapterBytes = html.toByteArray(StandardCharsets.UTF_8)
            renderedChapterToken = token
            val chapterUrl = EpubReaderHtmlBuilder.buildChapterUrl(chapter.entryPath, token)
            val webView = webViewRef
            if (webView != null) {
                pendingChapterUrl = null
                webView.loadUrl(chapterUrl)
            } else {
                // AndroidView factory may not have run yet right after isLoading flips to false.
                pendingChapterUrl = chapterUrl
            }
            schedulePersistProgress()
            prewarmAdjacentChapters(index, opts)
        }
    }

    private fun currentRenderOptions(): EpubRenderOptions = EpubRenderOptions(
        theme = theme,
        fontFamily = fontFamily,
        fontSizeSp = fontSizeSp,
        lineHeight = lineHeight,
        marginDp = marginDp,
        textAlign = textAlign,
        pageMode = pageMode,
        pageAnim = pageAnim,
        tapNavMode = tapNavMode,
    )

    private fun pushRenderOptions() {
        val bgInt = android.graphics.Color.parseColor(theme.bgHex)
        val jsOpts = currentRenderOptions().toJsObject()
        synchronized(chapterHtmlCache) { chapterHtmlCache.clear() }
        curlDriver?.cancelActiveImmediately()
        curlDriver?.setThemeBackgroundColor(bgInt)
        webViewRef?.setBackgroundColor(bgInt)
        webViewRef?.evaluateJavascript("window.__tbUpdateOptions && window.__tbUpdateOptions($jsOpts);", null)
    }

    private fun prewarmAdjacentChapters(activeIndex: Int, opts: EpubRenderOptions) {
        val reader = epubReader ?: return
        val targets = listOf(activeIndex + 1, activeIndex - 1).filter { it in spineChapters.indices }
        if (targets.isEmpty()) return
        lifecycleScope.launch(Dispatchers.IO) {
            for (idx in targets) {
                val key = "${idx}_${opts.hashCode()}_${topInsetDp}_$bottomInsetDp"
                val exists = synchronized(chapterHtmlCache) { chapterHtmlCache.containsKey(key) }
                if (exists) continue
                val ch = spineChapters.getOrNull(idx) ?: continue
                val raw = reader.readTextEntry(ch.entryPath) ?: continue
                val prevTitle = spineChapters.getOrNull(idx - 1)?.let { c ->
                    tocChapters.lastOrNull { it.index <= c.index }?.title ?: c.title
                }
                val nextTitle = spineChapters.getOrNull(idx + 1)?.let { c ->
                    tocChapters.lastOrNull { it.index <= c.index }?.title ?: c.title
                }
                val built = EpubReaderHtmlBuilder.buildChapterHtml(
                    rawXhtml = raw,
                    chapterEntryPath = ch.entryPath,
                    options = opts,
                    initialRatio = 0f,
                    initialFragment = null,
                    searchQuery = null,
                    searchOccurrence = 0,
                    topInsetDp = topInsetDp,
                    bottomInsetDp = bottomInsetDp,
                    prevChapterTitle = prevTitle,
                    nextChapterTitle = nextTitle,
                )
                synchronized(chapterHtmlCache) {
                    chapterHtmlCache[key] = built
                    while (chapterHtmlCache.size > 4) {
                        val firstKey = chapterHtmlCache.keys.firstOrNull() ?: break
                        chapterHtmlCache.remove(firstKey)
                    }
                }
            }
        }
    }

    private fun schedulePersistProgress() {
        persistJob?.cancel()
        persistJob = lifecycleScope.launch {
            delay(600)
            persistProgress()
        }
    }

    private fun applySystemBars() {
        windowInsetsController.isAppearanceLightStatusBars = !theme.isDark
        windowInsetsController.isAppearanceLightNavigationBars = !theme.isDark
        if (menuVisible) {
            windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        } else {
            windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun applyBrightness(value: Float) {
        val attrs = window.attributes
        attrs.screenBrightness = if (value <= 0.01f) {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        } else {
            value.coerceIn(0.05f, 1f)
        }
        window.attributes = attrs
    }

    private fun turnNextPage() {
        webViewRef?.evaluateJavascript("window.__tbNextPage && window.__tbNextPage();", null)
    }

    private fun turnPrevPage() {
        webViewRef?.evaluateJavascript("window.__tbPrevPage && window.__tbPrevPage();", null)
    }

    private fun openAsImageReader() {
        persistProgress()
        startActivity(ReaderActivity.newIntent(this, mangaId, volumeId, forceImageMode = true))
        finish()
    }

    private fun overallProgressPercent(): Int {
        if (spineChapters.isEmpty()) return 0
        val value = (currentChapterIndex + currentRatio.coerceIn(0f, 1f)) / spineChapters.size.toFloat()
        return (value * 100f).roundToInt().coerceIn(0, 100)
    }

    private fun loadPosition(id: Long): EpubReadingPosition {
        return runCatching {
            val map = json.decodeFromString<Map<String, EpubReadingPosition>>(readerPreferences.epubPositionsJson.get())
            map[id.toString()] ?: EpubReadingPosition()
        }.getOrDefault(EpubReadingPosition())
    }

    private fun persistProgress() {
        if (volumeId == -1L || spineChapters.isEmpty()) return
        runCatching {
            val currentMap = runCatching {
                json.decodeFromString<Map<String, EpubReadingPosition>>(readerPreferences.epubPositionsJson.get())
            }.getOrDefault(emptyMap()).toMutableMap()
            currentMap[volumeId.toString()] = EpubReadingPosition(
                chapterIndex = currentChapterIndex,
                ratio = currentRatio.coerceIn(0f, 1f),
            )
            readerPreferences.epubPositionsJson.set(json.encodeToString(currentMap))
        }
        val pct = overallProgressPercent()
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                updateVolume.await(
                    VolumeUpdate(
                        id = volumeId,
                        lastPageRead = pct.toLong(),
                        read = pct >= 98,
                    ),
                )
            }
        }
    }

    private fun loadBookmarks(id: Long): List<EpubBookmark> {
        return runCatching {
            val map = json.decodeFromString<Map<String, List<EpubBookmark>>>(readerPreferences.epubBookmarksJson.get())
            map[id.toString()].orEmpty().sortedByDescending { it.createdAt }
        }.getOrDefault(emptyList())
    }

    private fun saveBookmarks(list: List<EpubBookmark>) {
        bookmarks = list.sortedByDescending { it.createdAt }
        runCatching {
            val map = runCatching {
                json.decodeFromString<Map<String, List<EpubBookmark>>>(readerPreferences.epubBookmarksJson.get())
            }.getOrDefault(emptyMap()).toMutableMap()
            map[volumeId.toString()] = bookmarks
            readerPreferences.epubBookmarksJson.set(json.encodeToString(map))
        }
    }

    private fun findMatchingBookmark(): EpubBookmark? {
        return bookmarks.firstOrNull { bm ->
            bm.chapterIndex == currentChapterIndex && kotlin.math.abs(bm.ratio - currentRatio) < 0.04f
        }
    }

    private fun toggleBookmark() {
        val existing = findMatchingBookmark()
        if (existing != null) {
            saveBookmarks(bookmarks.filterNot { it.id == existing.id })
            toast("Bookmark removed")
        } else {
            val chapterTitle = displayChapterTitle()
            val bm = EpubBookmark(
                id = UUID.randomUUID().toString(),
                chapterIndex = currentChapterIndex,
                chapterTitle = chapterTitle,
                ratio = currentRatio.coerceIn(0f, 1f),
                snippet = currentSnippet.ifBlank { chapterTitle },
                createdAt = System.currentTimeMillis(),
            )
            saveBookmarks(bookmarks + bm)
            toast("Bookmark added")
        }
    }

    private fun displayChapterTitle(): String {
        val spine = spineChapters.getOrNull(currentChapterIndex) ?: return bookTitle
        return tocChapters.lastOrNull { it.index <= currentChapterIndex }?.title ?: spine.title
    }

    private fun runSearch(query: String) {
        searchQuery = query
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            searchResults = emptyList()
            isSearching = false
            return
        }
        val reader = epubReader ?: return
        val chapters = spineChapters
        searchJob = lifecycleScope.launch {
            isSearching = true
            delay(220)
            val hits = withContext(Dispatchers.IO) {
                val results = mutableListOf<EpubSearchResult>()
                val needle = trimmed.lowercase()
                for (chapter in chapters) {
                    val raw = reader.readTextEntry(chapter.entryPath) ?: continue
                    val bodyText = Jsoup.parse(raw).apply {
                        select("script, style").remove()
                    }.body()?.text().orEmpty().replace(Regex("\\s+"), " ").trim()
                    val lower = bodyText.lowercase()
                    var fromIndex = 0
                    var occ = 0
                    while (results.size < 120) {
                        val found = lower.indexOf(needle, fromIndex)
                        if (found < 0) break
                        val start = (found - 38).coerceAtLeast(0)
                        val end = (found + needle.length + 52).coerceAtMost(bodyText.length)
                        val prefix = if (start > 0) "…" else ""
                        val suffix = if (end < bodyText.length) "…" else ""
                        val snippet = "$prefix${bodyText.substring(start, end)}$suffix"
                        val title = tocChapters.lastOrNull { it.index <= chapter.index }?.title ?: chapter.title
                        results.add(
                            EpubSearchResult(
                                chapterIndex = chapter.index,
                                chapterTitle = title,
                                occurrenceInChapter = occ,
                                snippet = snippet,
                                query = trimmed,
                            ),
                        )
                        occ++
                        fromIndex = found + needle.length.coerceAtLeast(1)
                    }
                }
                results
            }
            searchResults = hits
            isSearching = false
        }
    }

    private fun interceptRequest(request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url ?: return emptyForbidden()
        if (EpubReaderHtmlBuilder.shouldBlockRequest(uri.scheme, uri.host)) {
            // Strict offline privacy: block all remote/external network fetches.
            return emptyForbidden()
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme == "data" || scheme == "about" || scheme == "blob") {
            // Let WebView handle inline data URIs, blobs, and about:blank natively.
            return null
        }
        val renderToken = uri.getQueryParameter(EpubReaderHtmlBuilder.RENDER_QUERY_PARAM)?.toLongOrNull()
        if (renderToken != null && renderToken == renderedChapterToken) {
            val htmlBytes = renderedChapterBytes ?: return emptyNotFound()
            return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(htmlBytes))
        }
        val rawPath = uri.encodedPath?.trimStart('/').orEmpty()
        val decoded = EpubParser.decodeHref(rawPath)
        val reader = epubReader ?: return emptyNotFound()
        val resolved = reader.resolveEntryName(decoded) ?: return emptyNotFound()
        val bytes = reader.readEntryBytes(resolved) ?: return emptyNotFound()
        val mime = EpubReaderHtmlBuilder.mimeTypeFor(resolved)
        val encoding = if (EpubReaderHtmlBuilder.isTextMime(mime)) "UTF-8" else null
        return WebResourceResponse(mime, encoding, ByteArrayInputStream(bytes))
    }

    private fun handleInternalNavigation(uri: Uri): Boolean {
        if (!uri.host.equals(EpubReaderHtmlBuilder.VIRTUAL_HOST, ignoreCase = true)) {
            return true // Block external navigation
        }
        val rawPath = EpubParser.decodeHref(uri.encodedPath?.trimStart('/').orEmpty())
        val fragment = uri.fragment?.takeIf(String::isNotBlank)
        val resolved = epubReader?.resolveEntryName(rawPath) ?: return true
        val matchIdx = spineChapters.indexOfFirst { it.entryPath == resolved }
        if (matchIdx >= 0) {
            loadChapter(matchIdx, initialRatio = 0f, initialFragment = fragment)
        }
        return true
    }

    private fun emptyForbidden(): WebResourceResponse =
        WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun emptyNotFound(): WebResourceResponse =
        WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private inner class JsBridge {
        @JavascriptInterface
        fun onPageState(page: Int, total: Int, ratio: Float, snippet: String?) {
            runOnUiThread {
                currentPageIndex = page.coerceAtLeast(0)
                currentTotalPages = total.coerceAtLeast(1)
                currentRatio = ratio.coerceIn(0f, 1f)
                if (!snippet.isNullOrBlank()) {
                    currentSnippet = snippet
                }
                schedulePersistProgress()
            }
        }

        @JavascriptInterface
        fun onRequestCurlTurn(forward: Boolean) {
            runOnUiThread {
                val driver = curlDriver ?: return@runOnUiThread
                if (driver.isActive) return@runOnUiThread
                val originIdx = currentPageIndex
                val targetIdx = if (forward) {
                    (originIdx + 1).coerceAtMost(currentTotalPages - 1)
                } else {
                    (originIdx - 1).coerceAtLeast(0)
                }
                if (targetIdx == originIdx) {
                    if (forward && currentChapterIndex + 1 < spineChapters.size) {
                        loadChapter(currentChapterIndex + 1, initialRatio = 0f)
                    } else if (!forward && currentChapterIndex > 0) {
                        loadChapter(currentChapterIndex - 1, initialRatio = 1f)
                    }
                    return@runOnUiThread
                }
                val bgInt = android.graphics.Color.parseColor(theme.bgHex)
                val started = driver.startTapTurn(
                    forward = forward,
                    bgColor = bgInt,
                    requestUnderPage = { token ->
                        webViewRef?.evaluateJavascript(
                            "window.__tbPrepareCurlPage && window.__tbPrepareCurlPage($targetIdx, $token);",
                            null,
                        )
                    },
                    onComplete = { committed ->
                        if (!committed) {
                            webViewRef?.evaluateJavascript(
                                "window.__tbSetPageImmediate && window.__tbSetPageImmediate($originIdx);",
                                null,
                            )
                        }
                    },
                )
                if (!started) {
                    webViewRef?.evaluateJavascript(
                        "window.__tbSetPageImmediate && window.__tbSetPageImmediate($targetIdx);",
                        null,
                    )
                }
            }
        }

        @JavascriptInterface
        fun onCurlUnderReady(token: Long) {
            runOnUiThread {
                curlDriver?.onUnderPageReady(token)
            }
        }

        @JavascriptInterface
        fun onToggleMenu() {
            runOnUiThread {
                menuVisible = !menuVisible
                applySystemBars()
            }
        }

        @JavascriptInterface
        fun onRequestNextChapter() {
            runOnUiThread {
                if (currentChapterIndex + 1 < spineChapters.size) {
                    loadChapter(currentChapterIndex + 1, initialRatio = 0f)
                } else {
                    toast("End of book")
                }
            }
        }

        @JavascriptInterface
        fun onRequestPrevChapter() {
            runOnUiThread {
                if (currentChapterIndex > 0) {
                    loadChapter(currentChapterIndex - 1, initialRatio = 1f)
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Composable
    private fun EpubReaderScreen() {
        val statusBarPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val navBarPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val hasBookmark = findMatchingBookmark() != null
        val pct = overallProgressPercent()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(theme.bgColor),
        ) {
            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = theme.accentColor)
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Opening EPUB…", color = theme.mutedColor, fontSize = 14.sp)
                    }
                }
            } else if (errorMessage != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(errorMessage.orEmpty(), color = theme.fgColor)
                        Spacer(modifier = Modifier.height(16.dp))
                        TextButton(onClick = ::openAsImageReader) {
                            Text("Open as images instead", color = theme.accentColor)
                        }
                        TextButton(onClick = ::finish) {
                            Text("Close", color = theme.mutedColor)
                        }
                    }
                }
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop
                        var dragDownX = 0f
                        var dragDownY = 0f
                        var dragActive = false
                        var dragOriginPage = 0
                        var velocityTracker: VelocityTracker? = null

                        val webView = WebView(ctx).apply {
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            setBackgroundColor(android.graphics.Color.parseColor(theme.bgHex))
                            overScrollMode = WebView.OVER_SCROLL_NEVER
                            isVerticalScrollBarEnabled = false
                            isHorizontalScrollBarEnabled = false
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = false
                                allowFileAccess = false
                                allowContentAccess = false
                                setGeolocationEnabled(false)
                                setSupportZoom(false)
                                builtInZoomControls = false
                                displayZoomControls = false
                                cacheMode = WebSettings.LOAD_NO_CACHE
                                // Must be false so Chromium dispatches virtual https://epub.tankobon.local/
                                // requests to shouldInterceptRequest; external hosts are blocked there with 403.
                                blockNetworkLoads = false
                                loadsImagesAutomatically = true
                                defaultTextEncodingName = StandardCharsets.UTF_8.name()
                            }
                            addJavascriptInterface(JsBridge(), "TankobonEpub")
                            webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest,
                                ): WebResourceResponse? = interceptRequest(request)

                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest,
                                ): Boolean = handleInternalNavigation(request.url)

                                override fun onReceivedHttpError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    errorResponse: WebResourceResponse?,
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        logcat(LogPriority.WARN) {
                                            "EPUB main-frame HTTP ${errorResponse?.statusCode} for ${request.url}"
                                        }
                                    }
                                }
                            }
                        }

                        val curlView = PageCurlView(ctx).apply {
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            setReaderBackgroundColor(android.graphics.Color.parseColor(theme.bgHex))
                        }

                        val driver = EpubPageCurlDriver(webView, curlView)
                        curlDriver = driver
                        webViewRef = webView

                        object : FrameLayout(ctx) {
                            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                                val curlEnabled = pageMode == "paginated" && pageAnim == "curl" &&
                                    activeSheet == ActiveSheet.NONE && !isLoading && errorMessage == null
                                if (!curlEnabled) return false

                                when (ev.actionMasked) {
                                    MotionEvent.ACTION_DOWN -> {
                                        dragDownX = ev.x
                                        dragDownY = ev.y
                                        dragActive = false
                                        velocityTracker?.recycle()
                                        velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                                    }
                                    MotionEvent.ACTION_MOVE -> {
                                        velocityTracker?.addMovement(ev)
                                        val dx = ev.x - dragDownX
                                        val dy = ev.y - dragDownY
                                        if (!dragActive && !driver.isActive &&
                                            kotlin.math.abs(dx) > touchSlop &&
                                            kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.2f
                                        ) {
                                            val forward = dx < 0f
                                            val origin = currentPageIndex
                                            val target = if (forward) origin + 1 else origin - 1
                                            if (target in 0 until currentTotalPages) {
                                                dragOriginPage = origin
                                                val bgInt = android.graphics.Color.parseColor(theme.bgHex)
                                                val started = driver.beginDrag(
                                                    forward = forward,
                                                    anchorX = dragDownX,
                                                    startX = ev.x,
                                                    startY = ev.y,
                                                    bgColor = bgInt,
                                                    requestUnderPage = { token ->
                                                        webView.evaluateJavascript(
                                                            "window.__tbPrepareCurlPage && " +
                                                                "window.__tbPrepareCurlPage($target, $token);",
                                                            null,
                                                        )
                                                    },
                                                    onComplete = { committed ->
                                                        if (!committed) {
                                                            webView.evaluateJavascript(
                                                                "window.__tbSetPageImmediate && " +
                                                                    "window.__tbSetPageImmediate($dragOriginPage);",
                                                                null,
                                                            )
                                                        }
                                                    },
                                                )
                                                if (started) {
                                                    dragActive = true
                                                    return true
                                                }
                                            }
                                        }
                                    }
                                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                        velocityTracker?.recycle()
                                        velocityTracker = null
                                        dragActive = false
                                    }
                                }
                                return false
                            }

                            @SuppressLint("ClickableViewAccessibility")
                            override fun onTouchEvent(event: MotionEvent): Boolean {
                                if (!dragActive) return super.onTouchEvent(event)
                                velocityTracker?.addMovement(event)
                                when (event.actionMasked) {
                                    MotionEvent.ACTION_MOVE -> {
                                        driver.updateDrag(event.x, event.y)
                                    }
                                    MotionEvent.ACTION_UP -> {
                                        velocityTracker?.computeCurrentVelocity(1000)
                                        val vx = velocityTracker?.xVelocity ?: 0f
                                        driver.finishDrag(vx)
                                        velocityTracker?.recycle()
                                        velocityTracker = null
                                        dragActive = false
                                    }
                                    MotionEvent.ACTION_CANCEL -> {
                                        driver.finishDrag(0f)
                                        velocityTracker?.recycle()
                                        velocityTracker = null
                                        dragActive = false
                                    }
                                }
                                return true
                            }
                        }.apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            addView(webView)
                            addView(curlView)
                            pendingChapterUrl?.let { url ->
                                pendingChapterUrl = null
                                webView.loadUrl(url)
                            }
                        }
                    },
                )
            }

            // Warmth (night-light) tint overlay
            if (warmth > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFFFF9F2E).copy(alpha = warmth * 0.28f)),
                )
            }

            // Subtle idle footer when chrome is hidden
            if (!isLoading && errorMessage == null && !menuVisible) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, bottom = navBarPad + 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = displayChapterTitle(),
                        color = theme.mutedColor.copy(alpha = 0.78f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = if (pageMode == "scroll") {
                            "$pct%"
                        } else {
                            "${currentPageIndex + 1}/$currentTotalPages · $pct%"
                        },
                        color = theme.mutedColor.copy(alpha = 0.78f),
                        fontSize = 11.sp,
                    )
                }
            }

            // Top Google Play Books-style app bar
            AnimatedVisibility(
                visible = menuVisible && !isLoading && errorMessage == null,
                enter = fadeIn() + slideInVertically { -it },
                exit = fadeOut() + slideOutVertically { -it },
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Surface(
                    color = theme.surfaceColor.copy(alpha = 0.96f),
                    shadowElevation = 4.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = statusBarPad + 4.dp, bottom = 6.dp, start = 4.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = ::finish) {
                            Icon(
                                Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = "Back",
                                tint = theme.fgColor,
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = bookTitle,
                                color = theme.fgColor,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = displayChapterTitle(),
                                color = theme.mutedColor,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { activeSheet = ActiveSheet.SEARCH }) {
                            Icon(Icons.Outlined.Search, contentDescription = "Search in book", tint = theme.fgColor)
                        }
                        IconButton(onClick = { activeSheet = ActiveSheet.DISPLAY }) {
                            Icon(
                                Icons.Outlined.TextFields,
                                contentDescription = "Display options",
                                tint = theme.fgColor,
                            )
                        }
                        IconButton(onClick = ::toggleBookmark) {
                            Icon(
                                imageVector = if (hasBookmark) {
                                    Icons.Outlined.Bookmark
                                } else {
                                    Icons.Outlined.BookmarkBorder
                                },
                                contentDescription = "Bookmark",
                                tint = if (hasBookmark) theme.accentColor else theme.fgColor,
                            )
                        }
                        IconButton(onClick = ::openAsImageReader) {
                            Icon(
                                Icons.Outlined.PhotoLibrary,
                                contentDescription = "Read as images",
                                tint = theme.fgColor,
                            )
                        }
                    }
                }
            }

            // Bottom scrubber + quick action bar
            AnimatedVisibility(
                visible = menuVisible && !isLoading && errorMessage == null,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Surface(
                    color = theme.surfaceColor.copy(alpha = 0.96f),
                    shadowElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = navBarPad + 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Section ${currentChapterIndex + 1} of ${spineChapters.size}",
                                color = theme.mutedColor,
                                fontSize = 12.sp,
                            )
                            Text(
                                text = if (pageMode == "scroll") {
                                    "$pct% book"
                                } else {
                                    "Page ${currentPageIndex + 1}/$currentTotalPages · $pct%"
                                },
                                color = theme.fgColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                enabled = currentChapterIndex > 0,
                                onClick = { loadChapter(currentChapterIndex - 1, initialRatio = 0f) },
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                                    contentDescription = "Previous chapter",
                                    tint = if (currentChapterIndex > 0) {
                                        theme.fgColor
                                    } else {
                                        theme.mutedColor.copy(alpha = 0.4f)
                                    },
                                )
                            }
                            Slider(
                                value = currentRatio.coerceIn(0f, 1f),
                                onValueChange = { r ->
                                    currentRatio = r
                                    webViewRef?.evaluateJavascript(
                                        "window.__tbGoToRatio && window.__tbGoToRatio($r);",
                                        null,
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(
                                    thumbColor = theme.accentColor,
                                    activeTrackColor = theme.accentColor,
                                    inactiveTrackColor = theme.mutedColor.copy(alpha = 0.25f),
                                ),
                            )
                            IconButton(
                                enabled = currentChapterIndex + 1 < spineChapters.size,
                                onClick = { loadChapter(currentChapterIndex + 1, initialRatio = 0f) },
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                    contentDescription = "Next chapter",
                                    tint = if (currentChapterIndex + 1 < spineChapters.size) {
                                        theme.fgColor
                                    } else {
                                        theme.mutedColor.copy(alpha = 0.4f)
                                    },
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            TextButton(onClick = { activeSheet = ActiveSheet.CONTENTS }) {
                                Icon(
                                    Icons.Outlined.FormatListBulleted,
                                    contentDescription = null,
                                    tint = theme.fgColor,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Contents", color = theme.fgColor, fontSize = 13.sp)
                            }
                            TextButton(onClick = { activeSheet = ActiveSheet.SEARCH }) {
                                Icon(
                                    Icons.Outlined.Search,
                                    contentDescription = null,
                                    tint = theme.fgColor,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Search", color = theme.fgColor, fontSize = 13.sp)
                            }
                            TextButton(onClick = { activeSheet = ActiveSheet.DISPLAY }) {
                                Icon(
                                    Icons.Outlined.TextFields,
                                    contentDescription = null,
                                    tint = theme.fgColor,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Display", color = theme.fgColor, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }

        when (activeSheet) {
            ActiveSheet.DISPLAY -> DisplayOptionsSheet(onDismiss = { activeSheet = ActiveSheet.NONE })
            ActiveSheet.CONTENTS -> ContentsAndBookmarksSheet(onDismiss = { activeSheet = ActiveSheet.NONE })
            ActiveSheet.SEARCH -> SearchSheet(onDismiss = { activeSheet = ActiveSheet.NONE })
            ActiveSheet.NONE -> Unit
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun DisplayOptionsSheet(onDismiss: () -> Unit) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = theme.surfaceColor,
            contentColor = theme.fgColor,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Display options", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = theme.fgColor)

                // Theme swatches
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    EpubTheme.entries.forEach { option ->
                        val selected = option == theme
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clickable {
                                theme = option
                                readerPreferences.epubTheme.set(option.id)
                                applySystemBars()
                                pushRenderOptions()
                            },
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(option.bgColor)
                                    .border(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) {
                                            option.accentColor
                                        } else {
                                            theme.mutedColor.copy(alpha = 0.45f)
                                        },
                                        shape = CircleShape,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        Icons.Outlined.Check,
                                        contentDescription = null,
                                        tint = option.accentColor,
                                        modifier = Modifier.size(18.dp),
                                    )
                                } else {
                                    Text("Aa", color = option.fgColor, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                option.label,
                                fontSize = 11.sp,
                                color = if (selected) theme.fgColor else theme.mutedColor,
                            )
                        }
                    }
                }

                // Font family
                Text("Font", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = theme.mutedColor)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EpubFontFamily.entries.forEach { family ->
                        FilterChip(
                            selected = fontFamily == family,
                            onClick = {
                                fontFamily = family
                                readerPreferences.epubFontFamily.set(family.key)
                                pushRenderOptions()
                            },
                            label = { Text(family.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = theme.accentColor.copy(alpha = 0.2f),
                                selectedLabelColor = theme.fgColor,
                                labelColor = theme.mutedColor,
                            ),
                        )
                    }
                }

                // Page turn mode
                Text("Page turn", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = theme.mutedColor)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val modes = listOf(
                        Triple("paginated", "curl", "Curl"),
                        Triple("paginated", "slide", "Slide"),
                        Triple("scroll", "none", "Scroll"),
                    )
                    modes.forEach { (mode, anim, label) ->
                        val selected = pageMode == mode && (mode == "scroll" || pageAnim == anim)
                        FilterChip(
                            selected = selected,
                            onClick = {
                                pageMode = mode
                                pageAnim = anim
                                readerPreferences.epubPageMode.set(mode)
                                readerPreferences.epubPageAnim.set(anim)
                                pushRenderOptions()
                            },
                            label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = theme.accentColor.copy(alpha = 0.2f),
                                selectedLabelColor = theme.fgColor,
                                labelColor = theme.mutedColor,
                            ),
                        )
                    }
                }

                // Text size
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Size", fontSize = 13.sp, color = theme.mutedColor, modifier = Modifier.width(64.dp))
                    TextButton(onClick = {
                        fontSizeSp = (fontSizeSp - 1).coerceAtLeast(13)
                        readerPreferences.epubFontSizeSp.set(fontSizeSp)
                        pushRenderOptions()
                    }) { Text("A−", color = theme.fgColor, fontSize = 15.sp) }
                    Text(
                        "${fontSizeSp}sp",
                        color = theme.fgColor,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        fontSizeSp = (fontSizeSp + 1).coerceAtMost(26)
                        readerPreferences.epubFontSizeSp.set(fontSizeSp)
                        pushRenderOptions()
                    }) { Text("A+", color = theme.fgColor, fontSize = 17.sp) }
                }

                // Line spacing
                LabeledSlider(
                    label = "Spacing",
                    valueText = String.format("%.2f", lineHeight),
                    value = lineHeight,
                    range = 1.3f..2.1f,
                    onChange = {
                        lineHeight = it
                        readerPreferences.epubLineHeight.set(it)
                        pushRenderOptions()
                    },
                )

                // Margins
                LabeledSlider(
                    label = "Margins",
                    valueText = "${marginDp}dp",
                    value = marginDp.toFloat(),
                    range = 16f..48f,
                    onChange = {
                        marginDp = it.roundToInt()
                        readerPreferences.epubMarginDp.set(marginDp)
                        pushRenderOptions()
                    },
                )

                // Alignment
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Align", fontSize = 13.sp, color = theme.mutedColor, modifier = Modifier.width(64.dp))
                    FilterChip(
                        selected = textAlign == "justify",
                        onClick = {
                            textAlign = "justify"
                            readerPreferences.epubTextAlign.set("justify")
                            pushRenderOptions()
                        },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.FormatAlignJustify,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text("Justify") },
                    )
                    FilterChip(
                        selected = textAlign == "left",
                        onClick = {
                            textAlign = "left"
                            readerPreferences.epubTextAlign.set("left")
                            pushRenderOptions()
                        },
                        leadingIcon = {
                            Icon(
                                Icons.AutoMirrored.Outlined.FormatAlignLeft,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        label = { Text("Left") },
                    )
                }

                HorizontalDivider(color = theme.mutedColor.copy(alpha = 0.2f))

                // Brightness
                LabeledSlider(
                    label = "Bright",
                    valueText = if (brightness <= 0.01f) "Auto" else "${(brightness * 100).roundToInt()}%",
                    value = brightness,
                    range = 0f..1f,
                    onChange = {
                        brightness = it
                        readerPreferences.epubBrightness.set(it)
                        applyBrightness(it)
                    },
                )

                // Warmth
                LabeledSlider(
                    label = "Warmth",
                    valueText = "${(warmth * 100).roundToInt()}%",
                    value = warmth,
                    range = 0f..1f,
                    onChange = {
                        warmth = it
                        readerPreferences.epubWarmth.set(it)
                    },
                )
            }
        }
    }

    @Composable
    private fun LabeledSlider(
        label: String,
        valueText: String,
        value: Float,
        range: ClosedFloatingPointRange<Float>,
        onChange: (Float) -> Unit,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(label, fontSize = 13.sp, color = theme.mutedColor, modifier = Modifier.width(64.dp))
            Slider(
                value = value.coerceIn(range.start, range.endInclusive),
                onValueChange = onChange,
                valueRange = range,
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = theme.accentColor,
                    activeTrackColor = theme.accentColor,
                    inactiveTrackColor = theme.mutedColor.copy(alpha = 0.25f),
                ),
            )
            Text(
                valueText,
                fontSize = 12.sp,
                color = theme.fgColor,
                modifier = Modifier.width(46.dp),
            )
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ContentsAndBookmarksSheet(onDismiss: () -> Unit) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var tabIndex by remember { mutableIntStateOf(0) }
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = theme.surfaceColor,
            contentColor = theme.fgColor,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 280.dp, max = 560.dp)
                    .padding(bottom = 16.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                    Text(
                        text = bookTitle,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = theme.fgColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (bookAuthor.isNotBlank()) {
                        Text(
                            text = bookAuthor,
                            fontSize = 12.sp,
                            color = theme.mutedColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                TabRow(
                    selectedTabIndex = tabIndex,
                    containerColor = theme.surfaceColor,
                    contentColor = theme.accentColor,
                ) {
                    Tab(
                        selected = tabIndex == 0,
                        onClick = { tabIndex = 0 },
                        text = {
                            Text(
                                "Contents (${tocChapters.size})",
                                color = if (tabIndex == 0) theme.accentColor else theme.mutedColor,
                            )
                        },
                    )
                    Tab(
                        selected = tabIndex == 1,
                        onClick = { tabIndex = 1 },
                        text = {
                            Text(
                                "Bookmarks (${bookmarks.size})",
                                color = if (tabIndex == 1) theme.accentColor else theme.mutedColor,
                            )
                        },
                    )
                }

                if (tabIndex == 0) {
                    LazyColumn(modifier = Modifier.fillMaxWidth()) {
                        items(tocChapters) { entry ->
                            val isCurrent = entry.index == currentChapterIndex
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        loadChapter(entry.index, initialRatio = 0f, initialFragment = entry.fragment)
                                    }
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = entry.title,
                                    color = if (isCurrent) theme.accentColor else theme.fgColor,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    fontSize = 14.sp,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (isCurrent) {
                                    Text("Reading", fontSize = 11.sp, color = theme.accentColor)
                                }
                            }
                            HorizontalDivider(color = theme.mutedColor.copy(alpha = 0.14f))
                        }
                    }
                } else {
                    if (bookmarks.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "No bookmarks yet. Tap the bookmark icon while reading.",
                                color = theme.mutedColor,
                                fontSize = 13.sp,
                            )
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxWidth()) {
                            items(bookmarks, key = { it.id }) { bm ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onDismiss()
                                            loadChapter(bm.chapterIndex, initialRatio = bm.ratio)
                                        }
                                        .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "${bm.chapterTitle} · ${(bm.ratio * 100).roundToInt()}%",
                                            color = theme.accentColor,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            bm.snippet,
                                            color = theme.fgColor,
                                            fontSize = 13.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(onClick = { saveBookmarks(bookmarks.filterNot { it.id == bm.id }) }) {
                                        Icon(
                                            Icons.Outlined.DeleteOutline,
                                            contentDescription = "Delete bookmark",
                                            tint = theme.mutedColor,
                                        )
                                    }
                                }
                                HorizontalDivider(color = theme.mutedColor.copy(alpha = 0.14f))
                            }
                        }
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SearchSheet(onDismiss: () -> Unit) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = theme.surfaceColor,
            contentColor = theme.fgColor,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 280.dp, max = 560.dp)
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 16.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = ::runSearch,
                    placeholder = { Text("Search inside book…", color = theme.mutedColor) },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, tint = theme.mutedColor) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { runSearch("") }) {
                                Icon(Icons.Outlined.Close, contentDescription = "Clear", tint = theme.mutedColor)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = theme.fgColor,
                        unfocusedTextColor = theme.fgColor,
                        focusedBorderColor = theme.accentColor,
                        unfocusedBorderColor = theme.mutedColor.copy(alpha = 0.35f),
                    ),
                )
                Spacer(modifier = Modifier.height(10.dp))
                if (isSearching) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = theme.accentColor,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Searching chapters…", color = theme.mutedColor, fontSize = 13.sp)
                    }
                } else if (searchQuery.trim().length >= 2 && searchResults.isEmpty()) {
                    Text(
                        "No matches found.",
                        color = theme.mutedColor,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(12.dp),
                    )
                } else {
                    if (searchResults.isNotEmpty()) {
                        Text(
                            "${searchResults.size} match(es)",
                            color = theme.mutedColor,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                    LazyColumn(modifier = Modifier.fillMaxWidth()) {
                        items(searchResults) { hit ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        loadChapter(
                                            index = hit.chapterIndex,
                                            initialRatio = 0f,
                                            highlightQuery = hit.query,
                                            highlightOccurrence = hit.occurrenceInChapter,
                                        )
                                    }
                                    .padding(vertical = 10.dp),
                            ) {
                                Text(
                                    hit.chapterTitle,
                                    color = theme.accentColor,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = highlightSnippet(hit.snippet, hit.query, theme.accentColor),
                                    color = theme.fgColor,
                                    fontSize = 13.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            HorizontalDivider(color = theme.mutedColor.copy(alpha = 0.14f))
                        }
                    }
                }
            }
        }
    }

    private fun highlightSnippet(snippet: String, query: String, accent: Color) = buildAnnotatedString {
        val lower = snippet.lowercase()
        val needle = query.lowercase()
        var pos = 0
        while (pos < snippet.length) {
            val idx = lower.indexOf(needle, pos)
            if (idx < 0 || needle.isEmpty()) {
                append(snippet.substring(pos))
                break
            }
            if (idx > pos) append(snippet.substring(pos, idx))
            withStyle(SpanStyle(color = accent, fontWeight = FontWeight.Bold)) {
                append(snippet.substring(idx, idx + query.length))
            }
            pos = idx + query.length
        }
    }
}
