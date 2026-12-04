package com.hakunaa.app.scanner

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Auto-capture ring — the smooth alternate to the old vertical
 * countdown bar (which lagged: the analysis drove it ~6 times
 * a second, so it moved in jerky steps and made the whole
 * scanner feel laggy).
 *
 * The ring wraps the big capture button and fills like a
 * camera timer while the page is held steady; full means
 * capture. It is driven by a ValueAnimator on the UI thread
 * (60 fps, vsync), so it moves smoothly — the analysis only
 * starts and stops it, never drives a frame.
 *
 * Safe to call setProgress from any thread; the update posts
 * to the UI thread itself.
 *
 * Capture sweep (v0.1.263): the same ring also animates the
 * manual capture — startCaptureSweep() sweeps a Sky Blue arc
 * 0→360° over ~600 ms with a thickened ring while the photo
 * is taken, finishCaptureSweep() completes the arc and plays
 * a soft white flash, then resets to idle. setPressedState()
 * thickens the ring while the button is held. The sweep never
 * fights the auto-capture animator: setProgress() cancels any
 * running sweep, and capturePhoto() already calls
 * cancelCaptureRing() (which calls setProgress(-1)) before
 * capturing.
 */
class CaptureRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var progress: Float = -1f

    private val density = resources.displayMetrics.density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        alpha = 70
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#03A9F4")
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        alpha = 0
    }

    private val baseStroke = 4f * density
    private val thickStroke = 7f * density

    /** Capture-sweep progress 0..1; < 0 means no sweep running. */
    private var sweepProgress: Float = -1f

    /** Soft-flash opacity 0..1, driven by finishCaptureSweep(). */
    private var flashAlpha: Float = 0f

    /** True while the capture button is held down. */
    private var pressedState: Boolean = false

    private var sweepAnimator: ValueAnimator? = null
    private var flashAnimator: ValueAnimator? = null

    /** Progress 0..1 (the ring fills); < 0 hides the ring.
     *  Cancels any running capture sweep — the auto-capture
     *  ring and the capture sweep never draw at once. */
    fun setProgress(p: Float) {
        post {
            cancelSweepInternal()
            progress = p
            visibility = if (p < 0f && sweepProgress < 0f && flashAlpha <= 0f) View.GONE else View.VISIBLE
            invalidate()
        }
    }

    /**
     * Start the capture sweep: a Sky Blue arc sweeps 0→360°
     * over ~600 ms and the ring thickens while sweeping.
     * Call from ScannerActivity.capturePhoto(). Safe to call
     * from any thread; runs on the UI thread. If a sweep is
     * already running it restarts from 0.
     */
    fun startCaptureSweep() {
        post {
            cancelSweepInternal()
            progress = -1f
            sweepProgress = 0f
            flashAlpha = 0f
            visibility = View.VISIBLE
            updateRingStroke()
            sweepAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 600L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    sweepProgress = anim.animatedValue as Float
                    invalidate()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        sweepProgress = 1f
                        invalidate()
                    }
                })
                start()
            }
            invalidate()
        }
    }

    /**
     * Finish the capture sweep: completes the arc to 360°,
     * plays a soft white flash that fades out, then hides the
     * ring and resets to idle. Call from
     * ScannerActivity.onImageSaved() (and onError() after
     * cancelCaptureSweep() if no flash is wanted). Safe to
     * call from any thread; runs on the UI thread.
     */
    fun finishCaptureSweep() {
        post {
            sweepAnimator?.cancel()
            sweepAnimator = null
            sweepProgress = 1f
            flashAnimator?.cancel()
            flashAlpha = 1f
            visibility = View.VISIBLE
            invalidate()
            flashAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 300L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    flashAlpha = anim.animatedValue as Float
                    invalidate()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        flashAlpha = 0f
                        sweepProgress = -1f
                        updateRingStroke()
                        visibility = if (progress < 0f) View.GONE else View.VISIBLE
                        invalidate()
                    }
                })
                start()
            }
        }
    }

    /**
     * Cancel the capture sweep immediately (no flash, no
     * completion) and reset to idle. Call from
     * ScannerActivity.onError() when the capture fails.
     * Safe to call from any thread.
     */
    fun cancelCaptureSweep() {
        post {
            cancelSweepInternal()
            visibility = if (progress < 0f) View.GONE else View.VISIBLE
            invalidate()
        }
    }

    /**
     * Thicken (pressed = true) or restore (pressed = false)
     * the ring stroke while the capture button is held down.
     * Call from the button's press/release handling. Safe to
     * call from any thread; runs on the UI thread.
     */
    fun setPressedState(pressed: Boolean) {
        post {
            pressedState = pressed
            updateRingStroke()
            invalidate()
        }
    }

    private fun updateRingStroke() {
        ringPaint.strokeWidth =
            if (pressedState || sweepProgress >= 0f) thickStroke else baseStroke
    }

    private fun cancelSweepInternal() {
        sweepAnimator?.cancel()
        sweepAnimator = null
        flashAnimator?.cancel()
        flashAnimator = null
        sweepProgress = -1f
        flashAlpha = 0f
        updateRingStroke()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pad = 6f * density
        val rect = RectF(pad, pad, width - pad, height - pad)

        // Auto-capture ring (existing behaviour, unchanged).
        if (progress >= 0f) {
            canvas.drawOval(rect, trackPaint)
            val sweep = progress.coerceIn(0f, 1f) * 360f
            if (sweep > 0f) {
                canvas.drawArc(rect, -90f, sweep, false, ringPaint)
            }
        }

        // Capture sweep arc (v0.1.263).
        if (sweepProgress >= 0f) {
            canvas.drawOval(rect, trackPaint)
            val sweep = sweepProgress.coerceIn(0f, 1f) * 360f
            if (sweep > 0f) {
                canvas.drawArc(rect, -90f, sweep, false, ringPaint)
            }
        }

        // Soft flash on capture completion.
        if (flashAlpha > 0f) {
            flashPaint.alpha = (flashAlpha * 160f).toInt().coerceIn(0, 255)
            canvas.drawOval(rect, flashPaint)
        }
    }

    override fun onDetachedFromWindow() {
        sweepAnimator?.cancel()
        flashAnimator?.cancel()
        super.onDetachedFromWindow()
    }
}
