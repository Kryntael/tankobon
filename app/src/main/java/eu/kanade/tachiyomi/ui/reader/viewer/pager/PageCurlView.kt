package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Shader
import android.os.Build
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Hardware-accelerated Canvas view that renders a realistic Google Play Books–style 3D page curl
 * over the reader's [Pager] during interactive drags and animated page turns.
 *
 * Sitting inside the same container as [Pager] lets this view automatically inherit the reader's
 * hardware layer color filters (grayscale / inverted colors) from `ReaderActivity`.
 *
 * Anti-flicker measures:
 * - Uses `ARGB_8888` snapshots (falling back to `RGB_565` only on OOM) cleared with the exact
 *   reader background colour before drawing.
 * - Keeps `frontBitmap` opaque outside the artwork so a taller under page cannot flash through
 *   empty margins at turn start.
 * - Blends the curled backside paper colour toward the active reader background so dark themes
 *   never show a harsh pale-cream slab.
 * - Clips `backMesh`, shading, shadows, and fallback reflection strictly to `contentRect`.
 * - Stays `INVISIBLE` (not `GONE`) between turns to avoid layout-pass flashes on turn start,
 *   refreshes `BitmapShader` instances and calls `prepareToDraw()` before frame 0, and fully
 *   resets state in [clearCurl].
 */
class PageCurlView(context: Context) : View(context) {

    private var frontBitmap: Bitmap? = null
    private var backBitmap: Bitmap? = null
    private var underBitmap: Bitmap? = null

    private var frontShader: BitmapShader? = null
    private var backShader: BitmapShader? = null

    private val underPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val frontMeshPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val backMeshPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val clearPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val marginFillPaint = Paint()

    private val backPaperTintPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val underShadowPaint = Paint(Paint.DITHER_FLAG)
    private val flapShadowPaint = Paint(Paint.DITHER_FLAG)
    private val frontShadePaint = Paint(Paint.DITHER_FLAG)
    private val backShadePaint = Paint(Paint.DITHER_FLAG)
    private val edgeLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f
        color = Color.argb(30, 0, 0, 0)
    }

    private val fallbackClipPath = Path()
    private val fallbackMatrix = Matrix()
    private val fallbackShaderMatrix = Matrix()

    private val frontMeshBuffer = CurlMeshBuffer()
    private val backMeshBuffer = CurlMeshBuffer()
    private val underShadowBuffer = CurlMeshBuffer()
    private val flapShadowBuffer = CurlMeshBuffer()

    private val contentRect = Rect()
    private var frontBgColor: Int = Color.BLACK
    private var curlState: CurlState? = null
    private var holdFlatBitmap: Bitmap? = null
    private var holdFlatBgColor: Int = Color.TRANSPARENT
    private var paperTintColor: Int = blendBackPaperColor(Color.BLACK)
    private var isDarkPaper: Boolean = true

    private val useVertexMesh = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    init {
        isClickable = false
        isFocusable = false
        visibility = INVISIBLE
        backPaperTintPaint.color = paperTintColor
        configureShadingGradients(isDarkPaper)
    }

    /**
     * Adapts backside paper tint and cylinder highlights when the reader background theme changes.
     */
    fun setReaderTheme(theme: Int) {
        val bgColor = when (theme) {
            0 -> Color.WHITE
            2 -> Color.rgb(0x20, 0x21, 0x25)
            4 -> Color.rgb(0xF4, 0xEC, 0xD8)
            else -> Color.BLACK
        }
        setReaderBackgroundColor(bgColor)
    }

    /**
     * Adapts backside paper tint, edge highlight, and cylinder shading to an arbitrary background
     * color (used by the EPUB reader's Day/Sepia/Calm/Night/OLED themes).
     */
    fun setReaderBackgroundColor(bgColor: Int) {
        isDarkPaper = ColorUtils.calculateLuminance(bgColor) < 0.4
        paperTintColor = blendBackPaperColor(bgColor)
        backPaperTintPaint.color = paperTintColor
        configureShadingGradients(isDarkPaper)
    }

    private fun blendBackPaperColor(bgColor: Int): Int {
        val blended = ColorUtils.blendARGB(bgColor, PAPER_BASE_COLOR, 0.25f)
        return ColorUtils.setAlphaComponent(blended, BACK_TINT_ALPHA)
    }

    private fun configureShadingGradients(isDark: Boolean) {
        // Soft cast shadow falling from the curved crest onto the exposed under page.
        underShadowPaint.shader = LinearGradient(
            0f,
            0f,
            1f,
            0f,
            intArrayOf(
                Color.argb(62, 0, 0, 0),
                Color.argb(30, 0, 0, 0),
                Color.argb(10, 0, 0, 0),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.28f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Subtle ambient shadow under the flat curled-over backside flap edge.
        flapShadowPaint.shader = LinearGradient(
            0f,
            0f,
            1f,
            0f,
            intArrayOf(
                Color.argb(40, 0, 0, 0),
                Color.argb(15, 0, 0, 0),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Gentle crease darkening on the front page as it curves upward toward the crest.
        frontShadePaint.shader = LinearGradient(
            0f,
            0f,
            1f,
            0f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(12, 0, 0, 0),
                Color.argb(36, 0, 0, 0),
            ),
            floatArrayOf(0f, 0.35f, 0.74f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Soft paper-cylinder specular sheen + crease shading across the curved back edge.
        val highlightColor = if (isDark) {
            Color.argb(30, 255, 255, 255)
        } else {
            Color.argb(110, 255, 255, 255)
        }
        backShadePaint.shader = LinearGradient(
            0f,
            0f,
            1f,
            0f,
            intArrayOf(
                Color.argb(42, 0, 0, 0),
                highlightColor,
                Color.argb(24, 0, 0, 0),
                Color.argb(10, 0, 0, 0),
                Color.argb(2, 0, 0, 0),
            ),
            floatArrayOf(0f, 0.22f, 0.5f, 0.7f, 1f),
            Shader.TileMode.CLAMP,
        )

        edgeLinePaint.color = if (isDark) Color.argb(34, 255, 255, 255) else Color.argb(26, 0, 0, 0)
    }

    /**
     * Ensures reusable offscreen snapshot buffers exist for `(w, h)`.
     * Prefers `ARGB_8888` to avoid screentone/gradient banding flicker, falling back to `RGB_565`
     * under memory pressure.
     */
    fun obtainSnapshotBuffers(w: Int, h: Int): Pair<Bitmap, Bitmap>? {
        if (w <= 0 || h <= 0) return null
        val currentFront = frontBitmap
        val currentBack = backBitmap
        val currentUnder = underBitmap
        if (currentFront != null &&
            currentBack != null &&
            currentUnder != null &&
            !currentFront.isRecycled &&
            !currentBack.isRecycled &&
            !currentUnder.isRecycled &&
            currentFront.width == w &&
            currentFront.height == h
        ) {
            return currentFront to currentUnder
        }
        recycleBuffers()
        return allocateBuffers(w, h, Bitmap.Config.ARGB_8888)
            ?: allocateBuffers(w, h, Bitmap.Config.RGB_565)
    }

    private fun allocateBuffers(w: Int, h: Int, config: Bitmap.Config): Pair<Bitmap, Bitmap>? {
        return try {
            val front = Bitmap.createBitmap(w, h, config)
            val back = Bitmap.createBitmap(w, h, config)
            val under = Bitmap.createBitmap(w, h, config)
            frontBitmap = front
            backBitmap = back
            underBitmap = under
            refreshShaders(front, back)
            front to under
        } catch (_: OutOfMemoryError) {
            recycleBuffers()
            null
        }
    }

    private fun refreshShaders(front: Bitmap, back: Bitmap) {
        val fShader = BitmapShader(front, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val bShader = BitmapShader(back, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        frontShader = fShader
        backShader = bShader
        frontMeshPaint.shader = fShader
        backMeshPaint.shader = bShader
    }

    /**
     * Pre-composites [backBitmap] from [frontBitmap] using the page's actual content bounds and
     * 80th-percentile luminance (ignoring letterbox bars and heavy black ink panels), masks empty
     * letterbox margins so only the paper page curls in 3D, refreshes `BitmapShader` bindings, and
     * warms up GPU textures via `prepareToDraw()`.
     */
    fun prepareBackBuffer(bgColor: Int = Color.BLACK, exactBounds: Rect? = null) {
        val front = frontBitmap ?: return
        val back = backBitmap ?: return
        val under = underBitmap ?: return
        if (front.isRecycled || back.isRecycled || under.isRecycled) return

        frontBgColor = bgColor
        if (exactBounds != null && !exactBounds.isEmpty) {
            contentRect.set(exactBounds)
        } else {
            detectPageContentRect(front, bgColor, contentRect)
        }

        // Blend the backside paper colour toward the reader's background so dark themes never
        // show a harsh pale-cream slab and light/sepia themes stay warm and natural.
        val adaptiveIsDark = ColorUtils.calculateLuminance(bgColor) < 0.4
        val tintColor = blendBackPaperColor(bgColor)
        isDarkPaper = adaptiveIsDark
        paperTintColor = tintColor
        backPaperTintPaint.color = tintColor
        configureShadingGradients(adaptiveIsDark)

        back.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(back)
        canvas.drawBitmap(front, 0f, 0f, underPaint)
        canvas.drawColor(tintColor)

        // Keep frontBitmap opaque with bgColor outside the artwork so a taller under page cannot
        // flash through top/bottom margins when a turn starts; mask only backBitmap so no tinted
        // backside strip ever extends past the artwork edges.
        maskOutsideRect(back, contentRect, bgColor)

        refreshShaders(front, back)
        front.prepareToDraw()
        back.prepareToDraw()
        under.prepareToDraw()
    }

    private fun maskOutsideRect(bitmap: Bitmap, rect: Rect, bgColor: Int) {
        val w = bitmap.width
        val h = bitmap.height
        if (rect.left <= 0 && rect.top <= 0 && rect.right >= w && rect.bottom >= h) return
        val paint = if (bitmap.hasAlpha() || bitmap.config == Bitmap.Config.ARGB_8888) {
            clearPaint
        } else {
            marginFillPaint.color = bgColor
            marginFillPaint
        }
        val c = Canvas(bitmap)
        if (rect.top > 0) c.drawRect(0f, 0f, w.toFloat(), rect.top.toFloat(), paint)
        if (rect.bottom < h) c.drawRect(0f, rect.bottom.toFloat(), w.toFloat(), h.toFloat(), paint)
        if (rect.left > 0) c.drawRect(0f, rect.top.toFloat(), rect.left.toFloat(), rect.bottom.toFloat(), paint)
        if (rect.right < w) {
            c.drawRect(rect.right.toFloat(), rect.top.toFloat(), w.toFloat(), rect.bottom.toFloat(), paint)
        }
    }

    private fun detectPageContentRect(bitmap: Bitmap, bgColor: Int, out: Rect) {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) {
            out.set(0, 0, w, h)
            return
        }
        val bgR = Color.red(bgColor)
        val bgG = Color.green(bgColor)
        val bgB = Color.blue(bgColor)
        val stepX = (w / 24).coerceAtLeast(1)
        val stepY = (h / 24).coerceAtLeast(1)
        val rowStep = 2
        val colStep = 2

        fun differs(pixel: Int): Boolean {
            return abs(Color.red(pixel) - bgR) > 10 ||
                abs(Color.green(pixel) - bgG) > 10 ||
                abs(Color.blue(pixel) - bgB) > 10
        }

        var top = 0
        while (top < h / 2) {
            var found = false
            var x = 0
            while (x < w) {
                if (differs(bitmap.getPixel(x, top))) {
                    found = true
                    break
                }
                x += stepX
            }
            if (found) break
            top += rowStep
        }

        var bottom = h - 1
        while (bottom > h / 2) {
            var found = false
            var x = 0
            while (x < w) {
                if (differs(bitmap.getPixel(x, bottom))) {
                    found = true
                    break
                }
                x += stepX
            }
            if (found) break
            bottom -= rowStep
        }

        var left = 0
        while (left < w / 2) {
            var found = false
            var y = top
            while (y <= bottom) {
                if (differs(bitmap.getPixel(left, y))) {
                    found = true
                    break
                }
                y += stepY
            }
            if (found) break
            left += colStep
        }

        var right = w - 1
        while (right > w / 2) {
            var found = false
            var y = top
            while (y <= bottom) {
                if (differs(bitmap.getPixel(right, y))) {
                    found = true
                    break
                }
                y += stepY
            }
            if (found) break
            right -= colStep
        }

        val finalTop = (top - 2).coerceIn(0, h - 1)
        val finalBottom = (bottom + 2).coerceIn(finalTop + 1, h)
        val finalLeft = (left - 2).coerceIn(0, w - 1)
        val finalRight = (right + 2).coerceIn(finalLeft + 1, w)

        if (finalBottom - finalTop < h * 0.15f || finalRight - finalLeft < w * 0.15f) {
            out.set(0, 0, w, h)
        } else {
            out.set(finalLeft, finalTop, finalRight, finalBottom)
        }
    }

    /**
     * Updates the current curl frame and triggers a redraw.
     */
    fun updateCurl(state: CurlState) {
        holdFlatBitmap = null
        curlState = state
        if (visibility != VISIBLE) {
            visibility = VISIBLE
        }
        invalidate()
    }

    /**
     * Holds the final flat page (`under` when [showUnder] is true, `front` otherwise) on screen
     * until the real page view finishes its pre-draw pass underneath.
     */
    fun showFinalPage(showUnder: Boolean) {
        curlState = null
        holdFlatBitmap = if (showUnder) underBitmap else frontBitmap
        holdFlatBgColor = if (showUnder) Color.TRANSPARENT else frontBgColor
        if (visibility != VISIBLE) {
            visibility = VISIBLE
        }
        invalidate()
    }

    /**
     * Clears the active curl state and hides the overlay view without forcing a relayout.
     */
    fun clearCurl() {
        curlState = null
        holdFlatBitmap = null
        holdFlatBgColor = Color.TRANSPARENT
        contentRect.setEmpty()
        visibility = INVISIBLE
        invalidate()
    }

    /**
     * Frees the snapshot bitmaps when the viewer is destroyed.
     */
    fun recycleBuffers() {
        holdFlatBitmap = null
        holdFlatBgColor = Color.TRANSPARENT
        contentRect.setEmpty()
        frontShader = null
        backShader = null
        frontMeshPaint.shader = null
        backMeshPaint.shader = null
        frontBitmap?.let { if (!it.isRecycled) it.recycle() }
        backBitmap?.let { if (!it.isRecycled) it.recycle() }
        underBitmap?.let { if (!it.isRecycled) it.recycle() }
        frontBitmap = null
        backBitmap = null
        underBitmap = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        curlState = null
        recycleBuffers()
    }

    override fun onDraw(canvas: Canvas) {
        val held = holdFlatBitmap
        if (held != null && !held.isRecycled) {
            if (Color.alpha(holdFlatBgColor) > 0) {
                canvas.drawColor(holdFlatBgColor)
            }
            canvas.drawBitmap(held, 0f, 0f, underPaint)
            return
        }

        val state = curlState ?: return
        val front = frontBitmap ?: return
        val back = backBitmap ?: return
        val under = underBitmap ?: return
        if (front.isRecycled || back.isRecycled || under.isRecycled) return

        // Always draw the destination page underneath as the solid base layer.
        canvas.drawBitmap(under, 0f, 0f, underPaint)

        // When completely turned, only the under page is visible.
        if (state.progress >= 0.999f) return

        // When completely flat, draw the front background + front page cleanly.
        if (state.progress <= 0.001f) {
            canvas.drawColor(frontBgColor)
            canvas.drawBitmap(front, 0f, 0f, underPaint)
            return
        }

        if (useVertexMesh) {
            drawCylinderMesh(canvas, state)
        } else {
            drawFoldFallback(canvas, state, front, back)
        }
    }

    private fun clipToContentRect(canvas: Canvas): Int {
        val hasBoundsClip = !contentRect.isEmpty &&
            (contentRect.width() < width || contentRect.height() < height)
        if (!hasBoundsClip) return -1
        return canvas.save().also { canvas.clipRect(contentRect) }
    }

    private fun drawCylinderMesh(canvas: Canvas, state: CurlState) {
        val shadowFade = sin(PI.toFloat() * state.progress).coerceIn(0f, 1f)

        // 1. Soft cast shadow falling onto the exposed under page along the curved crest.
        if (shadowFade > 0.005f) {
            PageCurlGeometry.buildUnderShadowMesh(state, underShadowBuffer)?.let { shadowMesh ->
                val clipSave = clipToContentRect(canvas)
                underShadowPaint.alpha = (255f * shadowFade).toInt()
                canvas.drawVertices(
                    Canvas.VertexMode.TRIANGLES,
                    shadowMesh.vertCount * 2,
                    shadowMesh.verts,
                    0,
                    shadowMesh.shadeCoords,
                    0,
                    null,
                    0,
                    shadowMesh.indices,
                    0,
                    shadowMesh.indexCount,
                    underShadowPaint,
                )
                underShadowPaint.alpha = 255
                if (clipSave != -1) canvas.restoreToCount(clipSave)
            }
        }

        // 2. Front sheet (unclipped so its solid reader-background margins cover a taller under
        //    page on the unpeeled side, preventing white flashes around landscape artwork).
        PageCurlGeometry.buildFrontMesh(state, frontMeshBuffer)?.let { frontMesh ->
            canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES,
                frontMesh.vertCount * 2,
                frontMesh.verts,
                0,
                frontMesh.texs,
                0,
                null,
                0,
                frontMesh.indices,
                0,
                frontMesh.indexCount,
                frontMeshPaint,
            )
            if (state.radius > 0.5f && shadowFade > 0.005f) {
                val clipSave = clipToContentRect(canvas)
                frontShadePaint.alpha = (255f * shadowFade).toInt()
                canvas.drawVertices(
                    Canvas.VertexMode.TRIANGLES,
                    frontMesh.vertCount * 2,
                    frontMesh.verts,
                    0,
                    frontMesh.shadeCoords,
                    0,
                    null,
                    0,
                    frontMesh.indices,
                    0,
                    frontMesh.indexCount,
                    frontShadePaint,
                )
                frontShadePaint.alpha = 255
                if (clipSave != -1) canvas.restoreToCount(clipSave)
            }
        }

        // 3. Soft drop shadow underneath the floating curled-over backside flap edge.
        if (shadowFade > 0.005f) {
            PageCurlGeometry.buildFlapShadowMesh(state, flapShadowBuffer)?.let { flapShadow ->
                val clipSave = clipToContentRect(canvas)
                flapShadowPaint.alpha = (255f * shadowFade).toInt()
                canvas.drawVertices(
                    Canvas.VertexMode.TRIANGLES,
                    flapShadow.vertCount * 2,
                    flapShadow.verts,
                    0,
                    flapShadow.shadeCoords,
                    0,
                    null,
                    0,
                    flapShadow.indices,
                    0,
                    flapShadow.indexCount,
                    flapShadowPaint,
                )
                flapShadowPaint.alpha = 255
                if (clipSave != -1) canvas.restoreToCount(clipSave)
            }
        }

        // 4. Back sheet strictly clipped to contentRect so no tinted strip extends past artwork.
        PageCurlGeometry.buildBackMesh(state, backMeshBuffer)?.let { backMesh ->
            val clipSave = clipToContentRect(canvas)
            canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES,
                backMesh.vertCount * 2,
                backMesh.verts,
                0,
                backMesh.texs,
                0,
                null,
                0,
                backMesh.indices,
                0,
                backMesh.indexCount,
                backMeshPaint,
            )
            if (shadowFade > 0.005f) {
                backShadePaint.alpha = (255f * shadowFade).toInt()
                canvas.drawVertices(
                    Canvas.VertexMode.TRIANGLES,
                    backMesh.vertCount * 2,
                    backMesh.verts,
                    0,
                    backMesh.shadeCoords,
                    0,
                    null,
                    0,
                    backMesh.indices,
                    0,
                    backMesh.indexCount,
                    backShadePaint,
                )
                backShadePaint.alpha = 255
            }
            if (clipSave != -1) canvas.restoreToCount(clipSave)
        }
    }

    /**
     * Polygon-clipped fold + reflection fallback for Android 8.0–8.1 (API 26–27) where
     * `Canvas.drawVertices` is not hardware-accelerated.
     */
    private fun drawFoldFallback(canvas: Canvas, state: CurlState, front: Bitmap, back: Bitmap) {
        val w = state.viewWidth
        val shadowLen = (state.canonicalWidth * 0.08f).coerceAtLeast(20f)

        val p0 = toScreen(state, state.foldX, state.foldY)
        val p1 = toScreen(state, state.foldX + state.nx * shadowLen, state.foldY + state.ny * shadowLen)
        val dx = p1.x - p0.x
        val dy = p1.y - p0.y
        val len = hypot(dx, dy).coerceAtLeast(1f)
        val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()

        fallbackShaderMatrix.reset()
        fallbackShaderMatrix.postScale(len, 1f)
        fallbackShaderMatrix.postRotate(angle)
        fallbackShaderMatrix.postTranslate(p0.x, p0.y)
        (underShadowPaint.shader as? LinearGradient)?.setLocalMatrix(fallbackShaderMatrix)

        val peeledPoly = PageCurlGeometry.clipPagePolygon(state, keepPeeledSide = true)
        if (peeledPoly.size >= 3) {
            val clipSave = clipToContentRect(canvas)
            buildScreenPath(state, peeledPoly, fallbackClipPath)
            canvas.save()
            canvas.clipPath(fallbackClipPath)
            canvas.drawRect(0f, 0f, w, state.viewHeight, underShadowPaint)
            canvas.restore()
            if (clipSave != -1) canvas.restoreToCount(clipSave)
        }

        val frontPoly = PageCurlGeometry.clipPagePolygon(state, keepPeeledSide = false)
        if (frontPoly.size >= 3) {
            buildScreenPath(state, frontPoly, fallbackClipPath)
            canvas.save()
            canvas.clipPath(fallbackClipPath)
            canvas.drawBitmap(front, 0f, 0f, underPaint)
            canvas.restore()
        }

        if (peeledPoly.size >= 3) {
            val clipSave = clipToContentRect(canvas)
            val reflected = peeledPoly.map { PageCurlGeometry.reflectCanonicalPoint(state, it) }
            buildScreenPath(state, reflected, fallbackClipPath)

            val o = CurlPoint(state.foldX, state.foldY)
            val a = CurlPoint(state.foldX + state.nx * 100f, state.foldY + state.ny * 100f)
            val b = CurlPoint(state.foldX + state.tx * 100f, state.foldY + state.ty * 100f)
            val ra = PageCurlGeometry.reflectCanonicalPoint(state, a)
            val rb = PageCurlGeometry.reflectCanonicalPoint(state, b)
            val src = floatArrayOf(
                PageCurlGeometry.fromCanonicalX(state.mode, w, o.x, o.y),
                PageCurlGeometry.fromCanonicalY(state.mode, o.x, o.y),
                PageCurlGeometry.fromCanonicalX(state.mode, w, a.x, a.y),
                PageCurlGeometry.fromCanonicalY(state.mode, a.x, a.y),
                PageCurlGeometry.fromCanonicalX(state.mode, w, b.x, b.y),
                PageCurlGeometry.fromCanonicalY(state.mode, b.x, b.y),
            )
            val dst = floatArrayOf(
                src[0],
                src[1],
                PageCurlGeometry.fromCanonicalX(state.mode, w, ra.x, ra.y),
                PageCurlGeometry.fromCanonicalY(state.mode, ra.x, ra.y),
                PageCurlGeometry.fromCanonicalX(state.mode, w, rb.x, rb.y),
                PageCurlGeometry.fromCanonicalY(state.mode, rb.x, rb.y),
            )
            fallbackMatrix.setPolyToPoly(src, 0, dst, 0, 3)

            canvas.save()
            canvas.clipPath(fallbackClipPath)
            canvas.concat(fallbackMatrix)
            canvas.drawBitmap(back, 0f, 0f, underPaint)
            canvas.restore()

            canvas.drawPath(fallbackClipPath, edgeLinePaint)
            if (clipSave != -1) canvas.restoreToCount(clipSave)
        }

        (underShadowPaint.shader as? LinearGradient)?.setLocalMatrix(null)
    }

    private fun buildScreenPath(state: CurlState, canonicalPoly: List<CurlPoint>, out: Path) {
        out.reset()
        canonicalPoly.forEachIndexed { index, pt ->
            val sx = PageCurlGeometry.fromCanonicalX(state.mode, state.viewWidth, pt.x, pt.y)
            val sy = PageCurlGeometry.fromCanonicalY(state.mode, pt.x, pt.y)
            if (index == 0) out.moveTo(sx, sy) else out.lineTo(sx, sy)
        }
        out.close()
    }

    private fun toScreen(state: CurlState, cx: Float, cy: Float): CurlPoint {
        return CurlPoint(
            x = PageCurlGeometry.fromCanonicalX(state.mode, state.viewWidth, cx, cy),
            y = PageCurlGeometry.fromCanonicalY(state.mode, cx, cy),
        )
    }

    companion object {
        private const val PAPER_BASE_COLOR = 0xFFF2EFE6.toInt()
        private const val BACK_TINT_ALPHA = 230
    }
}
