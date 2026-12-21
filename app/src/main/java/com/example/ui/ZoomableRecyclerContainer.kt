package com.example.ui

import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Lightweight zoom container wrapping the vertical comic RecyclerView.
 * Supports pinch-to-zoom (1.0x - 3.5x), double-tap zoom toggle (1.0x <-> 2.2x),
 * and bounded panning when zoomed, while keeping normal vertical scrolling at 1.0x.
 */
class ZoomableRecyclerContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private var scaleFactor = MIN_SCALE
    private var translateX = 0f
    private var translateY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var isDragging = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val targetScale = (scaleFactor * detector.scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
                if (abs(targetScale - scaleFactor) > 0.001f) {
                    scaleFactor = targetScale
                    clampTranslations()
                    applyTransform()
                }
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (scaleFactor > ZOOMED_THRESHOLD) {
                    animateResetZoom()
                } else {
                    scaleFactor = DOUBLE_TAP_SCALE
                    translateX = (width / 2f - e.x) * (scaleFactor - 1f)
                    translateY = (height / 2f - e.y) * (scaleFactor - 1f)
                    clampTranslations()
                    applyTransformAnimated()
                }
                return true
            }
        }
    )

    fun resetZoom() {
        scaleFactor = MIN_SCALE
        translateX = 0f
        translateY = 0f
        applyTransform()
    }

    private fun animateResetZoom() {
        scaleFactor = MIN_SCALE
        translateX = 0f
        translateY = 0f
        applyTransformAnimated()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        gestureDetector.onTouchEvent(ev)

        if (scaleDetector.isInProgress || ev.pointerCount > 1) {
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        return if (scaleFactor > ZOOMED_THRESHOLD) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = ev.x
                    lastTouchY = ev.y
                    activePointerId = ev.getPointerId(0)
                    isDragging = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - lastTouchX
                    val dy = ev.y - lastTouchY
                    if (abs(dx) > 6f || abs(dy) > 6f) {
                        isDragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        } else {
            false
        }
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        gestureDetector.onTouchEvent(ev)

        if (scaleFactor <= ZOOMED_THRESHOLD && !scaleDetector.isInProgress) {
            return super.onTouchEvent(ev)
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = ev.x
                lastTouchY = ev.y
                activePointerId = ev.getPointerId(0)
                isDragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = ev.findPointerIndex(activePointerId)
                if (pointerIndex >= 0 && !scaleDetector.isInProgress) {
                    val x = ev.getX(pointerIndex)
                    val y = ev.getY(pointerIndex)
                    translateX += (x - lastTouchX)
                    translateY += (y - lastTouchY)
                    clampTranslations()
                    applyTransform()
                    lastTouchX = x
                    lastTouchY = y
                    isDragging = true
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pointerIndex = ev.actionIndex
                val pointerId = ev.getPointerId(pointerIndex)
                if (pointerId == activePointerId) {
                    val newIndex = if (pointerIndex == 0) 1 else 0
                    if (newIndex < ev.pointerCount) {
                        lastTouchX = ev.getX(newIndex)
                        lastTouchY = ev.getY(newIndex)
                        activePointerId = ev.getPointerId(newIndex)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointerId = MotionEvent.INVALID_POINTER_ID
                isDragging = false
                if (scaleFactor <= ZOOMED_THRESHOLD) {
                    resetZoom()
                }
            }
        }
        return true
    }

    private fun clampTranslations() {
        val child = getChildAt(0) ?: return
        val maxTx = (child.width * (scaleFactor - 1f)) / 2f
        val maxTy = (child.height * (scaleFactor - 1f)) / 2f
        translateX = translateX.coerceIn(-maxTx, maxTx)
        translateY = translateY.coerceIn(-maxTy, maxTy)
    }

    private fun applyTransform() {
        val child = getChildAt(0) ?: return
        child.scaleX = scaleFactor
        child.scaleY = scaleFactor
        child.translationX = translateX
        child.translationY = translateY
    }

    private fun applyTransformAnimated() {
        val child = getChildAt(0) ?: return
        child.animate()
            .scaleX(scaleFactor)
            .scaleY(scaleFactor)
            .translationX(translateX)
            .translationY(translateY)
            .setDuration(180L)
            .start()
    }

    companion object {
        private const val MIN_SCALE = 1.0f
        private const val MAX_SCALE = 3.5f
        private const val DOUBLE_TAP_SCALE = 2.2f
        private const val ZOOMED_THRESHOLD = 1.02f
    }
}
