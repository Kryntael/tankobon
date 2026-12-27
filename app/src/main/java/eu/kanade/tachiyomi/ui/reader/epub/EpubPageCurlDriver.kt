package eu.kanade.tachiyomi.ui.reader.epub

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.webkit.WebView
import androidx.core.view.OneShotPreDrawListener
import eu.kanade.tachiyomi.ui.reader.viewer.pager.CurlMode
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PageCurlGeometry
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PageCurlView
import kotlin.math.abs

/**
 * Drives Tankobon's hardware-accelerated 3D cylinder [PageCurlView] over the EPUB [WebView].
 *
 * Buffer mapping matches [PageCurlView]'s RIGHT_TO_LEFT semantics:
 * - `frontBitmap` (`buffers.first`) is ALWAYS the page peeling off left (`0 -> 1`) or sweeping
 *   back in from left (`1 -> 0`).
 * - `underBitmap` (`buffers.second`) is ALWAYS the page resting underneath.
 *
 * Therefore:
 * - Forward turn (`forward = true`): capture current page into `front`, then target (N+1) into `under`.
 * - Backward turn (`forward = false`): capture current page into `under`, then target (N-1) into `front`.
 *
 * Synchronizes destination snapshots via [WebView.postVisualStateCallback] (with a short fallback
 * timeout) so Chromium's compositor commits the new page tiles before we draw into the bitmap.
 */
class EpubPageCurlDriver(
    private val webView: WebView,
    private val curlView: PageCurlView,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tapInterpolator = PathInterpolator(0.38f, 0.0f, 0.18f, 1.0f)
    private val linearInterpolator = LinearInterpolator()
    private val curlMode = CurlMode.RIGHT_TO_LEFT
    private val fullBounds = Rect()

    private var animator: ValueAnimator? = null
    private var pendingPreDraw: OneShotPreDrawListener? = null
    private var waitingToken: Long = 0L
    private var tokenCounter: Long = 0L
    private var timeoutRunnable: Runnable? = null

    private var currentBgColor: Int = 0xFFF6EEDF.toInt()
    private var isDragging = false
    private var underReady = false
    private var forwardTurn = true
    private var useBottomCorner = true
    private var anchorYCanonical = 0f
    private var dragAnchorX = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var lastProgress = 0f
    private var commitHapticFired = false
    private var waitingCommitOverride: Boolean? = null
    private var onTurnComplete: ((committed: Boolean) -> Unit)? = null

    val isActive: Boolean
        get() = isDragging || waitingToken != 0L || animator?.isRunning == true || pendingPreDraw != null

    fun setThemeBackgroundColor(bgColor: Int) {
        currentBgColor = bgColor
        curlView.setReaderBackgroundColor(bgColor)
    }

    /**
     * Triggers a realistic tap-initiated 3D page turn with a natural thumb-lift curve.
     */
    fun startTapTurn(
        forward: Boolean,
        bgColor: Int,
        requestUnderPage: (token: Long) -> Unit,
        onComplete: (committed: Boolean) -> Unit,
    ): Boolean {
        val w = webView.width
        val h = webView.height
        if (w <= 0 || h <= 0) return false

        cancelActiveImmediately()
        currentBgColor = bgColor
        curlView.setReaderBackgroundColor(bgColor)

        val buffers = curlView.obtainSnapshotBuffers(w, h) ?: return false
        fullBounds.set(0, 0, w, h)
        if (forward) {
            captureWebView(buffers.first, bgColor)
            curlView.prepareBackBuffer(bgColor, fullBounds)
            curlView.showFinalPage(showUnder = false)
        } else {
            // For backward turns, the current page sits underneath while the previous page sweeps in.
            captureWebView(buffers.second, bgColor)
            curlView.showFinalPage(showUnder = true)
        }

        forwardTurn = forward
        useBottomCorner = true
        anchorYCanonical = h.toFloat()
        dragAnchorX = if (forward) w.toFloat() else 0f
        lastProgress = if (forward) 0f else 1f
        isDragging = false
        underReady = false
        waitingCommitOverride = null
        onTurnComplete = onComplete

        val token = ++tokenCounter
        waitingToken = token
        scheduleReadyTimeout(token)
        requestUnderPage(token)
        return true
    }

    /**
     * Starts an interactive finger-tracking 3D curl drag anchored smoothly to [anchorX] (the
     * initial ACTION_DOWN coordinate) so crossing touch slop never jumps the page inward.
     */
    fun beginDrag(
        forward: Boolean,
        anchorX: Float,
        startX: Float,
        startY: Float,
        bgColor: Int,
        requestUnderPage: (token: Long) -> Unit,
        onComplete: (committed: Boolean) -> Unit,
    ): Boolean {
        val w = webView.width
        val h = webView.height
        if (w <= 0 || h <= 0) return false

        cancelActiveImmediately()
        currentBgColor = bgColor
        curlView.setReaderBackgroundColor(bgColor)

        val buffers = curlView.obtainSnapshotBuffers(w, h) ?: return false
        fullBounds.set(0, 0, w, h)
        if (forward) {
            captureWebView(buffers.first, bgColor)
            curlView.prepareBackBuffer(bgColor, fullBounds)
            curlView.showFinalPage(showUnder = false)
        } else {
            captureWebView(buffers.second, bgColor)
            curlView.showFinalPage(showUnder = true)
        }

        forwardTurn = forward
        useBottomCorner = startY >= h * 0.45f
        anchorYCanonical = if (useBottomCorner) h.toFloat() else 0f
        dragAnchorX = anchorX
        lastTouchX = startX
        lastTouchY = startY
        lastProgress = if (forward) 0f else 1f
        commitHapticFired = false
        isDragging = true
        underReady = false
        waitingCommitOverride = null
        onTurnComplete = onComplete

        val token = ++tokenCounter
        waitingToken = token
        scheduleReadyTimeout(token)
        requestUnderPage(token)
        return true
    }

    fun updateDrag(touchX: Float, touchY: Float) {
        if (!isDragging) return
        lastTouchX = touchX
        lastTouchY = touchY
        if (!underReady) return
        renderDragFrame(touchX, touchY)
    }

    fun finishDrag(velocityX: Float) {
        if (!isDragging) return
        isDragging = false
        val w = webView.width.coerceAtLeast(1).toFloat()
        val thresholdPassed = if (forwardTurn) {
            lastProgress >= COMMIT_THRESHOLD
        } else {
            lastProgress <= 1f - COMMIT_THRESHOLD
        }
        val flingCommit = if (forwardTurn) velocityX < -FLING_VELOCITY_PX else velocityX > FLING_VELOCITY_PX
        val flingCancel = if (forwardTurn) velocityX > FLING_VELOCITY_PX else velocityX < -FLING_VELOCITY_PX
        val commit = when {
            flingCancel -> false
            flingCommit -> true
            else -> thresholdPassed
        }

        if (!underReady) {
            waitingCommitOverride = commit
            return
        }
        val targetProgress = targetProgressFor(forwardTurn, commit)
        val progressVelocity = (-velocityX / w).coerceIn(-4f, 4f)
        startSpringSettle(lastProgress, targetProgress, progressVelocity, commit)
    }

    /**
     * Called when JS finishes positioning the destination page. Waits for Chromium's visual state
     * commit via [WebView.postVisualStateCallback] so the captured bitmap never contains stale or
     * half-rasterized tiles.
     */
    fun onUnderPageReady(token: Long) {
        if (token != waitingToken) return
        var handled = false
        val captureAndStart = {
            if (!handled && token == waitingToken) {
                handled = true
                captureDestinationAndBegin(token)
            }
        }
        webView.postVisualStateCallback(
            token,
            object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    mainHandler.post { captureAndStart() }
                }
            },
        )
        // Safety fallback if a WebView frame commit is coalesced or delayed during rapid gestures.
        mainHandler.postDelayed({ captureAndStart() }, VISUAL_COMMIT_FALLBACK_MS)
    }

    private fun captureDestinationAndBegin(token: Long) {
        if (token != waitingToken) return
        clearReadyTimeout()
        waitingToken = 0L

        val w = webView.width
        val h = webView.height
        val buffers = curlView.obtainSnapshotBuffers(w, h)
        if (buffers == null || w <= 0 || h <= 0) {
            finishTurn(committed = true, showUnder = forwardTurn)
            return
        }

        fullBounds.set(0, 0, w, h)
        if (forwardTurn) {
            // Destination (N+1) rests underneath.
            captureWebView(buffers.second, currentBgColor)
        } else {
            // Destination (N-1) sweeps in on top, so rebuild back buffer from it.
            captureWebView(buffers.first, currentBgColor)
            curlView.prepareBackBuffer(currentBgColor, fullBounds)
        }
        underReady = true

        val queuedCommit = waitingCommitOverride
        waitingCommitOverride = null
        if (isDragging) {
            renderDragFrame(lastTouchX, lastTouchY)
        } else if (queuedCommit != null) {
            val targetProgress = targetProgressFor(forwardTurn, queuedCommit)
            startSpringSettle(lastProgress, targetProgress, 0f, queuedCommit)
        } else {
            startTapAnimator()
        }
    }

    private fun targetProgressFor(forward: Boolean, commit: Boolean): Float = when {
        forward && commit -> 1f
        forward && !commit -> 0f
        !forward && commit -> 0f
        else -> 1f
    }

    private fun showUnderFor(forward: Boolean, commit: Boolean): Boolean =
        if (forward) commit else !commit

    private fun renderDragFrame(touchX: Float, touchY: Float) {
        val w = webView.width.toFloat()
        val h = webView.height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Anchor the drag smoothly to the outer edge relative to the initial ACTION_DOWN position
        // so one-handed thumb drags from the center of the phone feel natural without jumping.
        val screenX = if (forwardTurn) {
            val pull = (dragAnchorX - touchX).coerceAtLeast(0f)
            (w - pull * DRAG_SENSITIVITY).coerceIn(0f, w)
        } else {
            val push = (touchX - dragAnchorX).coerceAtLeast(0f)
            (push * DRAG_SENSITIVITY).coerceIn(0f, w)
        }

        val state = PageCurlGeometry.computeStateFromScreen(
            mode = curlMode,
            viewW = w,
            viewH = h,
            screenTouchX = screenX,
            screenTouchY = touchY,
            anchorYCanonical = anchorYCanonical,
        )
        lastProgress = state.progress
        curlView.updateCurl(state)

        val shouldHaptic = if (forwardTurn) {
            state.progress >= COMMIT_THRESHOLD
        } else {
            state.progress <= 1f - COMMIT_THRESHOLD
        }
        if (shouldHaptic && !commitHapticFired) {
            commitHapticFired = true
            curlView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        } else if (!shouldHaptic && commitHapticFired) {
            commitHapticFired = false
        }
    }

    private fun startTapAnimator() {
        val w = webView.width.toFloat()
        val h = webView.height.toFloat()
        val startP = if (forwardTurn) 0f else 1f
        val endP = if (forwardTurn) 1f else 0f
        val corner = useBottomCorner

        val anim = ValueAnimator.ofFloat(startP, endP).apply {
            duration = TAP_CURL_DURATION_MS
            interpolator = tapInterpolator
            addUpdateListener { va ->
                val p = va.animatedValue as Float
                lastProgress = p
                val pt = PageCurlGeometry.computeTapTouchPoint(curlMode, w, h, p, corner)
                val state = PageCurlGeometry.computeState(
                    mode = curlMode,
                    viewW = w,
                    viewH = h,
                    rawTx = pt.x,
                    rawTy = pt.y,
                    anchorY = if (corner) h else 0f,
                )
                curlView.updateCurl(state)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        finishTurn(committed = true, showUnder = showUnderFor(forwardTurn, commit = true))
                    }
                }
            })
        }
        animator = anim
        anim.start()
    }

    private fun startSpringSettle(startP: Float, targetP: Float, velocity: Float, committed: Boolean) {
        val w = webView.width.toFloat()
        val h = webView.height.toFloat()
        val distance = abs(targetP - startP)
        val durationMs = (220L + (distance * 240L).toLong()).coerceIn(220L, 460L)
        val corner = useBottomCorner

        val anim = ValueAnimator.ofFloat(0f, durationMs / 1000f).apply {
            duration = durationMs
            interpolator = linearInterpolator
            addUpdateListener { va ->
                val elapsed = va.animatedValue as Float
                val p = PageCurlGeometry.evalCriticallyDampedSpring(
                    start = startP,
                    target = targetP,
                    velocity = velocity,
                    elapsedSeconds = elapsed,
                    omega = SPRING_OMEGA,
                ).coerceIn(0f, 1f)
                lastProgress = p
                val pt = PageCurlGeometry.computeTapTouchPoint(curlMode, w, h, p, corner)
                val state = PageCurlGeometry.computeState(
                    mode = curlMode,
                    viewW = w,
                    viewH = h,
                    rawTx = pt.x,
                    rawTy = pt.y,
                    anchorY = if (corner) h else 0f,
                )
                curlView.updateCurl(state)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        finishTurn(committed = committed, showUnder = showUnderFor(forwardTurn, commit = committed))
                    }
                }
            })
        }
        animator = anim
        anim.start()
    }

    private fun finishTurn(committed: Boolean, showUnder: Boolean) {
        val callback = onTurnComplete
        onTurnComplete = null
        animator = null
        isDragging = false
        underReady = false
        waitingCommitOverride = null

        curlView.showFinalPage(showUnder = showUnder)
        callback?.invoke(committed)

        pendingPreDraw?.removeListener()
        pendingPreDraw = OneShotPreDrawListener.add(webView) {
            pendingPreDraw = null
            curlView.clearCurl()
        }
    }

    private fun scheduleReadyTimeout(token: Long) {
        clearReadyTimeout()
        val r = Runnable {
            if (waitingToken == token) {
                captureDestinationAndBegin(token)
            }
        }
        timeoutRunnable = r
        mainHandler.postDelayed(r, READY_TIMEOUT_MS)
    }

    private fun clearReadyTimeout() {
        timeoutRunnable?.let(mainHandler::removeCallbacks)
        timeoutRunnable = null
    }

    private fun captureWebView(target: Bitmap, bgColor: Int) {
        target.eraseColor(bgColor)
        val canvas = Canvas(target)
        webView.draw(canvas)
    }

    fun cancelActiveImmediately() {
        clearReadyTimeout()
        waitingToken = 0L
        waitingCommitOverride = null
        isDragging = false
        underReady = false
        onTurnComplete = null
        animator?.cancel()
        animator = null
        pendingPreDraw?.removeListener()
        pendingPreDraw = null
        curlView.clearCurl()
    }

    fun release() {
        cancelActiveImmediately()
        curlView.recycleBuffers()
    }

    companion object {
        private const val TAP_CURL_DURATION_MS = 460L
        private const val VISUAL_COMMIT_FALLBACK_MS = 90L
        private const val READY_TIMEOUT_MS = 220L
        private const val COMMIT_THRESHOLD = 0.28f
        private const val FLING_VELOCITY_PX = 900f
        private const val DRAG_SENSITIVITY = 1.08f
        private const val SPRING_OMEGA = 12.0f
    }
}
