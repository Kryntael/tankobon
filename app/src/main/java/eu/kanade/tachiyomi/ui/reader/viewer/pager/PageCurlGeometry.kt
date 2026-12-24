package eu.kanade.tachiyomi.ui.reader.viewer.pager

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Axis and spine orientation for page curl rendering.
 *
 * All curl math runs in a canonical coordinate space of size ([CurlDimensions.w], [CurlDimensions.h])
 * where the book spine is fixed at `x = 0` and the free outer edge sits at `x = w`.
 */
enum class CurlMode {
    /** Spine on left edge; page peels from right edge toward left (L2R pager). */
    RIGHT_TO_LEFT,

    /** Spine on right edge; page peels from left edge toward right (R2L manga pager). */
    LEFT_TO_RIGHT,

    /** Spine on top edge; page peels from bottom edge toward top (Vertical pager). */
    BOTTOM_TO_TOP,
}

data class CurlPoint(val x: Float, val y: Float)

data class CurlDimensions(val w: Float, val h: Float)

/**
 * Computed fold geometry in canonical space for a single animation frame.
 *
 * For any canonical point `P`, its signed distance perpendicular to the fold line is
 * `u = (P.x - foldX) * nx + (P.y - foldY) * ny`.
 * - `u <= 0`: flat unpeeled front region
 * - `0 < u <= uCrest`: front-facing cylinder bend (`0..π/2`)
 * - `uCrest < u <= uEnd`: back-facing cylinder bend (`π/2..π`)
 * - `u > uEnd`: flat upside-down backside flap floating above the page
 */
data class CurlState(
    val mode: CurlMode,
    val viewWidth: Float,
    val viewHeight: Float,
    val canonicalWidth: Float,
    val canonicalHeight: Float,
    val anchorY: Float,
    val touchX: Float,
    val touchY: Float,
    val foldX: Float,
    val foldY: Float,
    val nx: Float,
    val ny: Float,
    val tx: Float,
    val ty: Float,
    val uMin: Float,
    val uMax: Float,
    val radius: Float,
    val uCrest: Float,
    val uEnd: Float,
    val cameraDistance: Float,
    val progress: Float,
)

/**
 * Pre-indexed triangle mesh buffers suitable for Android `Canvas.drawVertices`.
 *
 * - [verts] holds screen-space `(x, y)` pairs (`vertCount * 2` floats used).
 * - [texs] holds screen-space source bitmap `(x, y)` pairs (`vertCount * 2` floats used).
 * - [shadeCoords] holds normalized gradient coordinates `(uNorm, 0)` (`vertCount * 2` floats used)
 *   for continuous cylinder lighting and crease shadows across the exact curved silhouette.
 */
data class CurlMesh(
    val verts: FloatArray,
    val texs: FloatArray,
    val shadeCoords: FloatArray,
    val indices: ShortArray,
    val vertCount: Int,
    val indexCount: Int,
)

/**
 * Reusable mesh buffer pool owned by [PageCurlView] to eliminate per-frame array allocations
 * during 60/120 Hz interactive curls.
 */
class CurlMeshBuffer {
    var verts: FloatArray = FloatArray(0)
        private set
    var texs: FloatArray = FloatArray(0)
        private set
    var shadeCoords: FloatArray = FloatArray(0)
        private set
    var indices: ShortArray = ShortArray(0)
        private set
    internal val uStopScratch = ArrayList<Float>(32)

    fun ensureCapacity(vertCount: Int, indexCount: Int) {
        val floatsNeeded = vertCount * 2
        if (verts.size < floatsNeeded) {
            verts = FloatArray(floatsNeeded)
            texs = FloatArray(floatsNeeded)
            shadeCoords = FloatArray(floatsNeeded)
        }
        if (indices.size < indexCount) {
            indices = ShortArray(indexCount)
        }
    }

    fun toMesh(vertCount: Int, indexCount: Int): CurlMesh {
        return CurlMesh(
            verts = verts,
            texs = texs,
            shadeCoords = shadeCoords,
            indices = indices,
            vertCount = vertCount,
            indexCount = indexCount,
        )
    }
}

/**
 * Pure Kotlin geometry and 3D cylinder projection math for Google Play Books–style page curls.
 */
object PageCurlGeometry {

    private const val MIN_CURL_OFFSET = 0.5f
    private const val EPSILON = 1e-5f
    private const val PI_F = PI.toFloat()
    private const val HALF_PI_F = (PI / 2.0).toFloat()
    private const val CAMERA_DISTANCE_MULTIPLIER = 3.0f
    private const val MAX_RADIUS_FRACTION = 0.088f
    private const val MAX_CYLINDER_SEGMENTS = 24
    private const val MAX_FLAT_SEGMENTS = 2
    private const val MAX_TANGENT_SEGMENTS = 16
    private val SHADOW_U_COUNT = 6
    private val FLAP_SHADOW_U_COUNT = 40

    fun canonicalDimensions(mode: CurlMode, viewW: Float, viewH: Float): CurlDimensions {
        return when (mode) {
            CurlMode.RIGHT_TO_LEFT, CurlMode.LEFT_TO_RIGHT -> CurlDimensions(viewW, viewH)
            CurlMode.BOTTOM_TO_TOP -> CurlDimensions(viewH, viewW)
        }
    }

    fun toCanonicalX(mode: CurlMode, viewW: Float, sx: Float, sy: Float): Float {
        return when (mode) {
            CurlMode.RIGHT_TO_LEFT -> sx
            CurlMode.LEFT_TO_RIGHT -> viewW - sx
            CurlMode.BOTTOM_TO_TOP -> sy
        }
    }

    fun toCanonicalY(mode: CurlMode, viewW: Float, sx: Float, sy: Float): Float {
        return when (mode) {
            CurlMode.RIGHT_TO_LEFT -> sy
            CurlMode.LEFT_TO_RIGHT -> sy
            CurlMode.BOTTOM_TO_TOP -> sx
        }
    }

    fun fromCanonicalX(mode: CurlMode, viewW: Float, cx: Float, cy: Float): Float {
        return when (mode) {
            CurlMode.RIGHT_TO_LEFT -> cx
            CurlMode.LEFT_TO_RIGHT -> viewW - cx
            CurlMode.BOTTOM_TO_TOP -> cy
        }
    }

    fun fromCanonicalY(mode: CurlMode, cx: Float, cy: Float): Float {
        return when (mode) {
            CurlMode.RIGHT_TO_LEFT -> cy
            CurlMode.LEFT_TO_RIGHT -> cy
            CurlMode.BOTTOM_TO_TOP -> cx
        }
    }

    /**
     * Computes a clamped [CurlState] in canonical space from a screen-space finger position.
     *
     * @param anchorYCanonical The canonical Y coordinate (`0` for top corner, `canonicalH` for bottom corner)
     * that stays pinned along the spine edge.
     */
    fun computeStateFromScreen(
        mode: CurlMode,
        viewW: Float,
        viewH: Float,
        screenTouchX: Float,
        screenTouchY: Float,
        anchorYCanonical: Float,
    ): CurlState {
        val cx = toCanonicalX(mode, viewW, screenTouchX, screenTouchY)
        val cy = toCanonicalY(mode, viewW, screenTouchX, screenTouchY)
        return computeState(mode, viewW, viewH, cx, cy, anchorYCanonical)
    }

    /**
     * Computes a clamped [CurlState] from a canonical touch position `(rawTx, rawTy)`.
     *
     * Applies both circle constraints from the spine corners `(0, anchorY)` and `(0, h - anchorY)`
     * so the page never tears away from or stretches past the binding.
     */
    fun computeState(
        mode: CurlMode,
        viewW: Float,
        viewH: Float,
        rawTx: Float,
        rawTy: Float,
        anchorY: Float,
    ): CurlState {
        val dims = canonicalDimensions(mode, viewW, viewH)
        val w = max(dims.w, 1f)
        val h = max(dims.h, 1f)
        val clampedAnchorY = anchorY.coerceIn(0f, h)

        var tx = rawTx.coerceAtMost(w - MIN_CURL_OFFSET)
        var ty = rawTy

        // Primary spine constraint: pulled corner cannot move farther than W from (0, anchorY).
        val dyAnchor = ty - clampedAnchorY
        val distAnchor = hypot(tx, dyAnchor)
        if (distAnchor > w) {
            val scale = w / distAnchor
            tx *= scale
            ty = clampedAnchorY + dyAnchor * scale
        }

        // Secondary spine constraint: opposite free corner must stay within diagonal distance.
        val oppY = h - clampedAnchorY
        val diag = hypot(w, h)
        val distOpp = hypot(tx, ty - oppY)
        if (distOpp > diag) {
            val maxDy = sqrt(max(diag * diag - tx * tx, 0f))
            ty = if (ty < oppY) oppY - maxDy else oppY + maxDy
        }

        // Perpendicular bisector between anchor corner A=(w, clampedAnchorY) and finger T=(tx, ty).
        var dx = w - tx
        var dy = clampedAnchorY - ty
        var dist = hypot(dx, dy)
        if (dist < MIN_CURL_OFFSET) {
            dx = MIN_CURL_OFFSET
            dy = 0f
            dist = MIN_CURL_OFFSET
            tx = w - MIN_CURL_OFFSET
            ty = clampedAnchorY
        }

        // Ensure normal always points predominantly toward the peeled edge (x > 0).
        if (dx < EPSILON) {
            dx = EPSILON
            dist = hypot(dx, dy)
        }

        val nx = dx / dist
        val ny = dy / dist
        // Tangent orthogonal to normal
        val tanX = -ny
        val tanY = nx

        // Raw fold midpoint between A and T
        val rawFoldX = (w + tx) * 0.5f
        val rawFoldY = (clampedAnchorY + ty) * 0.5f

        val progress = ((w - tx) / (2f * w)).coerceIn(0f, 1f)

        // Compute corner signed distances relative to the raw fold line
        var rawUMax = Float.NEGATIVE_INFINITY
        for (i in 0..3) {
            val cx = if (i == 0 || i == 3) 0f else w
            val cy = if (i < 2) 0f else h
            val u = (cx - rawFoldX) * nx + (cy - rawFoldY) * ny
            if (u > rawUMax) rawUMax = u
        }

        // Smooth bell-shaped cylinder radius: 0 at rest, peaks mid-turn, 0 at completion.
        val maxRadius = min(w, h) * MAX_RADIUS_FRACTION
        val baseRadius = maxRadius * sin(PI_F * progress)
        // Limit radius when the fold barely started peeling so the lip wraps tightly around the finger.
        val peelLimitedRadius = if (rawUMax > 0f) rawUMax / (PI_F * 0.55f) else 0f
        val radius = min(baseRadius, peelLimitedRadius).coerceAtLeast(0f)

        // Shift fold line slightly toward the spine by π*R/2 so the tip still tracks the finger 1:1.
        // Clamp shift near progress=0 so the flat side does not jump off the screen.
        val idealShift = -HALF_PI_F * radius
        val foldX = rawFoldX + idealShift * nx
        val foldY = rawFoldY + idealShift * ny

        // Recompute uMin/uMax relative to the shifted fold line
        var uMin = Float.POSITIVE_INFINITY
        var uMax = Float.NEGATIVE_INFINITY
        for (i in 0..3) {
            val cx = if (i == 0 || i == 3) 0f else w
            val cy = if (i < 2) 0f else h
            val u = (cx - foldX) * nx + (cy - foldY) * ny
            if (u < uMin) uMin = u
            if (u > uMax) uMax = u
        }

        val uCrest = HALF_PI_F * radius
        val uEnd = PI_F * radius
        val cameraDistance = max(w, h) * CAMERA_DISTANCE_MULTIPLIER

        return CurlState(
            mode = mode,
            viewWidth = viewW,
            viewHeight = viewH,
            canonicalWidth = w,
            canonicalHeight = h,
            anchorY = clampedAnchorY,
            touchX = tx,
            touchY = ty,
            foldX = foldX,
            foldY = foldY,
            nx = nx,
            ny = ny,
            tx = tanX,
            ty = tanY,
            uMin = uMin,
            uMax = uMax,
            radius = radius,
            uCrest = uCrest,
            uEnd = uEnd,
            cameraDistance = cameraDistance,
            progress = progress,
        )
    }

    /**
     * Generates a smooth, slightly tilted canonical finger position for tap/key-initiated turns.
     *
     * Starting slightly below/above center mimics lifting a real book corner with a thumb,
     * then smoothly flattens straight across the spine at completion.
     */
    fun computeTapTouchPoint(
        mode: CurlMode,
        viewW: Float,
        viewH: Float,
        progress: Float,
        useBottomCorner: Boolean = true,
    ): CurlPoint {
        val dims = canonicalDimensions(mode, viewW, viewH)
        val w = dims.w
        val h = dims.h
        val t = progress.coerceIn(0f, 1f)
        val tx = w * (1f - 2f * t)
        val anchorY = if (useBottomCorner) h else 0f
        // Subtle vertical lift that peaks early-to-mid turn and returns cleanly to anchorY at t=1.
        val lift = sin(PI_F * t) * h * 0.11f
        val ty = if (useBottomCorner) anchorY - lift else anchorY + lift
        return CurlPoint(tx, ty)
    }

    /**
     * Evaluates an exact critically damped spring from position [start] with velocity [velocity]
     * (in units/second) toward [target] at elapsed time [elapsedSeconds].
     *
     * Produces true momentum-preserving deceleration with zero overshoot and zero external deps.
     */
    fun evalCriticallyDampedSpring(
        start: Float,
        target: Float,
        velocity: Float,
        elapsedSeconds: Float,
        omega: Float = 11.5f,
    ): Float {
        if (elapsedSeconds <= 0f) return start
        val d = start - target
        val decay = exp(-omega * elapsedSeconds)
        return target + (d + (velocity + omega * d) * elapsedSeconds) * decay
    }

    /**
     * Projects a canonical point `(u, v)` onto screen space using the half-cylinder + perspective model.
     */
    fun projectToScreen(
        state: CurlState,
        u: Float,
        v: Float,
    ): CurlPoint {
        val (uPrime, z) = warpNormalCoord(u, state.radius, state.uCrest, state.uEnd)
        val px = state.foldX + uPrime * state.nx + v * state.tx
        val py = state.foldY + uPrime * state.ny + v * state.ty

        val halfW = state.canonicalWidth * 0.5f
        val halfH = state.canonicalHeight * 0.5f
        val denom = max(state.cameraDistance - z, state.cameraDistance * 0.25f)
        val scale = state.cameraDistance / denom

        val cx = halfW + (px - halfW) * scale
        val cy = halfH + (py - halfH) * scale
        return CurlPoint(
            x = fromCanonicalX(state.mode, state.viewWidth, cx, cy),
            y = fromCanonicalY(state.mode, cx, cy),
        )
    }

    /**
     * Maps signed normal distance `u` into warped normal distance `u'` and elevation `z` off the page.
     *
     * C1-continuous across both `u = 0` (flat → cylinder) and `u = π*R` (cylinder → flat backside).
     */
    internal fun warpNormalCoord(u: Float, radius: Float, uCrest: Float, uEnd: Float): CurlPoint {
        if (radius <= EPSILON) {
            return if (u <= 0f) {
                CurlPoint(u, 0f)
            } else {
                CurlPoint(-u, 0f)
            }
        }
        return when {
            u <= 0f -> CurlPoint(u, 0f)
            u < uEnd -> {
                val theta = u / radius
                CurlPoint(
                    x = radius * sin(theta),
                    y = radius * (1f - cos(theta)),
                )
            }
            else -> CurlPoint(
                x = -(u - uEnd),
                y = 2f * radius,
            )
        }
    }

    /**
     * Intersects the line `P(v) = (ox + v * tx, oy + v * ty)` with rectangle `[0, w] × [0, h]`.
     * Returns `floatArrayOf(vMin, vMax)` or `null` if the line does not intersect the rectangle.
     */
    fun intersectLineWithRect(
        ox: Float,
        oy: Float,
        tx: Float,
        ty: Float,
        w: Float,
        h: Float,
    ): FloatArray? {
        var vMin = Float.NEGATIVE_INFINITY
        var vMax = Float.POSITIVE_INFINITY

        if (abs(tx) < EPSILON) {
            if (ox < -EPSILON || ox > w + EPSILON) return null
        } else {
            val t0 = (0f - ox) / tx
            val t1 = (w - ox) / tx
            vMin = max(vMin, min(t0, t1))
            vMax = min(vMax, max(t0, t1))
        }

        if (abs(ty) < EPSILON) {
            if (oy < -EPSILON || oy > h + EPSILON) return null
        } else {
            val t0 = (0f - oy) / ty
            val t1 = (h - oy) / ty
            vMin = max(vMin, min(t0, t1))
            vMax = min(vMax, max(t0, t1))
        }

        if (vMax < vMin - EPSILON) return null
        return floatArrayOf(vMin, max(vMin, vMax))
    }

    /**
     * Builds the front-facing mesh covering `u ∈ [uMin, min(uCrest, uMax)]`.
     *
     * Shade coordinate `uNorm` maps:
     * - `u <= 0` → `0f` (flat page, no shading)
     * - `u == uCrest` → `1f` (peak of cylinder bend)
     */
    fun buildFrontMesh(state: CurlState, buffer: CurlMeshBuffer? = null): CurlMesh? {
        val uStart = state.uMin
        val uStop = min(state.uCrest, state.uMax)
        if (uStop - uStart <= EPSILON) return null

        val uStops = buildUStops(state, uStart, uStop, isFront = true)
        return buildStripMesh(state, uStops, buffer) { u ->
            if (state.uCrest <= EPSILON || u <= 0f) {
                0f
            } else {
                (u / state.uCrest).coerceIn(0f, 1f)
            }
        }
    }

    /**
     * Builds the back-facing mesh covering `u ∈ [max(uCrest, uMin), uMax]`.
     *
     * Shade coordinate `uNorm` maps:
     * - `u == uCrest` → `0f` (just turning over the crest)
     * - `u == uEnd` → `0.5f` (transition from cylinder curve to flat backside)
     * - `u > uEnd` → `0.5f..1f` (flat upside-down backside flap)
     */
    fun buildBackMesh(state: CurlState, buffer: CurlMeshBuffer? = null): CurlMesh? {
        val uStart = max(state.uCrest, state.uMin)
        val uStop = state.uMax
        if (uStop - uStart <= EPSILON) return null

        val uStops = buildUStops(state, uStart, uStop, isFront = false)
        return buildStripMesh(state, uStops, buffer) { u ->
            val cylinderSpan = state.uEnd - state.uCrest
            when {
                cylinderSpan > EPSILON && u <= state.uEnd -> {
                    ((u - state.uCrest) / cylinderSpan * 0.5f).coerceIn(0f, 0.5f)
                }
                else -> {
                    val flatSpan = max(state.uMax - state.uEnd, 1f)
                    (0.5f + ((u - state.uEnd) / flatSpan) * 0.5f).coerceIn(0.5f, 1f)
                }
            }
        }
    }

    /**
     * Builds a soft cast-shadow ribbon extending from the cylinder crest onto the exposed `under`
     * page with uniform flat-plane projection (no asymmetric shear seam).
     */
    fun buildUnderShadowMesh(state: CurlState, buffer: CurlMeshBuffer? = null): CurlMesh? {
        val bell = sin(PI_F * state.progress).coerceIn(0f, 1f)
        if (bell <= 0.01f) return null
        val shadowWidth = max(state.radius * 2.2f, state.canonicalWidth * 0.055f) * bell
        if (shadowWidth <= 1f) return null

        val uAnchorStart = state.uCrest
        val uAnchorEnd = min(state.uMax + shadowWidth * 0.15f, state.uCrest + shadowWidth)
        if (uAnchorEnd - uAnchorStart <= EPSILON) return null

        // Base span along the flat page: from the projected crest (u' = radius) outward along +n.
        val flatStart = state.radius
        val uSpan = uAnchorEnd - uAnchorStart
        val cols = SHADOW_U_COUNT
        val rows = 2
        val maxVerts = cols * rows
        val maxIndices = (cols - 1) * (rows - 1) * 6
        val verts: FloatArray
        val texs: FloatArray
        val shade: FloatArray
        val indices: ShortArray
        if (buffer != null) {
            buffer.ensureCapacity(maxVerts, maxIndices)
            verts = buffer.verts
            texs = buffer.texs
            shade = buffer.shadeCoords
            indices = buffer.indices
        } else {
            verts = FloatArray(maxVerts * 2)
            texs = FloatArray(maxVerts * 2)
            shade = FloatArray(maxVerts * 2)
            indices = ShortArray(maxIndices)
        }

        val w = state.canonicalWidth
        val h = state.canonicalHeight
        val halfW = w * 0.5f
        val halfH = h * 0.5f
        val denom = max(state.cameraDistance - state.radius, state.cameraDistance * 0.25f)
        val crestScale = state.cameraDistance / denom

        var validCols = 0
        for (i in 0 until cols) {
            val f = i.toFloat() / (cols - 1)
            val uSample = uAnchorStart + uSpan * f
            val uRef = min(uSample, state.uMax)
            val ox = state.foldX + uRef * state.nx
            val oy = state.foldY + uRef * state.ny
            val interval = intersectLineWithRect(ox, oy, state.tx, state.ty, w, h) ?: continue
            val vMin = interval[0]
            val vMax = interval[1]
            // Smoothly blend elevation scale from crestScale (at the lip) down to 1.0 (flat under page).
            val scale = crestScale + (1f - crestScale) * f
            val uFlat = flatStart + uSpan * f
            for (j in 0 until rows) {
                val v = if (j == 0) vMin else vMax
                val px = state.foldX + uFlat * state.nx + v * state.tx
                val py = state.foldY + uFlat * state.ny + v * state.ty
                val cx = halfW + (px - halfW) * scale
                val cy = halfH + (py - halfH) * scale
                val sx = fromCanonicalX(state.mode, state.viewWidth, cx, cy)
                val sy = fromCanonicalY(state.mode, cx, cy)
                val vi = (validCols * rows + j) * 2
                verts[vi] = sx
                verts[vi + 1] = sy
                texs[vi] = sx
                texs[vi + 1] = sy
                shade[vi] = f
                shade[vi + 1] = 0f
            }
            validCols++
        }

        if (validCols < 2) return null
        val indexCount = fillGridIndices(validCols, rows, indices)
        return buffer?.toMesh(validCols * rows, indexCount) ?: CurlMesh(
            verts = verts,
            texs = texs,
            shadeCoords = shade,
            indices = indices,
            vertCount = validCols * rows,
            indexCount = indexCount,
        )
    }

    /**
     * Builds a subtle ambient drop shadow cast by the curled-over flat backside flap onto the
     * underlying flat front page/under page region to the spine side of the leading edge.
     */
    fun buildFlapShadowMesh(state: CurlState, buffer: CurlMeshBuffer? = null): CurlMesh? {
        if (state.uMax <= state.uEnd + 1f) return null
        val bell = sin(PI_F * state.progress).coerceIn(0f, 1f)
        if (bell <= 0.05f) return null
        val shadowWidth = max(state.radius * 1.1f, state.canonicalWidth * 0.035f) * bell
        if (shadowWidth <= 1f) return null

        val w = state.canonicalWidth
        val h = state.canonicalHeight
        // Sample slightly inside uMax so tilted corner peels never miss due to float rounding and
        // project a full-width shadow ribbon from the leading flat flap edge toward the spine (-n).
        val flapSpan = state.uMax - state.uEnd
        val uSample = state.uEnd + flapSpan * 0.85f
        val oxEdge = state.foldX + uSample * state.nx
        val oyEdge = state.foldY + uSample * state.ny
        val interval = intersectLineWithRect(oxEdge, oyEdge, state.tx, state.ty, w, h) ?: return null
        val vMin = interval[0]
        val vMax = interval[1]
        if (vMax - vMin <= 1f) return null

        val edgeUPrime = -(uSample - state.uEnd)
        val cols = FLAP_SHADOW_U_COUNT
        val rows = 2
        val maxVerts = cols * rows
        val maxIndices = (cols - 1) * (rows - 1) * 6
        val verts: FloatArray
        val texs: FloatArray
        val shade: FloatArray
        val indices: ShortArray
        if (buffer != null) {
            buffer.ensureCapacity(maxVerts, maxIndices)
            verts = buffer.verts
            texs = buffer.texs
            shade = buffer.shadeCoords
            indices = buffer.indices
        } else {
            verts = FloatArray(maxVerts * 2)
            texs = FloatArray(maxVerts * 2)
            shade = FloatArray(maxVerts * 2)
            indices = ShortArray(maxIndices)
        }

        for (i in 0 until cols) {
            val f = i.toFloat() / (cols - 1)
            val uPrime = edgeUPrime - shadowWidth * f
            for (j in 0 until rows) {
                val v = if (j == 0) vMin else vMax
                val cx = state.foldX + uPrime * state.nx + v * state.tx
                val cy = state.foldY + uPrime * state.ny + v * state.ty
                val sx = fromCanonicalX(state.mode, state.viewWidth, cx, cy)
                val sy = fromCanonicalY(state.mode, cx, cy)
                val vi = (i * rows + j) * 2
                verts[vi] = sx
                verts[vi + 1] = sy
                texs[vi] = sx
                texs[vi + 1] = sy
                shade[vi] = f
                shade[vi + 1] = 0f
            }
        }

        val indexCount = fillGridIndices(cols, rows, indices)
        return buffer?.toMesh(cols * rows, indexCount) ?: CurlMesh(
            verts = verts,
            texs = texs,
            shadeCoords = shade,
            indices = indices,
            vertCount = cols * rows,
            indexCount = indexCount,
        )
    }

    /**
     * Clips the canonical page rectangle `[0, w] × [0, h]` against the fold line half-plane.
     * Used for the API 26–27 `clipPath` fallback where `Canvas.drawVertices` is not HW-accelerated.
     */
    fun clipPagePolygon(state: CurlState, keepPeeledSide: Boolean): List<CurlPoint> {
        val w = state.canonicalWidth
        val h = state.canonicalHeight
        val input = listOf(
            CurlPoint(0f, 0f),
            CurlPoint(w, 0f),
            CurlPoint(w, h),
            CurlPoint(0f, h),
        )
        val output = mutableListOf<CurlPoint>()
        val sign = if (keepPeeledSide) 1f else -1f

        for (i in input.indices) {
            val curr = input[i]
            val prev = input[(i + input.size - 1) % input.size]
            val currD = ((curr.x - state.foldX) * state.nx + (curr.y - state.foldY) * state.ny) * sign
            val prevD = ((prev.x - state.foldX) * state.nx + (prev.y - state.foldY) * state.ny) * sign
            val currIn = currD >= -EPSILON
            val prevIn = prevD >= -EPSILON

            if (currIn) {
                if (!prevIn) {
                    val t = prevD / (prevD - currD)
                    output.add(CurlPoint(prev.x + t * (curr.x - prev.x), prev.y + t * (curr.y - prev.y)))
                }
                output.add(curr)
            } else if (prevIn) {
                val t = prevD / (prevD - currD)
                output.add(CurlPoint(prev.x + t * (curr.x - prev.x), prev.y + t * (curr.y - prev.y)))
            }
        }
        return output
    }

    /**
     * Reflects a canonical point across the fold line (used for the API 26–27 fallback).
     */
    fun reflectCanonicalPoint(state: CurlState, p: CurlPoint): CurlPoint {
        val d = (p.x - state.foldX) * state.nx + (p.y - state.foldY) * state.ny
        return CurlPoint(p.x - 2f * d * state.nx, p.y - 2f * d * state.ny)
    }

    private fun buildUStops(
        state: CurlState,
        uStart: Float,
        uStop: Float,
        isFront: Boolean,
    ): FloatArray {
        val raw = mutableListOf<Float>()
        raw.add(uStart)
        raw.add(uStop)

        // Include exact page corner u-coordinates so page corners stay crisp and unclipped.
        val w = state.canonicalWidth
        val h = state.canonicalHeight
        for (i in 0..3) {
            val cx = if (i == 0 || i == 3) 0f else w
            val cy = if (i < 2) 0f else h
            val u = (cx - state.foldX) * state.nx + (cy - state.foldY) * state.ny
            if (u > uStart + EPSILON && u < uStop - EPSILON) {
                raw.add(u)
            }
        }

        if (isFront) {
            // Flat region up to 0
            if (uStart < 0f) {
                val flatEnd = min(0f, uStop)
                for (k in 1..MAX_FLAT_SEGMENTS) {
                    val u = uStart + (flatEnd - uStart) * k / (MAX_FLAT_SEGMENTS + 1)
                    if (u > uStart + EPSILON && u < uStop - EPSILON) raw.add(u)
                }
                if (0f > uStart + EPSILON && 0f < uStop - EPSILON) raw.add(0f)
            }
            // Front cylinder curve (0..uCrest)
            val cylStart = max(0f, uStart)
            if (uStop > cylStart + EPSILON) {
                for (k in 1..MAX_CYLINDER_SEGMENTS) {
                    val u = cylStart + (uStop - cylStart) * k / (MAX_CYLINDER_SEGMENTS + 1)
                    raw.add(u)
                }
            }
        } else {
            // Back cylinder curve (uCrest..uEnd)
            val cylEnd = min(state.uEnd, uStop)
            if (cylEnd > uStart + EPSILON) {
                for (k in 1..MAX_CYLINDER_SEGMENTS) {
                    val u = uStart + (cylEnd - uStart) * k / (MAX_CYLINDER_SEGMENTS + 1)
                    raw.add(u)
                }
                if (cylEnd > uStart + EPSILON && cylEnd < uStop - EPSILON) raw.add(cylEnd)
            }
            // Flat backside flap (uEnd..uStop)
            if (uStop > state.uEnd + EPSILON) {
                val flatStart = max(state.uEnd, uStart)
                for (k in 1..MAX_FLAT_SEGMENTS) {
                    val u = flatStart + (uStop - flatStart) * k / (MAX_FLAT_SEGMENTS + 1)
                    raw.add(u)
                }
            }
        }

        raw.sort()
        val deduped = ArrayList<Float>(raw.size)
        for (value in raw) {
            if (deduped.isEmpty() || value - deduped.last() > EPSILON) {
                deduped.add(value)
            }
        }
        return deduped.toFloatArray()
    }

    private fun buildStripMesh(
        state: CurlState,
        uStops: FloatArray,
        buffer: CurlMeshBuffer? = null,
        shadeMapper: (Float) -> Float,
    ): CurlMesh? {
        if (uStops.size < 2) return null

        val w = state.canonicalWidth
        val h = state.canonicalHeight
        val cols = uStops.size
        val rows = MAX_TANGENT_SEGMENTS + 1
        val maxVerts = cols * rows
        val maxIndices = (cols - 1) * (rows - 1) * 6

        val verts: FloatArray
        val texs: FloatArray
        val shade: FloatArray
        val indices: ShortArray
        if (buffer != null) {
            buffer.ensureCapacity(maxVerts, maxIndices)
            verts = buffer.verts
            texs = buffer.texs
            shade = buffer.shadeCoords
            indices = buffer.indices
        } else {
            verts = FloatArray(maxVerts * 2)
            texs = FloatArray(maxVerts * 2)
            shade = FloatArray(maxVerts * 2)
            indices = ShortArray(maxIndices)
        }

        var validCols = 0
        for (i in 0 until cols) {
            val u = uStops[i]
            val ox = state.foldX + u * state.nx
            val oy = state.foldY + u * state.ny
            val interval = intersectLineWithRect(ox, oy, state.tx, state.ty, w, h) ?: continue
            val vMin = interval[0]
            val vMax = interval[1]
            val shadeU = shadeMapper(u)

            for (j in 0 until rows) {
                val f = j.toFloat() / (rows - 1)
                val v = vMin + (vMax - vMin) * f

                // Original bitmap coordinate in screen space
                val bxCanon = (ox + v * state.tx).coerceIn(0f, w)
                val byCanon = (oy + v * state.ty).coerceIn(0f, h)
                val texX = fromCanonicalX(state.mode, state.viewWidth, bxCanon, byCanon)
                val texY = fromCanonicalY(state.mode, bxCanon, byCanon)

                // Projected curved screen position
                val screenPt = projectToScreen(state, u, v)

                val vi = (validCols * rows + j) * 2
                verts[vi] = screenPt.x
                verts[vi + 1] = screenPt.y
                texs[vi] = texX
                texs[vi + 1] = texY
                shade[vi] = shadeU
                shade[vi + 1] = 0f
            }
            validCols++
        }

        if (validCols < 2) return null
        val indexCount = fillGridIndices(validCols, rows, indices)
        return buffer?.toMesh(validCols * rows, indexCount) ?: CurlMesh(
            verts = verts,
            texs = texs,
            shadeCoords = shade,
            indices = indices,
            vertCount = validCols * rows,
            indexCount = indexCount,
        )
    }

    private fun fillGridIndices(cols: Int, rows: Int, out: ShortArray): Int {
        var idx = 0
        for (i in 0 until cols - 1) {
            for (j in 0 until rows - 1) {
                val tl = (i * rows + j).toShort()
                val bl = (i * rows + j + 1).toShort()
                val tr = ((i + 1) * rows + j).toShort()
                val br = ((i + 1) * rows + j + 1).toShort()

                out[idx++] = tl
                out[idx++] = bl
                out[idx++] = tr

                out[idx++] = tr
                out[idx++] = bl
                out[idx++] = br
            }
        }
        return idx
    }
}
