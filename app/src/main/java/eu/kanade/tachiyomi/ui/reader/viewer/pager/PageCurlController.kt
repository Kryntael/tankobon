package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.children
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.widget.ViewPagerAdapter
import kotlin.math.abs

/**
 * Coordinates interactive drag gestures, velocity-based spring settling, and tap/key-triggered 3D
 * page curl animations on top of [PagerViewer]'s [DirectionalViewPager].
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
    private val minFlingVelocity = ViewConfiguration.get(pager.context).scaledMinimumFlingVelocity * 1.6f
    private val tapInterpolator = PathInterpolator(0.38f, 0.0f, 0.18f, 1.0f)
    private val linearInterpolator = LinearInterpolator()

    private var velocityTracker: VelocityTracker? = null
    private var animator: ValueAnimator? = null

    private var isDragging = false
    private var isPotentialDrag = false
    private var hasTriggeredCommitHaptic = false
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

    // Guard to avoid clearing the overlay before the real target page draws its next frame
    private var pendingHideRunnable: Runnable? = null
    private var pendingPreDrawListener: OneShotPreDrawListener? = null
    private val snapshotBounds = Rect()

    val isActive: Boolean
        get() = isDragging || animator?.isRunning == true || pendingHideRunnable != null ||
            pendingPreDrawListener != null

    /**
     * Returns true when a programmatic single-page turn should animate via page curl.
     */
    fun animateTurnTo(newPosition: Int): Boolean {
        val w = pager.width
        val h = pager.height
        if (w <= 0 || h <= 0) return false
        if (newPosition < 0 || newPosition >= adapter.count) return false

        // If a curl is already in flight (e.g., rapid taps), commit it without hiding the overlay
        // first so there is no 1-frame flash between consecutive turns.
        if (animator?.isRunning == true || isDragging) {
            finalizeInFlightImmediately(keepOverlay = true)
        }
        cancelPendingHide()

        val currentPosition = pager.currentItem
        if (newPosition == currentPosition || abs(newPosition - currentPosition) != 1) {
            curlView.clearCurl()
            onIdleChanged(true)
            return false
        }

        val forward = isForwardAdapterStep(currentPosition, newPosition)
        if (!prepareSnapshots(currentPosition, newPosition, forward)) {
            curlView.clearCurl()
            onIdleChanged(true)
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

        // Render frame 0 synchronously so the overlay takes over immediately with zero startup hitch.
        val initialPt = PageCurlGeometry.computeTapTouchPoint(
            mode = curlMode,
            viewW = w.toFloat(),
            viewH = h.toFloat(),
            progress = startProgress,
            useBottomCorner = useBottomCorner,
        )
        lastTouchX = initialPt.x
        lastTouchY = initialPt.y
        curlView.updateCurl(
            PageCurlGeometry.computeState(
                mode = curlMode,
                viewW = w.toFloat(),
                viewH = h.toFloat(),
                rawTx = initialPt.x,
                rawTy = initialPt.y,
                anchorY = anchorYCanonical,
            ),
        )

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
        if (animator?.isRunning == true) {
            return false
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (pendingHideRunnable != null) {
                    cancelPendingHide()
                    curlView.clearCurl()
                    onIdleChanged(true)
                }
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
                // Canceling isPotentialDrag prevents a sudden curl right as the pan hits the edge.
                if (canCurrentPagePan(dx, dy)) {
                    isPotentialDrag = false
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
                hasTriggeredCommitHaptic = false
                isPotentialDrag = false
                onIdleChanged(false)

                // Pick anchor corner based on where the user started grabbing the page edge.
                val w = pager.width.toFloat()
                val h = pager.height.toFloat()
                val dims = PageCurlGeometry.canonicalDimensions(curlMode, w, h)
                downCanonicalY = PageCurlGeometry.toCanonicalY(curlMode, w, downX, downY)
                useBottomCorner = downCanonicalY >= dims.h * 0.5f
                anchorYCanonical = if (useBottomCorner) dims.h else 0f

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
                settleDrag(commit = shouldCommit, forwardVelocityPxPerSec = velocityAlongForward)
                resetGestureTracking()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                settleDrag(commit = false, forwardVelocityPxPerSec = 0f)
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

        // Grabbing in the middle vertical third stays almost flat like turning a paperback edge;
        // grabbing near the top/bottom third peels diagonally from that corner without twisting past it.
        val normalizedY = (downCanonicalY / dims.h).coerceIn(0f, 1f)
        val inMiddleBand = normalizedY in 0.33f..0.67f
        val canonY = if (inMiddleBand) {
            val gentleTilt = ((rawCanonY - downCanonicalY) * 0.14f).coerceIn(-dims.h * 0.09f, dims.h * 0.09f)
            (anchorYCanonical + gentleTilt).coerceIn(0f, dims.h)
        } else {
            val cornerProximity = ((abs(normalizedY - 0.5f) - 0.17f) / 0.33f).coerceIn(0.25f, 1f)
            val verticalDelta = (rawCanonY - downCanonicalY) * cornerProximity
            if (useBottomCorner) {
                (anchorYCanonical + verticalDelta).coerceIn(dims.h * 0.15f, dims.h)
            } else {
                (anchorYCanonical + verticalDelta).coerceIn(0f, dims.h * 0.85f)
            }
        }

        val downCanonX = PageCurlGeometry.toCanonicalX(curlMode, w, downX, downY)
        val canonX = if (turnDirectionForward) {
            // Pull free edge (w) leftward toward spine (0) and beyond (-w)
            val dragProgress = ((downCanonX - rawCanonX) / w).coerceIn(0f, 1f)
            w * (1f - 2f * dragProgress)
        } else {
            // Pull previous page from spine (-w) rightward toward free edge (w)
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
        val crossedCommit = if (turnDirectionForward) {
            lastProgress <= COMMIT_PROGRESS_THRESHOLD && state.progress > COMMIT_PROGRESS_THRESHOLD
        } else {
            lastProgress >= (1f - COMMIT_PROGRESS_THRESHOLD) && state.progress < (1f - COMMIT_PROGRESS_THRESHOLD)
        }
        if (crossedCommit && !hasTriggeredCommitHaptic) {
            hasTriggeredCommitHaptic = true
            pager.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        lastProgress = state.progress
        curlView.updateCurl(state)
    }

    private fun settleDrag(commit: Boolean, forwardVelocityPxPerSec: Float) {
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

        // Forward velocity decreases canonical X (w → -w) at 2× drag scale.
        val canonicalVelX = (-forwardVelocityPxPerSec * 2f).coerceIn(-dims.w * 5f, dims.w * 5f)
        val remainingFraction = (abs(endCanonX - startX) / (2f * dims.w)).coerceIn(0.2f, 1f)
        val durationMs = (SETTLE_SPRING_DURATION_MS * remainingFraction).toLong().coerceIn(220L, 480L)
        val durationSec = durationMs / 1000f

        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, durationSec).apply {
            duration = durationMs
            interpolator = linearInterpolator
            addUpdateListener { anim ->
                val tSec = anim.animatedValue as Float
                val tx = if (tSec >= durationSec - 0.001f) {
                    endCanonX
                } else {
                    PageCurlGeometry.evalCriticallyDampedSpring(
                        start = startX,
                        target = endCanonX,
                        velocity = canonicalVelX,
                        elapsedSeconds = tSec,
                    ).coerceIn(-dims.w, dims.w)
                }
                val ty = PageCurlGeometry.evalCriticallyDampedSpring(
                    start = startY,
                    target = endY,
                    velocity = 0f,
                    elapsedSeconds = tSec,
                )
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
        settleDrag(commit = false, forwardVelocityPxPerSec = 0f)
        resetGestureTracking()
    }

    private fun finalizeInFlightImmediately(keepOverlay: Boolean = false) {
        val currentAnimator = animator
        animator = null
        val commit = currentAnimator != null && pendingCommit
        currentAnimator?.cancel()
        isDragging = false
        finishTurn(
            commit = commit && targetPosition in 0 until adapter.count,
            immediateHide = !keepOverlay,
            keepOverlay = keepOverlay,
        )
    }

    private fun finishTurn(commit: Boolean, immediateHide: Boolean = false, keepOverlay: Boolean = false) {
        val finalTarget = targetPosition
        val wasForward = turnDirectionForward
        startPosition = -1
        targetPosition = -1
        pendingCommit = false

        if (commit && finalTarget in 0 until adapter.count && pager.currentItem != finalTarget) {
            pager.setCurrentItem(finalTarget, false)
        }

        val showUnder = if (commit) wasForward else !wasForward
        if (keepOverlay) {
            curlView.showFinalPage(showUnder = showUnder)
            return
        }

        if (immediateHide) {
            cancelPendingHide()
            curlView.clearCurl()
            onIdleChanged(true)
            return
        }

        // Hold the flat completed destination page until the real page view is ready to draw.
        curlView.showFinalPage(showUnder = showUnder)
        cancelPendingHide()

        val targetView = findViewForPosition(pager.currentItem) ?: pager
        val hideRunnable = Runnable {
            pendingHideRunnable = null
            pendingPreDrawListener = null
            curlView.clearCurl()
            onIdleChanged(true)
        }
        pendingHideRunnable = hideRunnable
        pendingPreDrawListener = OneShotPreDrawListener.add(targetView) {
            pendingPreDrawListener = null
            curlView.post(hideRunnable)
        }
        targetView.invalidate()
    }

    private fun cancelPendingHide() {
        pendingPreDrawListener?.removeListener()
        pendingPreDrawListener = null
        pendingHideRunnable?.let {
            pager.removeCallbacks(it)
            curlView.removeCallbacks(it)
        }
        pendingHideRunnable = null
    }

    private fun prepareSnapshots(currentPos: Int, targetPos: Int, forward: Boolean): Boolean {
        val w = pager.width
        val h = pager.height
        if (w <= 0 || h <= 0) return false

        val currentView = findViewForPosition(currentPos) ?: return false
        if (currentView.width <= 0 || currentView.height <= 0) return false
        val targetView = findViewForPosition(targetPos)

        val (frontBmp, underBmp) = curlView.obtainSnapshotBuffers(w, h) ?: return false

        // Forward: peel current page (front) to reveal target page (under).
        // Backward: pull target page (front) back over current page (under).
        val frontView = if (forward) currentView else targetView
        val underView = if (forward) targetView else currentView

        val frontBgColor = resolvePageBackgroundColor(frontView)
        val underBgColor = resolvePageBackgroundColor(underView)
        renderViewToBitmap(frontView, frontBmp, frontBgColor)
        renderViewToBitmap(underView, underBmp, underBgColor)

        val exactBounds = if (frontView is ReaderPageImageView && frontView.getDrawnImageBounds(snapshotBounds)) {
            if (frontView.width != w || frontView.height != h) {
                val sx = w.toFloat() / frontView.width.coerceAtLeast(1)
                val sy = h.toFloat() / frontView.height.coerceAtLeast(1)
                snapshotBounds.set(
                    (snapshotBounds.left * sx).toInt().coerceIn(0, w - 1),
                    (snapshotBounds.top * sy).toInt().coerceIn(0, h - 1),
                    (snapshotBounds.right * sx).toInt().coerceIn(1, w),
                    (snapshotBounds.bottom * sy).toInt().coerceIn(1, h),
                )
            }
            snapshotBounds
        } else {
            null
        }
        curlView.prepareBackBuffer(frontBgColor, exactBounds)
        return true
    }

    private fun findViewForPosition(position: Int): View? {
        val item = adapter.items.getOrNull(position) ?: return null
        return pager.children.firstOrNull { child ->
            child is ViewPagerAdapter.PositionableView && child.item === item
        }
    }

    private fun renderViewToBitmap(view: View?, target: Bitmap, bgColor: Int) {
        target.eraseColor(bgColor)
        if (view != null && view.width > 0 && view.height > 0) {
            val canvas = Canvas(target)
            val saveCount = canvas.save()
            if (view.width != target.width || view.height != target.height) {
                canvas.scale(target.width.toFloat() / view.width, target.height.toFloat() / view.height)
            }
            view.draw(canvas)
            canvas.restoreToCount(saveCount)
        }
    }

    private fun resolvePageBackgroundColor(view: View?): Int {
        // Prefer the page's own resolved background (important for Automatic background theme).
        val bg = view?.background
        if (bg is ColorDrawable && Color.alpha(bg.color) > 0) {
            return bg.color
        }
        return when (viewer.config.theme) {
            0 -> Color.WHITE
            2 -> GRAY_BG_COLOR
            3 -> {
                val nightMode = viewer.activity.baseContext.resources.configuration.uiMode and
                    Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
                if (nightMode) GRAY_BG_COLOR else Color.WHITE
            }
            4 -> SEPIA_BG_COLOR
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
        private const val TAP_ANIMATION_DURATION_MS = 520L
        private const val SETTLE_SPRING_DURATION_MS = 520L
        private const val COMMIT_PROGRESS_THRESHOLD = 0.30f
        private val GRAY_BG_COLOR = Color.rgb(0x20, 0x21, 0x25)
        private val SEPIA_BG_COLOR = Color.rgb(0xF4, 0xEC, 0xD8)
    }
}
