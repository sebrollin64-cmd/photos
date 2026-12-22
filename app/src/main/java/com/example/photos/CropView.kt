package com.example.photos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Shows the photo being edited, with its filter, and a crop frame that can be moved and resized.
 * The frame is kept in image coordinates (0..1) so it survives a resize of the view.
 */
class CropView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var bitmap: Bitmap? = null
        set(value) { field = value; resetCrop(); invalidate() }

    var filter: ColorFilter? = null
        set(value) { field = value; imagePaint.colorFilter = value; invalidate() }

    /** Show the crop frame. */
    var cropping = false
        set(value) { field = value; invalidate() }

    /** Width / height of the frame, or null for free cropping. */
    var ratio: Float? = null
        set(value) { field = value; resetCrop(); invalidate() }

    /** Crop frame, in image coordinates 0..1. */
    val crop = RectF(0f, 0f, 1f, 1f)

    private val density = resources.displayMetrics.density
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dim = Paint().apply { color = 0x99000000.toInt() }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFFFFFFFF.toInt(); strokeWidth = 2 * density
    }
    private val thirds = Paint().apply { color = 0x66FFFFFF; strokeWidth = 1 * density }
    private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFFFFC107.toInt(); strokeWidth = 4 * density
    }

    /** Where the image is drawn in the view. */
    private val shown = RectF()

    private fun layoutImage() {
        val b = bitmap ?: return
        val pad = 16 * density
        val scale = min((width - 2 * pad) / b.width, (height - 2 * pad) / b.height)
        val w = b.width * scale
        val h = b.height * scale
        shown.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }

    /** Biggest frame of the wanted ratio, centred. */
    fun resetCrop() {
        val b = bitmap
        val r = ratio
        if (b == null || r == null) {
            crop.set(0f, 0f, 1f, 1f)
            return
        }
        val imageRatio = b.width.toFloat() / b.height
        if (r > imageRatio) {
            val h = imageRatio / r
            crop.set(0f, (1 - h) / 2, 1f, (1 + h) / 2)
        } else {
            val w = r / imageRatio
            crop.set((1 - w) / 2, 0f, (1 + w) / 2, 1f)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val b = bitmap ?: return
        layoutImage()
        canvas.drawBitmap(b, null, shown, imagePaint)
        if (!cropping) return
        val r = RectF(
            shown.left + crop.left * shown.width(), shown.top + crop.top * shown.height(),
            shown.left + crop.right * shown.width(), shown.top + crop.bottom * shown.height(),
        )
        canvas.drawRect(0f, 0f, width.toFloat(), r.top, dim)
        canvas.drawRect(0f, r.bottom, width.toFloat(), height.toFloat(), dim)
        canvas.drawRect(0f, r.top, r.left, r.bottom, dim)
        canvas.drawRect(r.right, r.top, width.toFloat(), r.bottom, dim)
        for (i in 1..2) {
            val x = r.left + r.width() * i / 3
            val y = r.top + r.height() * i / 3
            canvas.drawLine(x, r.top, x, r.bottom, thirds)
            canvas.drawLine(r.left, y, r.right, y, thirds)
        }
        canvas.drawRect(r, frame)
        val l = 18 * density
        for ((cx, cy) in listOf(r.left to r.top, r.right to r.top, r.left to r.bottom, r.right to r.bottom)) {
            val dx = if (cx == r.left) l else -l
            val dy = if (cy == r.top) l else -l
            canvas.drawLine(cx, cy, cx + dx, cy, corner)
            canvas.drawLine(cx, cy, cx, cy + dy, corner)
        }
    }

    // --- Touch: drag a corner to resize, inside to move ---

    private enum class Grab { NONE, MOVE, TL, TR, BL, BR }
    private var grab = Grab.NONE
    private var lastX = 0f
    private var lastY = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!cropping || bitmap == null || shown.width() <= 0) return false
        // Position in image coordinates
        val x = (event.x - shown.left) / shown.width()
        val y = (event.y - shown.top) / shown.height()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val tx = 32 * density / shown.width()
                val ty = 32 * density / shown.height()
                fun near(cx: Float, cy: Float) = abs(x - cx) < tx && abs(y - cy) < ty
                grab = when {
                    near(crop.left, crop.top) -> Grab.TL
                    near(crop.right, crop.top) -> Grab.TR
                    near(crop.left, crop.bottom) -> Grab.BL
                    near(crop.right, crop.bottom) -> Grab.BR
                    crop.contains(x, y) -> Grab.MOVE
                    else -> Grab.NONE
                }
                lastX = x
                lastY = y
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - lastX
                val dy = y - lastY
                lastX = x
                lastY = y
                if (grab == Grab.MOVE) {
                    val mx = dx.coerceIn(-crop.left, 1 - crop.right)
                    val my = dy.coerceIn(-crop.top, 1 - crop.bottom)
                    crop.offset(mx, my)
                } else if (grab != Grab.NONE) {
                    resize(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> grab = Grab.NONE
        }
        return true
    }

    private fun resize(x: Float, y: Float) {
        val minSize = 0.08f
        val left = grab == Grab.TL || grab == Grab.BL
        val top = grab == Grab.TL || grab == Grab.TR
        // The opposite corner stays where it is
        val ax = if (left) crop.right else crop.left
        val ay = if (top) crop.bottom else crop.top
        var w = max(minSize, abs(x - ax))
        var h = max(minSize, abs(y - ay))
        val r = ratio
        val b = bitmap
        if (r != null && b != null) {
            // Ratio in image coordinates (the image isn't square)
            val k = r * b.height / b.width
            if (w / h > k) h = w / k else w = h * k
            val maxW = if (left) ax else 1 - ax
            val maxH = if (top) ay else 1 - ay
            if (w > maxW) { w = maxW; h = w / k }
            if (h > maxH) { h = maxH; w = h * k }
        } else {
            w = min(w, if (left) ax else 1 - ax)
            h = min(h, if (top) ay else 1 - ay)
        }
        crop.set(
            if (left) ax - w else ax, if (top) ay - h else ay,
            if (left) ax else ax + w, if (top) ay else ay + h,
        )
    }
}
