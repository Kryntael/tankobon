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
import android.graphics.Shader
import android.os.Build
import android.view.View
import kotlin.math.PI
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
 * - Uses `ARGB_8888` snapshots (falling back to `RGB_565` only on OOM) to prevent screentone
 *   shimmer and gradient banding during motion.
 * - Recreates `BitmapShader` instances inside [prepareBackBuffer] whenever snapshot pixels are
 *   updated so HWUI never samples a stale texture from the previous page turn.
 * - Disables `ANTI_ALIAS_FLAG` on textured `drawVertices` passes to avoid hairline triangle-seam
 *   flicker, while enabling `DITHER_FLAG` on all shadow gradients.
 * - Holds the flat completed destination page via [showFinalPage] while `ViewPager` settles.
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

    private val backPaperTintPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val underShadowPaint = Paint(Paint.DITHER_FLAG)
    private val flapShadowPaint = Paint(Paint.DITHER_FLAG)
    private val frontShadePaint = Paint(Paint.DITHER_FLAG)
    private val backShadePaint = Paint(Paint.DITHER_FLAG)
    private val edgeLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f
        color = Color.argb(34, 0, 0, 0)
    }

    private val fallbackClipPath = Path()
    private val fallbackMatrix = Matrix()
    private val fallbackShaderMatrix = Matrix()

    private val frontMeshBuffer = CurlMeshBuffer()
    private val backMeshBuffer = CurlMeshBuffer()
    private val underShadowBuffer = CurlMeshBuffer()
    private val flapShadowBuffer = CurlMeshBuffer()

    private var curlState: CurlState? = null
    private var holdFlatBitmap: Bitmap? = null
    private var paperTintColor: Int = Color.argb(214, 247, 244, 236)
    private var isDarkPaper: Boolean = false

    private val useVertexMesh = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    init {
        isClickable = false
        isFocusable = false
        visibility = GONE
        configureShadingGradients(isDark = false)
    }

    /**
     * Adapts fallback paper tint and cylinder highlights when the reader theme changes.
     * Per-turn [prepareBackBuffer] overrides paper tint using the actual page luminance so
     * white manga pages never get a dark charcoal backside even under a black reader theme.
     */
    fun setReaderTheme(theme: Int) {
        when (theme) {
            0 -> {
                isDarkPaper = false
                paperTintColor = Color.argb(214, 247, 244, 236)
            }
            // Sepia
            4 -> {
                isDarkPaper = false
                paperTintColor = Color.argb(214, 240, 229, 204)
            }
            2 -> {
                isDarkPaper = false
                paperTintColor = Color.argb(210, 152, 152, 155)
            }
            else -> {
                isDarkPaper = true
                paperTintColor = Color.argb(212, 36, 36, 40)
            }
        }
        backPaperTintPaint.color = paperTintColor
        configureShadingGradients(isDarkPaper)
    }

    private fun configureShadingGradients(isDark: Boolean) {
        // Soft cast shadow falling from the curved crest onto the exposed under page.
        underShadowPaint.shader = LinearGradient(
            0f,
            0f,
            1f,
            0f,
            intArrayOf(
                Color.argb(72, 0, 0, 0),
                Color.argb(36, 0, 0, 0),
                Color.argb(12, 0, 0, 0),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.25f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Subtle ambient shadow under the flat curled-over backside flap edge.
        flapShadowPaint.shader = LinearGradient(
            0f,
            0f,
            1f,
            0f,
            intArrayOf(
                Color.argb(46, 0, 0, 0),
                Color.argb(18, 0, 0, 0),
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
                Color.argb(16, 0, 0, 0),
                Color.argb(44, 0, 0, 0),
            ),
            floatArrayOf(0f, 0.3f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Cylinder specular sheen + crease shadow across the curved back edge and flat flap.
        val highlightColor = if (isDark) {
            Color.argb(36, 255, 255, 255)
        } else {
            Color.argb(96, 255, 255, 255)
        }
        backShadePaint.shader = LinearGradient(
            0f,
            0f,
            1f,
            0f,
            intArrayOf(
                Color.argb(48, 0, 0, 0),
                highlightColor,
                Color.argb(30, 0, 0, 0),
                Color.argb(12, 0, 0, 0),
                Color.argb(4, 0, 0, 0),
            ),
            floatArrayOf(0f, 0.2f, 0.48f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )

        edgeLinePaint.color = if (isDark) Color.argb(38, 255, 255, 255) else Color.argb(32, 0, 0, 0)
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
     * Pre-composites [backBitmap] from [frontBitmap] with a paper tint adapted to the page's
     * actual luminance, then refreshes `BitmapShader` bindings so HWUI always uploads the latest
     * page pixels (eliminating stale-frame flicker across consecutive turns).
     */
    fun prepareBackBuffer() {
        val front = frontBitmap ?: return
        val back = backBitmap ?: return
        if (front.isRecycled || back.isRecycled) return

        val luminance = estimatePageLuminance(front)
        val adaptiveIsDark = luminance < 0.42f
        val tintColor = when {
            luminance >= 0.72f -> Color.argb(214, 248, 245, 238) // Crisp warm book paper
            luminance >= 0.42f -> Color.argb(208, 208, 206, 200) // Soft neutral mid-tone paper
            else -> Color.argb(210, 42, 42, 48) // Comfortable dark charcoal paper
        }
        isDarkPaper = adaptiveIsDark
        paperTintColor = tintColor
        backPaperTintPaint.color = tintColor
        configureShadingGradients(adaptiveIsDark)

        val canvas = Canvas(back)
        canvas.drawBitmap(front, 0f, 0f, underPaint)
        canvas.drawColor(tintColor)

        refreshShaders(front, back)
    }

    private fun estimatePageLuminance(bitmap: Bitmap): Float {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return 0.5f

        var sum = 0f
        var count = 0
        for (ix in 0..4) {
            val x = ((ix + 0.5f) / 5f * w).toInt().coerceIn(0, w - 1)
            for (iy in 0..4) {
                val y = ((iy + 0.5f) / 5f * h).toInt().coerceIn(0, h - 1)
                val c = bitmap.getPixel(x, y)
                val lum = (0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)) / 255f
                sum += lum
                count++
            }
        }
        return if (count > 0) sum / count else 0.5f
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
     * while `ViewPager` completes its layout and tile upload underneath.
     */
    fun showFinalPage(showUnder: Boolean) {
        curlState = null
        holdFlatBitmap = if (showUnder) underBitmap else frontBitmap
        if (visibility != VISIBLE) {
            visibility = VISIBLE
        }
        invalidate()
    }

    /**
     * Clears the active curl state and hides the overlay view.
     */
    fun clearCurl() {
        curlState = null
        holdFlatBitmap = null
        visibility = GONE
    }

    /**
     * Frees the snapshot bitmaps when the viewer is destroyed.
     */
    fun recycleBuffers() {
        holdFlatBitmap = null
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

        // When completely flat, just draw the front page cleanly.
        if (state.progress <= 0.001f) {
            canvas.drawBitmap(front, 0f, 0f, underPaint)
            return
        }

        if (useVertexMesh) {
            drawCylinderMesh(canvas, state)
        } else {
            drawFoldFallback(canvas, state, front, back)
        }
    }

    private fun drawCylinderMesh(canvas: Canvas, state: CurlState) {
        val shadowFade = sin(PI.toFloat() * state.progress).coerceIn(0f, 1f)

        // 1. Soft cast shadow falling onto the exposed under page along the curved crest.
        if (shadowFade > 0.005f) {
            PageCurlGeometry.buildUnderShadowMesh(state, underShadowBuffer)?.let { shadowMesh ->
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
            }
        }

        // 2. Front sheet: flat region + front-facing cylinder bend (0..π/2).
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
            }
        }

        // 3. Soft drop shadow underneath the floating curled-over backside flap edge.
        if (shadowFade > 0.005f) {
            PageCurlGeometry.buildFlapShadowMesh(state, flapShadowBuffer)?.let { flapShadow ->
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
            }
        }

        // 4. Back sheet: pre-composited backside texture (mirrored ink bleed-through + paper tint)
        //    plus continuous 3D cylinder specular highlight & crease shading.
        PageCurlGeometry.buildBackMesh(state, backMeshBuffer)?.let { backMesh ->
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
            buildScreenPath(state, peeledPoly, fallbackClipPath)
            canvas.save()
            canvas.clipPath(fallbackClipPath)
            canvas.drawRect(0f, 0f, w, state.viewHeight, underShadowPaint)
            canvas.restore()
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
}
