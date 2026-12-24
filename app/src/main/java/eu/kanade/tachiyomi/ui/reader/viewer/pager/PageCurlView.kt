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

/**
 * Hardware-accelerated Canvas view that renders a realistic Google Play Books–style 3D page curl
 * over the reader's [Pager] during interactive drags and animated page turns.
 *
 * Sitting inside the same container as [Pager] lets this view automatically inherit the reader's
 * hardware layer color filters (grayscale / inverted colors) from `ReaderActivity`.
 */
class PageCurlView(context: Context) : View(context) {

    private var frontBitmap: Bitmap? = null
    private var underBitmap: Bitmap? = null
    private var frontShader: BitmapShader? = null
    private var underPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    private val frontMeshPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val backMeshPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val backPaperTintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val underShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frontShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgeLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.25f
        color = Color.argb(48, 0, 0, 0)
    }

    private val fallbackClipPath = Path()
    private val fallbackMatrix = Matrix()
    private val fallbackShaderMatrix = Matrix()

    private var curlState: CurlState? = null
    private var paperTintColor: Int = Color.argb(208, 245, 242, 235)
    private var isDarkPaper: Boolean = false

    private val useVertexMesh = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    init {
        isClickable = false
        isFocusable = false
        visibility = GONE
        configureShadingGradients(isDark = false)
    }

    /**
     * Adapts the translucent backside paper tint and cylinder highlights to the active reader theme
     * so dark/black backgrounds never flash stark white while light themes look like printed paper.
     */
    fun setReaderTheme(theme: Int) {
        when (theme) {
            // White background
            0 -> {
                isDarkPaper = false
                paperTintColor = Color.argb(208, 246, 243, 236)
            }
            // Gray background
            2 -> {
                isDarkPaper = false
                paperTintColor = Color.argb(206, 138, 138, 140)
            }
            // Black background (default) or Automatic
            else -> {
                isDarkPaper = true
                paperTintColor = Color.argb(212, 32, 32, 36)
            }
        }
        backPaperTintPaint.color = paperTintColor
        configureShadingGradients(isDarkPaper)
    }

    private fun configureShadingGradients(isDark: Boolean) {
        // Cast shadow falling from the lifted fold onto the exposed under page.
        underShadowPaint.shader = LinearGradient(
            0f,
            0f,
            1f,
            0f,
            intArrayOf(
                Color.argb(115, 0, 0, 0),
                Color.argb(58, 0, 0, 0),
                Color.argb(18, 0, 0, 0),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.28f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Subtle darkening on the front page as it curves upward toward the cylinder crest.
        frontShadePaint.shader = LinearGradient(
            0f,
            0f,
            1f,
            0f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Color.argb(24, 0, 0, 0),
                Color.argb(66, 0, 0, 0),
            ),
            floatArrayOf(0f, 0.25f, 0.7f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Cylinder specular sheen + crease shadow across the curved back edge and flat flap.
        val highlightColor = if (isDark) {
            Color.argb(42, 255, 255, 255)
        } else {
            Color.argb(92, 255, 255, 255)
        }
        backShadePaint.shader = LinearGradient(
            0f,
            0f,
            1f,
            0f,
            intArrayOf(
                Color.argb(62, 0, 0, 0),
                highlightColor,
                Color.argb(44, 0, 0, 0),
                Color.argb(18, 0, 0, 0),
                Color.argb(8, 0, 0, 0),
            ),
            floatArrayOf(0f, 0.19f, 0.48f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )

        edgeLinePaint.color = if (isDark) Color.argb(40, 255, 255, 255) else Color.argb(36, 0, 0, 0)
    }

    /**
     * Ensures reusable offscreen snapshot buffers exist for `(width, height)`.
     * Returns `(frontBitmap, underBitmap)` or null if dimensions are invalid or allocation fails.
     */
    fun obtainSnapshotBuffers(w: Int, h: Int): Pair<Bitmap, Bitmap>? {
        if (w <= 0 || h <= 0) return null
        val currentFront = frontBitmap
        val currentUnder = underBitmap
        if (currentFront != null &&
            currentUnder != null &&
            !currentFront.isRecycled &&
            !currentUnder.isRecycled &&
            currentFront.width == w &&
            currentFront.height == h
        ) {
            return currentFront to currentUnder
        }
        recycleBuffers()
        return try {
            val front = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val under = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            frontBitmap = front
            underBitmap = under
            val shader = BitmapShader(front, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            frontShader = shader
            frontMeshPaint.shader = shader
            backMeshPaint.shader = shader
            front to under
        } catch (_: OutOfMemoryError) {
            recycleBuffers()
            null
        }
    }

    /**
     * Updates the current curl frame and triggers a redraw.
     */
    fun updateCurl(state: CurlState) {
        curlState = state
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
        visibility = GONE
    }

    /**
     * Frees the snapshot bitmaps when the viewer is destroyed.
     */
    fun recycleBuffers() {
        frontShader = null
        frontMeshPaint.shader = null
        backMeshPaint.shader = null
        frontBitmap?.let { if (!it.isRecycled) it.recycle() }
        underBitmap?.let { if (!it.isRecycled) it.recycle() }
        frontBitmap = null
        underBitmap = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        curlState = null
        recycleBuffers()
    }

    override fun onDraw(canvas: Canvas) {
        val state = curlState ?: return
        val front = frontBitmap ?: return
        val under = underBitmap ?: return
        if (front.isRecycled || under.isRecycled) return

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
            drawFoldFallback(canvas, state, front)
        }
    }

    private fun drawCylinderMesh(canvas: Canvas, state: CurlState) {
        // 1. Cast shadow onto the exposed under page along the curved crest.
        PageCurlGeometry.buildUnderShadowMesh(state)?.let { shadowMesh ->
            val shadowFade = kotlin.math.sin(Math.PI.toFloat() * state.progress).coerceIn(0f, 1f)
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

        // 2. Front sheet: flat region + front-facing cylinder bend (0..π/2).
        PageCurlGeometry.buildFrontMesh(state)?.let { frontMesh ->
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
            if (state.radius > 0.5f) {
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
            }
        }

        // 3. Back sheet: back-facing cylinder curve (π/2..π) + flat upside-down flap.
        PageCurlGeometry.buildBackMesh(state)?.let { backMesh ->
            // Mirrored front page texture (bleeds subtly through paper backing)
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
            // Translucent paper tint over the mirrored image
            canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES,
                backMesh.vertCount * 2,
                backMesh.verts,
                0,
                null,
                0,
                null,
                0,
                backMesh.indices,
                0,
                backMesh.indexCount,
                backPaperTintPaint,
            )
            // 3D cylinder highlight + crease shadow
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
        }
    }

    /**
     * Polygon-clipped fold + reflection fallback for Android 8.0–8.1 (API 26–27) where
     * `Canvas.drawVertices` is not hardware-accelerated.
     */
    private fun drawFoldFallback(canvas: Canvas, state: CurlState, front: Bitmap) {
        val w = state.viewWidth
        val shadowLen = (state.canonicalWidth * 0.09f).coerceAtLeast(24f)

        // Under-page shadow aligned to fold normal in screen space
        val p0 = toScreen(state, state.foldX, state.foldY)
        val p1 = toScreen(state, state.foldX + state.nx * shadowLen, state.foldY + state.ny * shadowLen)
        val dx = p1.x - p0.x
        val dy = p1.y - p0.y
        val len = kotlin.math.hypot(dx, dy).coerceAtLeast(1f)
        val angle = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).toFloat()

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

        // Flat unpeeled front page region
        val frontPoly = PageCurlGeometry.clipPagePolygon(state, keepPeeledSide = false)
        if (frontPoly.size >= 3) {
            buildScreenPath(state, frontPoly, fallbackClipPath)
            canvas.save()
            canvas.clipPath(fallbackClipPath)
            canvas.drawBitmap(front, 0f, 0f, underPaint)
            canvas.restore()
        }

        // Reflected backside polygon with paper tint and crease shadow
        if (peeledPoly.size >= 3) {
            val reflected = peeledPoly.map { PageCurlGeometry.reflectCanonicalPoint(state, it) }
            buildScreenPath(state, reflected, fallbackClipPath)

            // Build screen-space reflection matrix from 3 non-collinear canonical points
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
            canvas.drawBitmap(front, 0f, 0f, underPaint)
            canvas.restore()

            canvas.drawPath(fallbackClipPath, backPaperTintPaint)
            canvas.drawPath(fallbackClipPath, edgeLinePaint)
        }

        // Reset local matrix so vertex-mesh shaders stay in 0..1 space if ever reused.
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
