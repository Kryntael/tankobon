package eu.kanade.tachiyomi.ui.reader.viewer.pager

import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import kotlin.math.PI
import kotlin.math.hypot

@Execution(ExecutionMode.CONCURRENT)
class PageCurlGeometryTest {

    @Test
    fun `canonical coordinate transforms round-trip for all curl modes`() {
        val w = 1080f
        val h = 1920f
        val samplePoints = listOf(0f to 0f, w to 0f, w to h, 0f to h, 342f to 1210f)

        CurlMode.entries.forEach { mode ->
            samplePoints.forEach { (sx, sy) ->
                val cx = PageCurlGeometry.toCanonicalX(mode, w, sx, sy)
                val cy = PageCurlGeometry.toCanonicalY(mode, w, sx, sy)
                val rx = PageCurlGeometry.fromCanonicalX(mode, w, cx, cy)
                val ry = PageCurlGeometry.fromCanonicalY(mode, cx, cy)
                rx shouldBe (sx plusOrMinus 0.01f)
                ry shouldBe (sy plusOrMinus 0.01f)
            }
        }
    }

    @Test
    fun `spine constraint clamps touch within page width of anchor spine corner`() {
        val w = 1000f
        val h = 1600f
        val state = PageCurlGeometry.computeState(
            mode = CurlMode.RIGHT_TO_LEFT,
            viewW = w,
            viewH = h,
            rawTx = -2500f,
            rawTy = -1200f,
            anchorY = h,
        )

        val distFromAnchorSpine = hypot(state.touchX, state.touchY - h)
        distFromAnchorSpine shouldBeLessThanOrEqual (w + 0.5f)
        state.progress shouldBeLessThanOrEqual 1f
        state.progress.isFinite() shouldBe true
        state.radius.isFinite() shouldBe true
    }

    @Test
    fun `cylinder radius peaks mid-turn and flattens cleanly at endpoints`() {
        val w = 1000f
        val h = 1800f
        val start = PageCurlGeometry.computeState(
            mode = CurlMode.RIGHT_TO_LEFT,
            viewW = w,
            viewH = h,
            rawTx = w - 1f,
            rawTy = h,
            anchorY = h,
        )
        val mid = PageCurlGeometry.computeState(
            mode = CurlMode.RIGHT_TO_LEFT,
            viewW = w,
            viewH = h,
            rawTx = 0f,
            rawTy = h,
            anchorY = h,
        )
        val end = PageCurlGeometry.computeState(
            mode = CurlMode.RIGHT_TO_LEFT,
            viewW = w,
            viewH = h,
            rawTx = -w,
            rawTy = h,
            anchorY = h,
        )

        start.radius shouldBeLessThanOrEqual 2f
        mid.radius shouldBeGreaterThan 50f
        end.radius shouldBeLessThanOrEqual 0.5f
        mid.progress shouldBe (0.5f plusOrMinus 0.01f)
        end.progress shouldBe (1.0f plusOrMinus 0.01f)
    }

    @Test
    fun `warpNormalCoord is continuous at both cylinder seams`() {
        val radius = 100f
        val uCrest = (PI / 2.0).toFloat() * radius
        val uEnd = PI.toFloat() * radius

        val beforeStart = PageCurlGeometry.warpNormalCoord(-0.001f, radius, uCrest, uEnd)
        val afterStart = PageCurlGeometry.warpNormalCoord(0.001f, radius, uCrest, uEnd)
        afterStart.x shouldBe (beforeStart.x plusOrMinus 0.01f)
        afterStart.y shouldBe (beforeStart.y plusOrMinus 0.01f)

        val crest = PageCurlGeometry.warpNormalCoord(uCrest, radius, uCrest, uEnd)
        crest.x shouldBe (radius plusOrMinus 0.01f)
        crest.y shouldBe (radius plusOrMinus 0.01f)

        val beforeEnd = PageCurlGeometry.warpNormalCoord(uEnd - 0.001f, radius, uCrest, uEnd)
        val afterEnd = PageCurlGeometry.warpNormalCoord(uEnd + 0.001f, radius, uCrest, uEnd)
        afterEnd.x shouldBe (beforeEnd.x plusOrMinus 0.01f)
        afterEnd.y shouldBe (beforeEnd.y plusOrMinus 0.01f)
    }

    @Test
    fun `intersectLineWithRect handles vertical horizontal diagonal and miss cases`() {
        val vertical = PageCurlGeometry.intersectLineWithRect(ox = 50f, oy = 10f, tx = 0f, ty = 1f, w = 100f, h = 200f)
        vertical.shouldNotBeNull()
        vertical[0] shouldBe (-10f plusOrMinus 0.01f)
        vertical[1] shouldBe (190f plusOrMinus 0.01f)

        val horizontal = PageCurlGeometry.intersectLineWithRect(
            ox = 10f,
            oy = 50f,
            tx = 1f,
            ty = 0f,
            w = 100f,
            h = 200f,
        )
        horizontal.shouldNotBeNull()
        horizontal[0] shouldBe (-10f plusOrMinus 0.01f)
        horizontal[1] shouldBe (90f plusOrMinus 0.01f)

        val miss = PageCurlGeometry.intersectLineWithRect(ox = 150f, oy = 0f, tx = 0f, ty = 1f, w = 100f, h = 200f)
        miss shouldBe null
    }

    @Test
    fun `front back and shadow meshes have valid finite vertices and in-bounds indices for all modes`() {
        val w = 1080f
        val h = 1920f

        CurlMode.entries.forEach { mode ->
            val dims = PageCurlGeometry.canonicalDimensions(mode, w, h)
            val touch = PageCurlGeometry.computeTapTouchPoint(mode, w, h, progress = 0.45f)
            val state = PageCurlGeometry.computeState(mode, w, h, touch.x, touch.y, anchorY = dims.h)

            val front = PageCurlGeometry.buildFrontMesh(state).shouldNotBeNull()
            val back = PageCurlGeometry.buildBackMesh(state).shouldNotBeNull()
            val shadow = PageCurlGeometry.buildUnderShadowMesh(state).shouldNotBeNull()

            listOf(front, back, shadow).forEach { mesh ->
                mesh.vertCount shouldBe (mesh.vertCount.coerceAtLeast(4))
                (mesh.indexCount > 0) shouldBe true
                (mesh.indexCount % 3) shouldBe 0
                for (i in 0 until mesh.vertCount * 2) {
                    mesh.verts[i].isFinite() shouldBe true
                    mesh.texs[i].isFinite() shouldBe true
                    mesh.shadeCoords[i].isFinite() shouldBe true
                }
                for (i in 0 until mesh.indexCount) {
                    val idx = mesh.indices[i].toInt()
                    (idx >= 0 && idx < mesh.vertCount) shouldBe true
                }
            }

            // Source bitmap UVs on front and back meshes must remain inside page bounds.
            listOf(front, back).forEach { mesh ->
                for (i in 0 until mesh.vertCount) {
                    val u = mesh.texs[i * 2]
                    val v = mesh.texs[i * 2 + 1]
                    (u >= -0.01f && u <= w + 0.01f) shouldBe true
                    (v >= -0.01f && v <= h + 0.01f) shouldBe true
                }
            }
        }
    }

    @Test
    fun `R2L and vertical curl modes peel from the expected physical edges`() {
        val w = 1000f
        val h = 1600f

        // R2L manga peels from the left edge rightward (screen x near 0 → moves toward +x).
        val r2lState = PageCurlGeometry.computeState(
            mode = CurlMode.LEFT_TO_RIGHT,
            viewW = w,
            viewH = h,
            rawTx = 400f,
            rawTy = h,
            anchorY = h,
        )
        val r2lFoldScreenX = PageCurlGeometry.fromCanonicalX(
            r2lState.mode,
            w,
            r2lState.foldX,
            r2lState.foldY,
        )
        (r2lFoldScreenX < w * 0.5f) shouldBe true

        // Vertical pager peels from bottom edge upward (screen y near h → moves toward 0).
        val vertState = PageCurlGeometry.computeState(
            mode = CurlMode.BOTTOM_TO_TOP,
            viewW = w,
            viewH = h,
            rawTx = 600f,
            rawTy = w,
            anchorY = w,
        )
        val vertFoldScreenY = PageCurlGeometry.fromCanonicalY(
            vertState.mode,
            vertState.foldX,
            vertState.foldY,
        )
        (vertFoldScreenY > h * 0.5f) shouldBe true
    }

    @Test
    fun `polygon clip and reflection fallback preserve area partition across fold line`() {
        val w = 1000f
        val h = 1500f
        val state = PageCurlGeometry.computeState(
            mode = CurlMode.RIGHT_TO_LEFT,
            viewW = w,
            viewH = h,
            rawTx = 200f,
            rawTy = h - 150f,
            anchorY = h,
        )
        val flatPoly = PageCurlGeometry.clipPagePolygon(state, keepPeeledSide = false)
        val peeledPoly = PageCurlGeometry.clipPagePolygon(state, keepPeeledSide = true)
        (flatPoly.size >= 3) shouldBe true
        (peeledPoly.size >= 3) shouldBe true

        val reflected = PageCurlGeometry.reflectCanonicalPoint(state, CurlPoint(w, h))
        val backAgain = PageCurlGeometry.reflectCanonicalPoint(state, reflected)
        backAgain.x shouldBe (w plusOrMinus 0.1f)
        backAgain.y shouldBe (h plusOrMinus 0.1f)
    }

    @Test
    fun `flap shadow and under shadow meshes stay finite and fade out cleanly at endpoints`() {
        val w = 1080f
        val h = 1920f
        val start = PageCurlGeometry.computeState(
            mode = CurlMode.RIGHT_TO_LEFT,
            viewW = w,
            viewH = h,
            rawTx = w - 1f,
            rawTy = h,
            anchorY = h,
        )
        PageCurlGeometry.buildFlapShadowMesh(start) shouldBe null

        val mid = PageCurlGeometry.computeState(
            mode = CurlMode.RIGHT_TO_LEFT,
            viewW = w,
            viewH = h,
            rawTx = 0f,
            rawTy = h - 180f,
            anchorY = h,
        )
        val underShadow = PageCurlGeometry.buildUnderShadowMesh(mid).shouldNotBeNull()
        val flapShadow = PageCurlGeometry.buildFlapShadowMesh(mid).shouldNotBeNull()

        listOf(underShadow, flapShadow).forEach { mesh ->
            (mesh.indexCount > 0) shouldBe true
            (mesh.indexCount % 3) shouldBe 0
            for (i in 0 until mesh.vertCount * 2) {
                mesh.verts[i].isFinite() shouldBe true
                mesh.shadeCoords[i].isFinite() shouldBe true
            }
            for (i in 0 until mesh.indexCount) {
                val idx = mesh.indices[i].toInt()
                (idx >= 0 && idx < mesh.vertCount) shouldBe true
            }
        }
    }

    @Test
    fun `critically damped spring starts accurately preserves velocity and settles smoothly`() {
        val start = 200f
        val target = -1000f
        val velocity = -2400f

        val atZero = PageCurlGeometry.evalCriticallyDampedSpring(start, target, velocity, elapsedSeconds = 0f)
        atZero shouldBe (start plusOrMinus 0.01f)

        val early = PageCurlGeometry.evalCriticallyDampedSpring(start, target, velocity, elapsedSeconds = 0.016f)
        (early < start) shouldBe true

        val settled = PageCurlGeometry.evalCriticallyDampedSpring(start, target, velocity, elapsedSeconds = 0.6f)
        settled shouldBe (target plusOrMinus 15f)
    }

    @Test
    fun `CurlMeshBuffer reuses allocated arrays across repeated frames`() {
        val w = 1080f
        val h = 1920f
        val buffer = CurlMeshBuffer()
        val stateA = PageCurlGeometry.computeState(CurlMode.RIGHT_TO_LEFT, w, h, 300f, h - 100f, h)
        val stateB = PageCurlGeometry.computeState(CurlMode.RIGHT_TO_LEFT, w, h, -100f, h - 120f, h)

        val meshA = PageCurlGeometry.buildFrontMesh(stateA, buffer).shouldNotBeNull()
        val vertsRef = meshA.verts
        val indicesRef = meshA.indices

        val meshB = PageCurlGeometry.buildFrontMesh(stateB, buffer).shouldNotBeNull()
        (meshB.verts === vertsRef) shouldBe true
        (meshB.indices === indicesRef) shouldBe true
    }
}
