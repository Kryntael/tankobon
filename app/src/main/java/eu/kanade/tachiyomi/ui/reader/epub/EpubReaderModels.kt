package eu.kanade.tachiyomi.ui.reader.epub

import androidx.compose.ui.graphics.Color
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.Locale

@Serializable
data class EpubReadingPosition(
    val chapterIndex: Int = 0,
    val ratio: Float = 0f,
)

@Serializable
data class EpubBookmark(
    val id: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    val ratio: Float,
    val snippet: String,
    val createdAt: Long,
)

data class EpubSearchResult(
    val chapterIndex: Int,
    val chapterTitle: String,
    val occurrenceInChapter: Int,
    val snippet: String,
    val query: String,
)

enum class EpubTheme(
    val id: Int,
    val label: String,
    val bgHex: String,
    val fgHex: String,
    val mutedHex: String,
    val surfaceHex: String,
    val accentHex: String,
    val isDark: Boolean,
) {
    DAY(0, "Day", "#FFFFFF", "#1F2024", "#666B75", "#F3F4F6", "#1A73E8", false),
    SEPIA(1, "Sepia", "#F6EEDF", "#2C241B", "#6F6253", "#EDE1CC", "#8D5A2B", false),
    CALM(2, "Calm", "#E9E3D5", "#292622", "#6A645B", "#DED6C5", "#6B5B45", false),
    NIGHT(3, "Night", "#1C1D21", "#DADCE0", "#9AA0A6", "#272930", "#8AB4F8", true),
    OLED(4, "OLED", "#000000", "#C8CCD2", "#7C828D", "#121317", "#8AB4F8", true),
    ;

    val bgColor: Color get() = Color(android.graphics.Color.parseColor(bgHex))
    val fgColor: Color get() = Color(android.graphics.Color.parseColor(fgHex))
    val mutedColor: Color get() = Color(android.graphics.Color.parseColor(mutedHex))
    val surfaceColor: Color get() = Color(android.graphics.Color.parseColor(surfaceHex))
    val accentColor: Color get() = Color(android.graphics.Color.parseColor(accentHex))

    companion object {
        fun fromId(id: Int): EpubTheme = entries.firstOrNull { it.id == id } ?: SEPIA
    }
}

enum class EpubFontFamily(val key: String, val label: String, val cssValue: String) {
    SERIF("serif", "Serif", "\"Noto Serif\", Georgia, Cambria, \"Times New Roman\", serif"),
    SANS("sans", "Sans", "\"Noto Sans\", Roboto, -apple-system, BlinkMacSystemFont, sans-serif"),
    MONO("mono", "Mono", "\"Noto Sans Mono\", ui-monospace, \"Courier New\", monospace"),
    ;

    companion object {
        fun fromKey(key: String): EpubFontFamily = entries.firstOrNull { it.key == key } ?: SERIF
    }
}

data class EpubRenderOptions(
    val theme: EpubTheme,
    val fontFamily: EpubFontFamily,
    val fontSizeSp: Int,
    val lineHeight: Float,
    val marginDp: Int,
    val textAlign: String,
    val pageMode: String,
    val pageAnim: String,
    val tapNavMode: String = "standard",
) {
    fun toJsObject(): String {
        return json.encodeToString(
            JsOptions(
                bg = theme.bgHex,
                fg = theme.fgHex,
                muted = theme.mutedHex,
                accent = theme.accentHex,
                fontFamily = fontFamily.cssValue,
                fontSize = fontSizeSp.coerceIn(13, 28),
                lineHeight = lineHeight.coerceIn(1.25f, 2.2f),
                margin = marginDp.coerceIn(12, 56),
                textAlign = if (textAlign == "left") "left" else "justify",
                pageMode = if (pageMode == "scroll") "scroll" else "paginated",
                pageAnim = when (pageAnim) {
                    "slide" -> "slide"
                    "none" -> "none"
                    else -> "curl"
                },
                tapNavMode = when (tapNavMode) {
                    "right_hand" -> "right_hand"
                    "disabled" -> "disabled"
                    else -> "standard"
                },
            ),
        )
    }

    @Serializable
    private data class JsOptions(
        val bg: String,
        val fg: String,
        val muted: String,
        val accent: String,
        val fontFamily: String,
        val fontSize: Int,
        val lineHeight: Float,
        val margin: Int,
        val textAlign: String,
        val pageMode: String,
        val pageAnim: String,
        val tapNavMode: String,
    )

    companion object {
        private val json = Json { encodeDefaults = true }
    }
}

object EpubReaderHtmlBuilder {
    const val VIRTUAL_HOST = "epub.tankobon.local"
    const val VIRTUAL_ORIGIN = "https://$VIRTUAL_HOST"
    const val RENDER_QUERY_PARAM = "__tb_render"

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Builds the virtual HTTPS URL for a chapter so WebView loads rendered HTML directly from
     * [VIRTUAL_HOST] via `shouldInterceptRequest` instead of using a `data:` URI (which causes
     * `ERR_HTTP_RESPONSE_CODE_FAILURE` when `shouldInterceptRequest` rejects non-virtual hosts).
     */
    fun buildChapterUrl(entryPath: String, renderToken: Long): String {
        val normalized = entryPath.replace('\\', '/').trimStart('/')
        val encodedPath = normalized.split('/').joinToString("/") { segment ->
            java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }
        return "$VIRTUAL_ORIGIN/$encodedPath?$RENDER_QUERY_PARAM=$renderToken"
    }

    /**
     * Returns true when a WebView resource request targets a remote/external origin that should
     * be blocked to keep the reader strictly offline and private. Local/inline schemes such as
     * `data:`, `blob:`, and `about:` are allowed through natively.
     */
    fun shouldBlockRequest(scheme: String?, host: String?): Boolean {
        val lowerScheme = scheme?.lowercase(Locale.ROOT).orEmpty()
        if (lowerScheme == "data" || lowerScheme == "about" || lowerScheme == "blob") {
            return false
        }
        if (lowerScheme == "http" || lowerScheme == "https") {
            return !host.equals(VIRTUAL_HOST, ignoreCase = true)
        }
        return true
    }

    fun mimeTypeFor(entryPath: String): String {
        return when (entryPath.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "xhtml" -> "application/xhtml+xml"
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "avif" -> "image/avif"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "xml", "ncx", "opf" -> "application/xml"
            else -> "application/octet-stream"
        }
    }

    fun isTextMime(mime: String): Boolean {
        return mime.startsWith("text/") ||
            mime == "application/xhtml+xml" ||
            mime == "application/xml" ||
            mime == "image/svg+xml"
    }

    /**
     * Wraps an EPUB chapter's HTML body with safe styling, Google Play Books typography rules,
     * CSS multi-column pagination, smooth curl/slide transitions, search highlight support,
     * and the TankobonEpub JS bridge. Untrusted scripts inside the EPUB are stripped.
     */
    fun buildChapterHtml(
        rawXhtml: String,
        chapterEntryPath: String,
        options: EpubRenderOptions,
        initialRatio: Float,
        initialFragment: String?,
        searchQuery: String?,
        searchOccurrence: Int,
        topInsetDp: Int,
        bottomInsetDp: Int,
        prevChapterTitle: String? = null,
        nextChapterTitle: String? = null,
    ): String {
        val doc: Document = Jsoup.parse(rawXhtml)
        // Strip untrusted scripts and inline event handlers for strict offline privacy/security.
        doc.select("script, iframe, object, embed, form").remove()
        doc.allElements.forEach { el ->
            val attrsToRemove = el.attributes().mapNotNull { attr ->
                if (attr.key.startsWith("on", ignoreCase = true)) attr.key else null
            }
            attrsToRemove.forEach(el::removeAttr)
        }

        // Preserve original <link rel="stylesheet"> references (served through virtual host)
        // while keeping our reader overrides last so user theme/font always win.
        val headStyles = doc.select("head link[rel=stylesheet]").joinToString("\n") { it.outerHtml() }
        val inlineStyles = doc.select("head style").joinToString("\n") { "<style>${it.data()}</style>" }
        val bodyHtml = doc.body().html()
        val entryDir = chapterEntryPath.substringBeforeLast('/', "")
        val baseHref = if (entryDir.isEmpty()) "$VIRTUAL_ORIGIN/" else "$VIRTUAL_ORIGIN/$entryDir/"

        val prevCardHtml = if (!prevChapterTitle.isNullOrBlank()) {
            """
            <button type="button" class="tb-chapter-nav tb-prev-nav" data-nav="prev">
              <span class="tb-nav-kicker">↑ Previous section</span>
              <span class="tb-nav-title">${escapeHtmlText(prevChapterTitle)}</span>
            </button>
            """.trimIndent()
        } else {
            ""
        }
        val nextCardHtml = if (!nextChapterTitle.isNullOrBlank()) {
            """
            <button type="button" class="tb-chapter-nav tb-next-nav" data-nav="next">
              <span class="tb-nav-kicker">Next section →</span>
              <span class="tb-nav-title">${escapeHtmlText(nextChapterTitle)}</span>
            </button>
            """.trimIndent()
        } else {
            ""
        }

        val initPayload = json.encodeToString(
            InitPayload(
                ratio = initialRatio.coerceIn(0f, 1f),
                fragment = initialFragment,
                searchQuery = searchQuery,
                searchOccurrence = searchOccurrence,
                topInset = (topInsetDp + 34).coerceAtLeast(38),
                bottomInset = (bottomInsetDp + 34).coerceAtLeast(38),
            ),
        )
        val optionsJson = options.toJsObject()

        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
              <meta
                http-equiv="Content-Security-Policy"
                content="default-src 'self' https://epub.tankobon.local data: blob: 'unsafe-inline'; connect-src 'none';"
              />
              <base href="${escapeHtmlAttr(baseHref)}" />
              $headStyles
              $inlineStyles
              <style id="tb-base-style">
                :root {
                  --tb-bg: ${options.theme.bgHex};
                  --tb-fg: ${options.theme.fgHex};
                  --tb-muted: ${options.theme.mutedHex};
                  --tb-accent: ${options.theme.accentHex};
                  --tb-font: ${options.fontFamily.cssValue};
                  --tb-size: ${options.fontSizeSp}px;
                  --tb-lh: ${options.lineHeight};
                  --tb-margin: ${options.marginDp}px;
                  --tb-align: ${if (options.textAlign == "left") "left" else "justify"};
                  --tb-top: ${(topInsetDp + 34).coerceAtLeast(38)}px;
                  --tb-bottom: ${(bottomInsetDp + 34).coerceAtLeast(38)}px;
                }
                * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
                html, body {
                  margin: 0 !important;
                  padding: 0 !important;
                  width: 100%;
                  background: var(--tb-bg) !important;
                  color: var(--tb-fg) !important;
                  font-family: var(--tb-font) !important;
                  font-size: var(--tb-size) !important;
                  line-height: var(--tb-lh) !important;
                  text-rendering: optimizeLegibility;
                  -webkit-font-smoothing: antialiased;
                }
                body.tb-paginated {
                  height: 100vh;
                  overflow: hidden;
                  overscroll-behavior: none;
                }
                body.tb-scroll {
                  height: auto;
                  overflow-x: hidden;
                  overflow-y: auto;
                }
                #tb-viewport {
                  position: relative;
                  width: 100vw;
                  background: var(--tb-bg);
                  perspective: 1600px;
                }
                body.tb-paginated #tb-viewport {
                  height: 100vh;
                  overflow: hidden;
                  padding-top: var(--tb-top);
                  padding-bottom: var(--tb-bottom);
                }
                body.tb-scroll #tb-viewport {
                  min-height: 100vh;
                  padding: var(--tb-top) var(--tb-margin) var(--tb-bottom) var(--tb-margin);
                }
                #tb-content {
                  color: var(--tb-fg) !important;
                  background: transparent !important;
                  font-family: var(--tb-font) !important;
                  font-size: var(--tb-size) !important;
                  line-height: var(--tb-lh) !important;
                  text-align: var(--tb-align);
                  word-wrap: break-word;
                  overflow-wrap: break-word;
                  transform-origin: left center;
                  will-change: transform, opacity;
                }
                body.tb-paginated #tb-content {
                  height: calc(100vh - var(--tb-top) - var(--tb-bottom));
                  padding-left: var(--tb-margin);
                  padding-right: var(--tb-margin);
                  column-fill: auto;
                }
                #tb-content p, #tb-content div, #tb-content span, #tb-content li,
                #tb-content blockquote, #tb-content dd, #tb-content dt {
                  color: inherit !important;
                  background: transparent !important;
                  font-family: inherit !important;
                  font-size: inherit;
                  line-height: inherit !important;
                }
                #tb-content p {
                  margin: 0 0 0.85em 0;
                  orphans: 2;
                  widows: 2;
                }
                #tb-content h1, #tb-content h2, #tb-content h3, #tb-content h4 {
                  color: var(--tb-fg) !important;
                  font-family: var(--tb-font) !important;
                  line-height: 1.25 !important;
                  break-after: avoid;
                  page-break-after: avoid;
                  margin: 0.7em 0 0.6em 0;
                }
                #tb-content h1 { font-size: 1.55em; }
                #tb-content h2 { font-size: 1.3em; }
                #tb-content h3 { font-size: 1.15em; }
                #tb-content a { color: var(--tb-accent) !important; text-decoration: none; }
                #tb-content blockquote {
                  border-left: 3px solid var(--tb-accent);
                  padding-left: 0.9em;
                  margin: 0.9em 0;
                  color: var(--tb-muted) !important;
                  font-style: italic;
                }
                #tb-content img, #tb-content svg, #tb-content figure {
                  max-width: 100% !important;
                  height: auto !important;
                  display: block;
                  margin: 0.8em auto;
                  break-inside: avoid;
                  page-break-inside: avoid;
                  object-fit: contain;
                }
                body.tb-paginated #tb-content img,
                body.tb-paginated #tb-content svg {
                  max-height: calc(100vh - var(--tb-top) - var(--tb-bottom) - 18px) !important;
                }
                #tb-curl-shade {
                  pointer-events: none;
                  position: fixed;
                  top: 0;
                  bottom: 0;
                  right: 0;
                  width: 100vw;
                  opacity: 0;
                  z-index: 20;
                  background: linear-gradient(
                    90deg,
                    rgba(0,0,0,0) 0%,
                    rgba(0,0,0,0.08) 42%,
                    rgba(0,0,0,0.22) 50%,
                    rgba(255,255,255,0.12) 54%,
                    rgba(0,0,0,0) 72%
                  );
                }
                mark.tb-search-hit {
                  background: rgba(255, 213, 79, 0.55);
                  color: #111111 !important;
                  border-radius: 3px;
                  padding: 0 2px;
                }
                mark.tb-search-hit.tb-search-active {
                  background: #FFB300;
                  color: #111111 !important;
                  box-shadow: 0 0 0 2px rgba(255, 179, 0, 0.35);
                }
                .tb-chapter-nav {
                  display: none;
                  width: 100%;
                  text-align: left;
                  padding: 14px 16px;
                  margin: 18px 0;
                  border-radius: 14px;
                  border: 1px solid rgba(128, 128, 128, 0.22);
                  background: rgba(128, 128, 128, 0.08);
                  color: var(--tb-fg) !important;
                  font-family: -apple-system, BlinkMacSystemFont, Roboto, sans-serif !important;
                  cursor: pointer;
                }
                .tb-chapter-nav:active {
                  opacity: 0.72;
                }
                .tb-nav-kicker {
                  display: block;
                  font-size: 11px;
                  letter-spacing: 0.04em;
                  text-transform: uppercase;
                  color: var(--tb-accent);
                  margin-bottom: 3px;
                  font-weight: 600;
                }
                .tb-nav-title {
                  display: block;
                  font-size: 15px;
                  font-weight: 600;
                  color: var(--tb-fg);
                }
                #tb-content pre, #tb-content code, #tb-content table {
                  max-width: 100% !important;
                  overflow-wrap: anywhere;
                  word-break: break-word;
                }
                #tb-scroll-progress {
                  pointer-events: none;
                  position: fixed;
                  top: 0;
                  left: 0;
                  height: 2.5px;
                  width: 0%;
                  background: var(--tb-accent);
                  opacity: 0;
                  z-index: 30;
                  transition: opacity 200ms ease;
                }
                body.tb-scroll #tb-scroll-progress {
                  opacity: 0.72;
                }
                body.tb-scroll .tb-chapter-nav {
                  display: block;
                }
                body.tb-scroll {
                  -webkit-overflow-scrolling: touch;
                }
              </style>
            </head>
            <body>
              <div id="tb-scroll-progress"></div>
              <div id="tb-viewport">
                $prevCardHtml
                <div id="tb-content">$bodyHtml</div>
                $nextCardHtml
              </div>
              <div id="tb-curl-shade"></div>
              <script>
                (function() {
                  var opts = $optionsJson;
                  var init = $initPayload;
                  var content = document.getElementById('tb-content');
                  var viewport = document.getElementById('tb-viewport');
                  var shade = document.getElementById('tb-curl-shade');
                  var progressBar = document.getElementById('tb-scroll-progress');
                  var pageIndex = 0;
                  var totalPages = 1;
                  var touchStartX = 0;
                  var touchStartY = 0;
                  var touchStartTime = 0;
                  var lastMoveX = 0;
                  var lastMoveTime = 0;
                  var dragging = false;
                  var dragDeltaX = 0;
                  var dragVelocityX = 0;
                  var animating = false;
                  var lastReportedRatio = -1;

                  function bridge() {
                    return window.TankobonEpub;
                  }

                  function getStride() {
                    var cw = document.documentElement ? document.documentElement.clientWidth : 0;
                    return Math.max(1, Math.floor(cw || window.innerWidth));
                  }

                  function updateScrollBar(ratio) {
                    if (progressBar) {
                      progressBar.style.width = (Math.min(1, Math.max(0, ratio)) * 100).toFixed(2) + '%';
                    }
                  }

                  function reportState() {
                    var b = bridge();
                    if (!b) return;
                    if (opts.pageMode === 'scroll') {
                      var maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
                      var ratio = maxScroll > 0 ? Math.min(1, Math.max(0, window.scrollY / maxScroll)) : 0;
                      lastReportedRatio = ratio;
                      updateScrollBar(ratio);
                      var estPages = Math.max(1, Math.ceil(document.documentElement.scrollHeight / Math.max(1, window.innerHeight)));
                      var estPage = Math.min(estPages - 1, Math.round(ratio * (estPages - 1)));
                      b.onPageState(estPage, estPages, ratio, snippetAtViewport());
                    } else {
                      var ratio = totalPages > 1 ? pageIndex / (totalPages - 1) : 0;
                      lastReportedRatio = ratio;
                      b.onPageState(pageIndex, totalPages, ratio, snippetAtViewport());
                    }
                  }

                  function snippetAtViewport() {
                    try {
                      var stride = getStride();
                      var x = Math.min(stride - 20, Math.max(20, opts.margin + 12));
                      var y = Math.min(window.innerHeight - 20, Math.max(20, init.topInset + 24));
                      var range = null;
                      if (document.caretRangeFromPoint) {
                        range = document.caretRangeFromPoint(x, y);
                      }
                      if (range && range.startContainer && range.startContainer.textContent) {
                        var txt = range.startContainer.textContent.replace(/\s+/g, ' ').trim();
                        if (txt.length > 0) return txt.slice(0, 96);
                      }
                      var fallback = (content.innerText || '').replace(/\s+/g, ' ').trim();
                      return fallback.slice(0, 96);
                    } catch (e) {
                      return '';
                    }
                  }

                  function applyVars() {
                    var root = document.documentElement.style;
                    root.setProperty('--tb-bg', opts.bg);
                    root.setProperty('--tb-fg', opts.fg);
                    root.setProperty('--tb-muted', opts.muted);
                    root.setProperty('--tb-accent', opts.accent);
                    root.setProperty('--tb-font', opts.fontFamily);
                    root.setProperty('--tb-size', opts.fontSize + 'px');
                    root.setProperty('--tb-lh', String(opts.lineHeight));
                    root.setProperty('--tb-margin', opts.margin + 'px');
                    root.setProperty('--tb-align', opts.textAlign);
                    root.setProperty('--tb-top', init.topInset + 'px');
                    root.setProperty('--tb-bottom', init.bottomInset + 'px');

                    if (opts.pageMode === 'scroll') {
                      document.body.className = 'tb-scroll';
                      viewport.style.width = '100%';
                      content.style.width = '';
                      content.style.columnWidth = '';
                      content.style.webkitColumnWidth = '';
                      content.style.columnGap = '';
                      content.style.webkitColumnGap = '';
                      content.style.height = '';
                      content.style.transform = '';
                      content.style.transition = '';
                      content.style.opacity = '1';
                    } else {
                      document.body.className = 'tb-paginated';
                      var stride = getStride();
                      var colW = Math.max(120, stride - opts.margin * 2);
                      viewport.style.width = stride + 'px';
                      content.style.width = stride + 'px';
                      content.style.columnWidth = colW + 'px';
                      content.style.webkitColumnWidth = colW + 'px';
                      content.style.columnGap = (opts.margin * 2) + 'px';
                      content.style.webkitColumnGap = (opts.margin * 2) + 'px';
                      content.style.height = Math.max(100, window.innerHeight - init.topInset - init.bottomInset) + 'px';
                    }
                  }

                  function computeTotalPages() {
                    var stride = getStride();
                    // Read scrollWidth after column layout settles.
                    var sw = content.scrollWidth || stride;
                    return Math.max(1, Math.round((sw + 2) / stride));
                  }

                  function applyTransform(idx, animate, direction) {
                    var stride = getStride();
                    var targetX = -idx * stride;
                    if (!animate || opts.pageAnim === 'none') {
                      content.style.transition = 'none';
                      content.style.transform = 'translate3d(' + targetX + 'px, 0, 0)';
                      content.style.opacity = '1';
                      shade.style.transition = 'none';
                      shade.style.opacity = '0';
                      animating = false;
                      return;
                    }
                    animating = true;
                    if (opts.pageAnim === 'curl') {
                      var sweepFrom = direction >= 0 ? 'translate3d(42%,0,0)' : 'translate3d(-42%,0,0)';
                      var sweepTo = direction >= 0 ? 'translate3d(-65%,0,0)' : 'translate3d(65%,0,0)';
                      shade.style.transition = 'none';
                      shade.style.transform = sweepFrom;
                      shade.style.opacity = '0.92';
                      content.style.transition = 'transform 340ms cubic-bezier(0.22, 1, 0.36, 1), opacity 220ms ease';
                      content.style.opacity = '0.96';
                      content.style.transform = 'translate3d(' + targetX + 'px, 0, 0)';
                      requestAnimationFrame(function() {
                        shade.style.transition = 'transform 360ms cubic-bezier(0.22, 1, 0.36, 1), opacity 360ms ease';
                        shade.style.transform = sweepTo;
                        shade.style.opacity = '0';
                      });
                      setTimeout(function() {
                        content.style.opacity = '1';
                        animating = false;
                      }, 370);
                    } else {
                      content.style.transition = 'transform 240ms cubic-bezier(0.2, 0.9, 0.3, 1)';
                      content.style.transform = 'translate3d(' + targetX + 'px, 0, 0)';
                      setTimeout(function() { animating = false; }, 255);
                    }
                  }

                  function layout(preserveRatio, jumpRatio) {
                    applyVars();
                    if (opts.pageMode === 'scroll') {
                      totalPages = 1;
                      if (typeof jumpRatio === 'number') {
                        var maxS = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
                        window.scrollTo(0, jumpRatio * maxS);
                        updateScrollBar(jumpRatio);
                      }
                      reportState();
                      return;
                    }
                    var ratio = typeof jumpRatio === 'number'
                      ? jumpRatio
                      : (preserveRatio && totalPages > 1 ? pageIndex / (totalPages - 1) : 0);
                    void content.offsetHeight;
                    totalPages = computeTotalPages();
                    pageIndex = Math.max(0, Math.min(totalPages - 1, Math.round(ratio * (totalPages - 1))));
                    applyTransform(pageIndex, false, 0);
                    reportState();
                  }

                  function goToPage(idx, animate) {
                    if (opts.pageMode === 'scroll') return;
                    var dir = idx >= pageIndex ? 1 : -1;
                    pageIndex = Math.max(0, Math.min(totalPages - 1, idx));
                    applyTransform(pageIndex, animate !== false, dir);
                    reportState();
                  }

                  function nextPage() {
                    if (opts.pageMode === 'scroll') {
                      window.scrollBy({ top: Math.round(window.innerHeight * 0.85), behavior: 'smooth' });
                      return;
                    }
                    if (pageIndex + 1 < totalPages) {
                      goToPage(pageIndex + 1, true);
                    } else if (bridge()) {
                      bridge().onRequestNextChapter();
                    }
                  }

                  function prevPage() {
                    if (opts.pageMode === 'scroll') {
                      window.scrollBy({ top: -Math.round(window.innerHeight * 0.85), behavior: 'smooth' });
                      return;
                    }
                    if (pageIndex > 0) {
                      goToPage(pageIndex - 1, true);
                    } else if (bridge()) {
                      bridge().onRequestPrevChapter();
                    }
                  }

                  function clearSearchMarks() {
                    var marks = content.querySelectorAll('mark.tb-search-hit');
                    for (var i = 0; i < marks.length; i++) {
                      var m = marks[i];
                      var p = m.parentNode;
                      if (p) {
                        p.replaceChild(document.createTextNode(m.textContent), m);
                        p.normalize();
                      }
                    }
                  }

                  function highlightAndJump(query, occurrence) {
                    clearSearchMarks();
                    if (!query || !query.trim()) return;
                    var needle = query.toLowerCase();
                    var hits = [];
                    var walker = document.createTreeWalker(content, NodeFilter.SHOW_TEXT, null);
                    var nodes = [];
                    var n;
                    while ((n = walker.nextNode())) {
                      if (n.nodeValue && n.nodeValue.toLowerCase().indexOf(needle) !== -1) {
                        nodes.push(n);
                      }
                    }
                    nodes.forEach(function(node) {
                      var text = node.nodeValue;
                      var lower = text.toLowerCase();
                      var pos = 0;
                      var idx;
                      var frag = document.createDocumentFragment();
                      while ((idx = lower.indexOf(needle, pos)) !== -1) {
                        if (idx > pos) frag.appendChild(document.createTextNode(text.slice(pos, idx)));
                        var mark = document.createElement('mark');
                        mark.className = 'tb-search-hit';
                        mark.textContent = text.slice(idx, idx + query.length);
                        frag.appendChild(mark);
                        hits.push(mark);
                        pos = idx + query.length;
                      }
                      if (pos < text.length) frag.appendChild(document.createTextNode(text.slice(pos)));
                      if (node.parentNode) node.parentNode.replaceChild(frag, node);
                    });
                    if (hits.length === 0) return;
                    var target = hits[Math.max(0, Math.min(hits.length - 1, occurrence || 0))];
                    target.classList.add('tb-search-active');
                    scrollToElement(target);
                  }

                  function scrollToElement(el) {
                    if (!el) return;
                    if (opts.pageMode === 'scroll') {
                      el.scrollIntoView({ behavior: 'auto', block: 'center' });
                      setTimeout(reportState, 80);
                      return;
                    }
                    var stride = getStride();
                    var curX = -pageIndex * stride;
                    var rect = el.getBoundingClientRect();
                    var absoluteX = rect.left - curX;
                    var targetIdx = Math.max(0, Math.min(totalPages - 1, Math.floor(absoluteX / stride)));
                    goToPage(targetIdx, false);
                  }

                  function hasSelection() {
                    var sel = window.getSelection();
                    return sel && sel.toString && sel.toString().trim().length > 0;
                  }

                  viewport.addEventListener('touchstart', function(e) {
                    if (e.touches.length !== 1) return;
                    touchStartX = e.touches[0].clientX;
                    touchStartY = e.touches[0].clientY;
                    touchStartTime = Date.now();
                    lastMoveX = touchStartX;
                    lastMoveTime = touchStartTime;
                    dragging = false;
                    dragDeltaX = 0;
                    dragVelocityX = 0;
                  }, { passive: true });

                  viewport.addEventListener('touchmove', function(e) {
                    if (opts.pageMode !== 'paginated' || e.touches.length !== 1 || animating) return;
                    if (opts.pageAnim === 'curl') return;
                    var now = Date.now();
                    var curX = e.touches[0].clientX;
                    var curY = e.touches[0].clientY;
                    var dx = curX - touchStartX;
                    var dy = curY - touchStartY;
                    if (!dragging) {
                      if (Math.abs(dx) > 10 && Math.abs(dx) > Math.abs(dy) * 1.2) {
                        dragging = true;
                      } else {
                        return;
                      }
                    }
                    if (hasSelection()) return;
                    if (e.cancelable) e.preventDefault();
                    var dtMove = Math.max(1, now - lastMoveTime);
                    dragVelocityX = (curX - lastMoveX) / dtMove;
                    lastMoveX = curX;
                    lastMoveTime = now;
                    dragDeltaX = dx;
                    var stride = getStride();
                    var resistance = ((pageIndex === 0 && dx > 0) || (pageIndex === totalPages - 1 && dx < 0)) ? 0.25 : 0.96;
                    content.style.transition = 'none';
                    content.style.transform = 'translate3d(' + (-pageIndex * stride + dx * resistance) + 'px, 0, 0)';
                  }, { passive: false });

                  viewport.addEventListener('touchend', function(e) {
                    if (e.changedTouches.length !== 1) return;
                    var endX = e.changedTouches[0].clientX;
                    var endY = e.changedTouches[0].clientY;
                    var dx = endX - touchStartX;
                    var dy = endY - touchStartY;
                    var dt = Date.now() - touchStartTime;

                    if (dragging && opts.pageMode === 'paginated' && opts.pageAnim !== 'curl') {
                      dragging = false;
                      var stride = getStride();
                      var threshold = Math.min(96, stride * 0.16);
                      if (dx < -threshold || dragVelocityX < -0.35 || (dx < -28 && dt < 240)) {
                        nextPage();
                      } else if (dx > threshold || dragVelocityX > 0.35 || (dx > 28 && dt < 240)) {
                        prevPage();
                      } else {
                        applyTransform(pageIndex, true, 0);
                      }
                      return;
                    }

                    // Mobile-friendly tap detection (ignore links, chapter nav buttons, or text selection)
                    if (Math.abs(dx) < 20 && Math.abs(dy) < 20 && dt < 420 && !hasSelection()) {
                      var target = e.target;
                      if (target && target.closest && target.closest('a[href]')) return;
                      var navBtn = target && target.closest && target.closest('[data-nav]');
                      if (navBtn) {
                        var kind = navBtn.getAttribute('data-nav');
                        if (bridge()) {
                          if (kind === 'next') bridge().onRequestNextChapter();
                          else if (kind === 'prev') bridge().onRequestPrevChapter();
                        }
                        return;
                      }
                      var stride = getStride();
                      var ratioX = endX / stride;
                      var mode = opts.tapNavMode || 'standard';
                      if (mode === 'disabled') {
                        if (bridge()) bridge().onToggleMenu();
                      } else if (mode === 'right_hand') {
                        if (ratioX < 0.22) {
                          requestTurn(false);
                        } else if (ratioX > 0.56) {
                          requestTurn(true);
                        } else if (bridge()) {
                          bridge().onToggleMenu();
                        }
                      } else {
                        if (ratioX < 0.28) {
                          requestTurn(false);
                        } else if (ratioX > 0.72) {
                          requestTurn(true);
                        } else if (bridge()) {
                          bridge().onToggleMenu();
                        }
                      }
                    }
                  }, { passive: true });

                  function requestTurn(forward) {
                    if (opts.pageMode === 'paginated' && opts.pageAnim === 'curl') {
                      if (forward && pageIndex + 1 >= totalPages) {
                        if (bridge()) bridge().onRequestNextChapter();
                        return;
                      }
                      if (!forward && pageIndex <= 0) {
                        if (bridge()) bridge().onRequestPrevChapter();
                        return;
                      }
                      if (bridge() && bridge().onRequestCurlTurn) {
                        bridge().onRequestCurlTurn(forward);
                        return;
                      }
                    }
                    if (forward) nextPage(); else prevPage();
                  }

                  var scrollRaf = false;
                  var scrollSnippetTimer = null;
                  window.addEventListener('scroll', function() {
                    if (opts.pageMode !== 'scroll') return;
                    if (!scrollRaf) {
                      scrollRaf = true;
                      requestAnimationFrame(function() {
                        scrollRaf = false;
                        var b = bridge();
                        if (!b) return;
                        var maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
                        var ratio = maxScroll > 0 ? Math.min(1, Math.max(0, window.scrollY / maxScroll)) : 0;
                        lastReportedRatio = ratio;
                        updateScrollBar(ratio);
                        var estPages = Math.max(1, Math.ceil(document.documentElement.scrollHeight / Math.max(1, window.innerHeight)));
                        var estPage = Math.min(estPages - 1, Math.round(ratio * (estPages - 1)));
                        b.onPageState(estPage, estPages, ratio, '');
                      });
                    }
                    clearTimeout(scrollSnippetTimer);
                    scrollSnippetTimer = setTimeout(reportState, 240);
                  }, { passive: true });

                  var resizeTimer = null;
                  window.addEventListener('resize', function() {
                    clearTimeout(resizeTimer);
                    resizeTimer = setTimeout(function() { layout(true); }, 60);
                  });

                  window.__tbUpdateOptions = function(newOpts) {
                    var modeChanged = newOpts.pageMode !== opts.pageMode;
                    opts = newOpts;
                    if (modeChanged) {
                      layout(false, lastReportedRatio >= 0 ? lastReportedRatio : 0);
                    } else {
                      layout(true);
                    }
                  };
                  window.__tbNextPage = function() { requestTurn(true); };
                  window.__tbPrevPage = function() { requestTurn(false); };
                  window.__tbSetPageImmediate = function(idx) {
                    if (opts.pageMode === 'scroll') return;
                    pageIndex = Math.max(0, Math.min(totalPages - 1, idx));
                    lastReportedRatio = totalPages > 1 ? pageIndex / (totalPages - 1) : 0;
                    applyTransform(pageIndex, false, 0);
                    reportState();
                  };
                  window.__tbPrepareCurlPage = function(targetIdx, token) {
                    if (opts.pageMode === 'scroll') {
                      if (bridge() && bridge().onCurlUnderReady) bridge().onCurlUnderReady(token);
                      return;
                    }
                    pageIndex = Math.max(0, Math.min(totalPages - 1, targetIdx));
                    lastReportedRatio = totalPages > 1 ? pageIndex / (totalPages - 1) : 0;
                    applyTransform(pageIndex, false, 0);
                    void content.offsetHeight;
                    reportState();
                    requestAnimationFrame(function() {
                      if (bridge() && bridge().onCurlUnderReady) bridge().onCurlUnderReady(token);
                    });
                  };
                  window.__tbGoToRatio = function(r) {
                    var clamped = Math.max(0, Math.min(1, r));
                    lastReportedRatio = clamped;
                    if (opts.pageMode === 'scroll') {
                      var maxS = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
                      window.scrollTo(0, clamped * maxS);
                      reportState();
                    } else {
                      var idx = Math.round(clamped * Math.max(0, totalPages - 1));
                      goToPage(idx, false);
                    }
                  };
                  window.__tbHighlight = highlightAndJump;
                  window.__tbUpdateInsets = function(topDp, botDp) {
                    init.topInset = Math.max(38, topDp + 34);
                    init.bottomInset = Math.max(38, botDp + 34);
                    layout(true);
                  };

                  function finishInit() {
                    lastReportedRatio = init.ratio || 0;
                    layout(false, init.ratio || 0);
                    if (init.searchQuery) {
                      highlightAndJump(init.searchQuery, init.searchOccurrence || 0);
                    } else if (init.fragment) {
                      var fragEl = document.getElementById(init.fragment);
                      if (fragEl) scrollToElement(fragEl);
                    }
                  }

                  if (document.readyState === 'loading') {
                    document.addEventListener('DOMContentLoaded', finishInit);
                  } else {
                    finishInit();
                  }
                  window.addEventListener('load', function() {
                    if (!init.searchQuery && !init.fragment) {
                      layout(true);
                    }
                    setTimeout(function() {
                      if (!init.searchQuery && !init.fragment) {
                        layout(true);
                      }
                    }, 180);
                  });
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun escapeHtmlAttr(value: String): String {
        return value
            .replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
    }

    private fun escapeHtmlText(value: String): String {
        return value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
    }

    @Serializable
    private data class InitPayload(
        val ratio: Float,
        val fragment: String?,
        val searchQuery: String?,
        val searchOccurrence: Int,
        val topInset: Int,
        val bottomInset: Int,
    )
}
