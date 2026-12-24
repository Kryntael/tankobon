package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import androidx.core.view.children
import eu.kanade.tachiyomi.widget.ViewPagerAdapter
import kotlin.math.abs

/**
 * Coordinates interactive drag gestures, velocity-based settling, and tap/key-triggered 3D page
 * curl animations on top of [PagerViewer]'s [DirectionalViewPager].
 *
 * For every reading mode, the controller uses a single physical curl orientation:
 * - **Forward** (next page): peels the current page away to reveal the next page underneath
 *   (canonical progress `0 → 1`).
 * - **Backward** (previous page): pulls the previous page back over the current page from the
 *   spine (canonical progress `1 → 0`).
 */
class PageCurlController(
    private val viewer: PagerViewer,
    private val pager: Pager,
    private val curlView: PageCurlView,
    private val adapter: PagerViewerAdapter,
    private val curlMode: CurlMode,
    private val onIdleChanged: (Boolean) -> Unit,
) {
    private val touchSlop = ViewConfiguration.get(pager.context).scaledTouchSlop
    private val minFlingVelocity = ViewConfiguration.get(pager.context).scaledMinimumFlingVelocity * 3f
    private val tapInterpolator = PathInterpolator(0.25f, 0.1f, 0.25f, 1.0f)
    private val settleInterpolator = DecelerateInterpolator(1.6f)

    private var velocityTracker: VelocityTracker? = null
    private var animator: ValueAnimator? = null

    private var isDragging = false
    private var isPotentialDrag = false
    private var downX = 0f
    private var downY = 0f
    private var downCanonicalY = 0f
    private var anchorYCanonical = 0f
    private var useBottomCorner = true

    private var turnDirectionForward = true
    private var startPosition = -1
    private var targetPosition = -1
    private var pendingCommit = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastProgress = 0f

    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    // Guard to avoid clearing the overlay before ViewPager finishes laying out the new item
    private var pendingHideRunnable: Runnable? = null

    val isActive: Boolean
        get() = isDragging || animator?.isRunning == true || pendingHideRunnable != null

    /**
     * Returns true when a programmatic single-page turn should animate via page curl.
     */
    fun animateTurnTo(newPosition: Int): Boolean {
        val w = pager.width
        val h = pager.height
        if (w <= 0 || h <= 0) return false
        if (newPosition < 0 || newPosition >= adapter.count) return false

        // If a curl is already in flight (e.g., rapid taps), finish it immediately first.
        if (animator?.isRunning == true || isDragging) {
            finalizeInFlightImmediately()
        }
        cancelPendingHide()

        val currentPosition = pager.currentItem
        if (newPosition == currentPosition || abs(newPosition - currentPosition) != 1) {
            return false
        }

        val forward = isForwardAdapterStep(currentPosition, newPosition)
        if (!prepareSnapshots(currentPosition, newPosition, forward)) {
            return false
        }

        startPosition = currentPosition
        targetPosition = newPosition
        turnDirectionForward = forward
        pendingCommit = true
        useBottomCorner = true
        val dims = PageCurlGeometry.canonicalDimensions(curlMode, w.toFloat(), h.toFloat())
        anchorYCanonical = dims.h

        onIdleChanged(false)

        val startProgress = if (forward) 0f else 1f
        val endProgress = if (forward) 1f else 0f
        lastProgress = startProgress

        animator = ValueAnimator.ofFloat(startProgress, endProgress).apply {
            duration = TAP_ANIMATION_DURATION_MS
            interpolator = tapInterpolator
            addUpdateListener { anim ->
                val p = anim.animatedValue as Float
                lastProgress = p
                val pt = PageCurlGeometry.computeTapTouchPoint(
                    mode = curlMode,
                    viewW = w.toFloat(),
                    viewH = h.toFloat(),
                    progress = p,
                    useBottomCorner = useBottomCorner,
                )
                lastTouchX = pt.x
                lastTouchY = pt.y
                val state = PageCurlGeometry.computeState(
                    mode = curlMode,
                    viewW = w.toFloat(),
                    viewH = h.toFloat(),
                    rawTx = pt.x,
                    rawTy = pt.y,
                    anchorY = anchorYCanonical,
                )
                curlView.updateCurl(state)
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    private var canceled = false
                    override fun onAnimationCancel(animation: Animator) {
                        canceled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        animator = null
                        if (!canceled) {
                            finishTurn(commit = true)
                        }
                    }
                },
            )
            start()
        }
        return true
    }

    /**
     * Intercepts paging drag gestures on the parent container when `PAGE_CURL` is active,
     * while preserving single taps, long taps, multi-touch pinch zoom, and zoomed-in panning.
     */
    fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (animator?.isRunning == true || pendingHideRunnable != null) {
            return false
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetGestureTracking()
                activePointerId = ev.getPointerId(0)
                downX = ev.x
                downY = ev.y
                isPotentialDrag = true
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                return false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // Multi-touch (pinch-to-zoom) must always go directly to the image view.
                isPotentialDrag = false
                if (isDragging) {
                    cancelActiveDrag()
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isPotentialDrag || ev.pointerCount > 1) return false
                val idx = ev.findPointerIndex(activePointerId)
                if (idx < 0) return false
                val dx = ev.getX(idx) - downX
                val dy = ev.getY(idx) - downY
                velocityTracker?.addMovement(ev)

                if (!isPagingAxisDrag(dx, dy)) {
                    return false
                }

                // Do not intercept if the zoomed-in image can still pan in the user's drag direction.
                if (canCurrentPagePan(dx, dy)) {
                    return false
                }

                val isForwardDrag = isForwardScreenDrag(dx, dy)
                val currentPos = pager.currentItem
                val targetPos = targetPositionFor(currentPos, isForwardDrag)
                if (targetPos < 0 || targetPos >= adapter.count) {
                    isPotentialDrag = false
                    return false
                }

                if (!prepareSnapshots(currentPos, targetPos, isForwardDrag)) {
                    isPotentialDrag = false
                    return false
                }

                startPosition = currentPos
                targetPosition = targetPos
                turnDirectionForward = isForwardDrag
                isDragging = true
                isPotentialDrag = false
                onIdleChanged(false)

                // Pick anchor corner based on where the user started grabbing the page edge.
                val w = pager.width.toFloat()
                val h = pager.height.toFloat()
                val dims = PageCurlGeometry.canonicalDimensions(curlMode, w, h)
                downCanonicalY = PageCurlGeometry.toCanonicalY(curlMode, w, downX, downY)
                useBottomCorner = downCanonicalY >= dims.h * 0.5f
                anchorYCanonical = if (useBottomCorner) dims.h else 0f

                // Forward a cancel event to children (Pager / SubsamplingScaleImageView) cleanly.
                renderDragFrame(ev.getX(idx), ev.getY(idx))
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                resetGestureTracking()
                return false
            }
        }
        return false
    }

    /**
     * Handles ongoing touch events once [onInterceptTouchEvent] claims a curl drag.
     */
    fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isDragging) return false
        velocityTracker?.addMovement(ev)

        when (ev.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelActiveDrag()
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                val idx = ev.findPointerIndex(activePointerId)
                if (idx >= 0) {
                    renderDragFrame(ev.getX(idx), ev.getY(idx))
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val vt = velocityTracker
                vt?.computeCurrentVelocity(1000)
                val velocityAlongForward = computeForwardVelocity(
                    vx = vt?.xVelocity ?: 0f,
                    vy = vt?.yVelocity ?: 0f,
                )
                val shouldCommit = if (turnDirectionForward) {
                    lastProgress > COMMIT_PROGRESS_THRESHOLD || velocityAlongForward > minFlingVelocity
                } else {
                    lastProgress < (1f - COMMIT_PROGRESS_THRESHOLD) || velocityAlongForward < -minFlingVelocity
                }
                settleDrag(commit = shouldCommit)
                resetGestureTracking()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                settleDrag(commit = false)
                resetGestureTracking()
                return true
            }
        }
        return true
    }

    /**
     * Cancels any active animation or drag and frees offscreen bitmaps.
     */
    fun destroy() {
        cancelPendingHide()
        animator?.cancel()
        animator = null
        isDragging = false
        resetGestureTracking()
        curlView.clearCurl()
        curlView.recycleBuffers()
    }

    /**
     * Updates the overlay's paper tint to match the current reader theme.
     */
    fun setReaderTheme(theme: Int) {
        curlView.setReaderTheme(theme)
    }

    private fun renderDragFrame(screenX: Float, screenY: Float) {
        val w = pager.width.toFloat()
        val h = pager.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val dims = PageCurlGeometry.canonicalDimensions(curlMode, w, h)
        val rawCanonX = PageCurlGeometry.toCanonicalX(curlMode, w, screenX, screenY)
        val rawCanonY = PageCurlGeometry.toCanonicalY(curlMode, w, screenX, screenY)

        // Blend edge grabs smoothly: grabbing near the middle stays flatter while grabbing near a
        // corner peels that corner diagonally.
        val cornerProximity = (abs(downCanonicalY - dims.h * 0.5f) / (dims.h * 0.5f)).coerceIn(0f, 1f)
        val verticalDelta = (rawCanonY - downCanonicalY) * (0.25f + 0.75f * cornerProximity)
        val canonY = anchorYCanonical + verticalDelta

        val canonX = if (turnDirectionForward) {
            // Pull free edge (w) leftward toward spine (0) and beyond (-w)
            val downCanonX = PageCurlGeometry.toCanonicalX(curlMode, w, downX, downY)
            val dragProgress = ((downCanonX - rawCanonX) / w).coerceIn(0f, 1f)
            w * (1f - 2f * dragProgress)
        } else {
            // Pull previous page from spine (-w) rightward toward free edge (w)
            val downCanonX = PageCurlGeometry.toCanonicalX(curlMode, w, downX, downY)
            val dragProgress = ((rawCanonX - downCanonX) / w).coerceIn(0f, 1f)
            -w + 2f * w * dragProgress
        }

        lastTouchX = canonX
        lastTouchY = canonY

        val state = PageCurlGeometry.computeState(
            mode = curlMode,
            viewW = w,
            viewH = h,
            rawTx = canonX,
            rawTy = canonY,
            anchorY = anchorYCanonical,
        )
        lastProgress = state.progress
        curlView.updateCurl(state)
    }

    private fun settleDrag(commit: Boolean) {
        isDragging = false
        pendingCommit = commit
        val w = pager.width.toFloat()
        val h = pager.height.toFloat()
        val dims = PageCurlGeometry.canonicalDimensions(curlMode, w, h)

        val endCanonX = when {
            turnDirectionForward && commit -> -dims.w
            turnDirectionForward && !commit -> dims.w
            !turnDirectionForward && commit -> dims.w
            else -> -dims.w
        }
        val startX = lastTouchX
        val startY = lastTouchY
        val endY = anchorYCanonical

        val remainingFraction = (abs(endCanonX - startX) / (2f * dims.w)).coerceIn(0.15f, 1f)
        val durationMs = (SETTLE_BASE_DURATION_MS * remainingFraction).toLong().coerceIn(110L, 320L)

        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = settleInterpolator
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val tx = startX + (endCanonX - startX) * f
                val ty = startY + (endY - startY) * f
                val state = PageCurlGeometry.computeState(
                    mode = curlMode,
                    viewW = w,
                    viewH = h,
                    rawTx = tx,
                    rawTy = ty,
                    anchorY = anchorYCanonical,
                )
                lastProgress = state.progress
                curlView.updateCurl(state)
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    private var canceled = false
                    override fun onAnimationCancel(animation: Animator) {
                        canceled = true
                    }

                    override fun onAnimationEnd(animation: Animator) {
                        animator = null
                        if (!canceled) {
                            finishTurn(commit)
                        }
                    }
                },
            )
            start()
        }
    }

    private fun cancelActiveDrag() {
        settleDrag(commit = false)
        resetGestureTracking()
    }

    private fun finalizeInFlightImmediately() {
        val currentAnimator = animator
        animator = null
        val commit = currentAnimator != null && pendingCommit
        currentAnimator?.cancel()
        isDragging = false
        finishTurn(commit = commit && targetPosition in 0 until adapter.count, immediateHide = true)
    }

    private fun finishTurn(commit: Boolean, immediateHide: Boolean = false) {
        val finalTarget = targetPosition
        startPosition = -1
        targetPosition = -1
        pendingCommit = false

        if (commit && finalTarget in 0 until adapter.count && pager.currentItem != finalTarget) {
            pager.setCurrentItem(finalTarget, false)
        }

        if (immediateHide) {
            cancelPendingHide()
            curlView.clearCurl()
            onIdleChanged(true)
            return
        }

        // Wait one animation frame after ViewPager switches pages so the underlying view is fully
        // laid out and drawn before removing the curl overlay (zero flicker).
        cancelPendingHide()
        val hideTask = Runnable {
            pendingHideRunnable = null
            curlView.clearCurl()
            onIdleChanged(true)
        }
        pendingHideRunnable = hideTask
        curlView.postOnAnimation(hideTask)
    }

    private fun cancelPendingHide() {
        pendingHideRunnable?.let(curlView::removeCallbacks)
        pendingHideRunnable = null
    }

    private fun prepareSnapshots(currentPos: Int, targetPos: Int, forward: Boolean): Boolean {
        val w = pager.width
        val h = pager.height
        val (frontBmp, underBmp) = curlView.obtainSnapshotBuffers(w, h) ?: return false

        val currentView = findViewForPosition(currentPos) ?: return false
        val targetView = findViewForPosition(targetPos)

        // Forward: peel current page (front) to reveal target page (under).
        // Backward: pull target page (front) back over current page (under).
        val frontView = if (forward) currentView else targetView
        val underView = if (forward) targetView else currentView

        val bgColor = resolveReaderBackgroundColor()
        renderViewToBitmap(frontView, frontBmp, bgColor)
        renderViewToBitmap(underView, underBmp, bgColor)
        return true
    }

    private fun findViewForPosition(position: Int): View? {
        val item = adapter.items.getOrNull(position) ?: return null
        return pager.children.firstOrNull { child ->
            child is ViewPagerAdapter.PositionableView && child.item === item
        }
    }

    private fun renderViewToBitmap(view: View?, target: Bitmap, bgColor: Int) {
        val canvas = Canvas(target)
        canvas.drawColor(bgColor)
        if (view != null) {
            val saveCount = canvas.save()
            // View may have scroll or layout offset inside ViewPager; draw it at origin (0, 0).
            if (view.width > 0 && view.height > 0 &&
                (view.width != target.width || view.height != target.height)
            ) {
                canvas.scale(target.width.toFloat() / view.width, target.height.toFloat() / view.height)
            }
            view.draw(canvas)
            canvas.restoreToCount(saveCount)
        }
    }

    private fun resolveReaderBackgroundColor(): Int {
        return when (viewer.config.theme) {
            0 -> Color.WHITE
            2 -> Color.rgb(0x2A, 0x2A, 0x2A)
            else -> Color.BLACK
        }
    }

    private fun isPagingAxisDrag(dx: Float, dy: Float): Boolean {
        val absX = abs(dx)
        val absY = abs(dy)
        return when (curlMode) {
            CurlMode.RIGHT_TO_LEFT, CurlMode.LEFT_TO_RIGHT -> absX > touchSlop && absX > absY * 1.15f
            CurlMode.BOTTOM_TO_TOP -> absY > touchSlop && absY > absX * 1.15f
        }
    }

    private fun isForwardScreenDrag(dx: Float, dy: Float): Boolean {
        return when (curlMode) {
            // L2R: drag right→left advances forward
            CurlMode.RIGHT_TO_LEFT -> dx < 0f
            // R2L manga: drag left→right advances forward
            CurlMode.LEFT_TO_RIGHT -> dx > 0f
            // Vertical: drag bottom→top advances forward
            CurlMode.BOTTOM_TO_TOP -> dy < 0f
        }
    }

    private fun computeForwardVelocity(vx: Float, vy: Float): Float {
        return when (curlMode) {
            CurlMode.RIGHT_TO_LEFT -> -vx
            CurlMode.LEFT_TO_RIGHT -> vx
            CurlMode.BOTTOM_TO_TOP -> -vy
        }
    }

    private fun targetPositionFor(currentPos: Int, forward: Boolean): Int {
        return when (curlMode) {
            // R2L adapter reverses items, so forward is index - 1
            CurlMode.LEFT_TO_RIGHT -> if (forward) currentPos - 1 else currentPos + 1
            CurlMode.RIGHT_TO_LEFT, CurlMode.BOTTOM_TO_TOP -> if (forward) currentPos + 1 else currentPos - 1
        }
    }

    private fun isForwardAdapterStep(fromPos: Int, toPos: Int): Boolean {
        return when (curlMode) {
            CurlMode.LEFT_TO_RIGHT -> toPos < fromPos
            CurlMode.RIGHT_TO_LEFT, CurlMode.BOTTOM_TO_TOP -> toPos > fromPos
        }
    }

    private fun canCurrentPagePan(dx: Float, dy: Float): Boolean {
        val item = adapter.items.getOrNull(pager.currentItem) ?: return false
        val view = pager.children
            .filterIsInstance<PagerPageHolder>()
            .firstOrNull { it.item === item }
            ?: return false

        return when (curlMode) {
            CurlMode.RIGHT_TO_LEFT, CurlMode.LEFT_TO_RIGHT -> {
                if (dx < 0f) view.canPanRight() else view.canPanLeft()
            }
            CurlMode.BOTTOM_TO_TOP -> {
                if (dy < 0f) view.canPanDown() else view.canPanUp()
            }
        }
    }

    private fun resetGestureTracking() {
        isPotentialDrag = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        velocityTracker?.recycle()
        velocityTracker = null
    }

    companion object {
        private const val TAP_ANIMATION_DURATION_MS = 380L
        private const val SETTLE_BASE_DURATION_MS = 280L
        private const val COMMIT_PROGRESS_THRESHOLD = 0.35f
    }
}
