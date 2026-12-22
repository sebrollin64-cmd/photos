package com.example.photos

import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView

/**
 * Photo that can be zoomed with two fingers (or a double tap) and moved when zoomed.
 * While zoomed, it keeps the swipe for itself so the pager doesn't change photo.
 */
class ZoomImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : ImageView(context, attrs) {

    private val base = Matrix()     // photo fitted to the screen
    private val user = Matrix()     // zoom and move by the user
    private val shown = Matrix()
    private var scale = 1f

    private val maxScale = 6f

    init {
        scaleType = ScaleType.MATRIX
    }

    val isZoomed: Boolean get() = scale > 1.01f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val target = (scale * d.scaleFactor).coerceIn(1f, maxScale)
            val f = target / scale
            scale = target
            user.postScale(f, f, d.focusX, d.focusY)
            apply()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (!isZoomed) return false
            user.postTranslate(-dx, -dy)
            apply()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (isZoomed) {
                reset()
            } else {
                scale = 2.5f
                user.setScale(scale, scale, e.x, e.y)
                apply()
            }
            return true
        }
    })

    fun reset() {
        scale = 1f
        user.reset()
        apply()
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        fit()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    /** Fits the photo in the view (like "fit center"). */
    private fun fit() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return
        base.setRectToRect(
            RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat()),
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            Matrix.ScaleToFit.CENTER,
        )
        reset()
    }

    /** Applies the zoom, keeping the photo from leaving the screen. */
    private fun apply() {
        val d = drawable
        shown.set(base)
        shown.postConcat(user)
        if (d != null) {
            val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
            shown.mapRect(r)
            var dx = 0f
            var dy = 0f
            if (r.width() <= width) dx = (width - r.width()) / 2 - r.left
            else if (r.left > 0) dx = -r.left
            else if (r.right < width) dx = width - r.right
            if (r.height() <= height) dy = (height - r.height()) / 2 - r.top
            else if (r.top > 0) dy = -r.top
            else if (r.bottom < height) dy = height - r.bottom
            user.postTranslate(dx, dy)
            shown.postTranslate(dx, dy)
        }
        imageMatrix = shown
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        // Zoomed or pinching: don't let the pager take the gesture
        parent?.requestDisallowInterceptTouchEvent(isZoomed || event.pointerCount > 1)
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
