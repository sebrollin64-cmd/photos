package com.example.photos

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.SegmentationMask
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Portrait mode: ML Kit finds the person(s) in the photo,
 * and everything else (the background) is blurred.
 */
object PortraitBlur {

    /** Size of the image given to ML Kit (enough for a good mask, and fast). */
    private const val MASK_SIZE = 768

    /** Size the background is shrunk to before blurring, per strength 0…4 (smaller = stronger blur). */
    private val BLUR_SIZES = intArrayOf(720, 480, 360, 260, 170)
    private const val BLUR_RADIUS = 6
    const val DEFAULT_STRENGTH = 2
    const val MAX_STRENGTH = 4

    private val segmenter by lazy {
        Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .build()
        )
    }

    /**
     * Blurs the background of [photo] (which must be mutable and is changed).
     * Returns the new photo, or null if no person was found.
     */
    suspend fun apply(photo: Bitmap, strength: Int = DEFAULT_STRENGTH): Bitmap? {
        val w = photo.width
        val h = photo.height

        // 1. Find the person with ML Kit, on a smaller copy
        val small = scaled(photo, MASK_SIZE)
        val mask = segment(small)
        if (small !== photo) small.recycle()
        val alpha = maskToAlpha(mask) ?: return null

        // 2. Blurred background: shrink, blur, then stretch back (smooth result)
        val tiny = scaled(photo, BLUR_SIZES[strength.coerceIn(0, MAX_STRENGTH)]).copy(Bitmap.Config.ARGB_8888, true)
        boxBlur(tiny, BLUR_RADIUS, passes = 3)
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(tiny, null, Rect(0, 0, w, h), smooth)
        tiny.recycle()

        // 3. Keep only the person from the sharp photo, and lay it over the blurred background
        Canvas(photo).drawBitmap(alpha, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        })
        alpha.recycle()
        canvas.drawBitmap(photo, 0f, 0f, null)
        return result
    }

    private fun scaled(src: Bitmap, maxSide: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxSide) return src
        val f = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(src, (src.width * f).roundToInt(), (src.height * f).roundToInt(), true)
    }

    private suspend fun segment(bitmap: Bitmap): SegmentationMask =
        suspendCancellableCoroutine { cont ->
            segmenter.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }

    /** ML Kit mask (0 = background … 1 = person) to an image whose transparency follows it. */
    private fun maskToAlpha(mask: SegmentationMask): Bitmap? {
        val mw = mask.width
        val mh = mask.height
        val buffer = mask.buffer
        buffer.rewind()
        val conf = FloatArray(mw * mh) { buffer.float }
        if ((conf.maxOrNull() ?: 0f) < 0.5f) return null // nobody in the photo

        val colors = IntArray(mw * mh) { i ->
            // Sharpen the edge a little, while keeping it soft
            val t = ((conf[i] - 0.3f) / 0.4f).coerceIn(0f, 1f)
            val a = (t * t * (3 - 2 * t) * 255).roundToInt()
            a shl 24
        }
        val bmp = Bitmap.createBitmap(colors, mw, mh, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
        boxBlur(bmp, 1, passes = 1) // feather the edge
        return bmp
    }

    /** Simple blur: each pixel becomes the average of its neighbours (repeated = smoother). */
    private fun boxBlur(bmp: Bitmap, radius: Int, passes: Int) {
        val w = bmp.width
        val h = bmp.height
        val src = IntArray(w * h)
        val tmp = IntArray(w * h)
        bmp.getPixels(src, 0, w, 0, 0, w, h)
        repeat(passes) {
            blurLine(src, tmp, w, h, radius, horizontal = true)
            blurLine(tmp, src, w, h, radius, horizontal = false)
        }
        bmp.setPixels(src, 0, w, 0, 0, w, h)
    }

    private fun blurLine(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        for (line in 0 until lines) {
            fun idx(k: Int): Int {
                val c = k.coerceIn(0, len - 1)
                return if (horizontal) line * w + c else c * w + line
            }
            var a = 0; var rr = 0; var g = 0; var b = 0
            for (k in -r..r) {
                val p = src[idx(k)]
                a += p ushr 24; rr += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            val n = 2 * r + 1
            for (k in 0 until len) {
                dst[idx(k)] = ((a / n) shl 24) or ((rr / n) shl 16) or ((g / n) shl 8) or (b / n)
                val out = src[idx(k - r)]
                val inn = src[idx(k + r + 1)]
                a += (inn ushr 24) - (out ushr 24)
                rr += ((inn shr 16) and 0xFF) - ((out shr 16) and 0xFF)
                g += ((inn shr 8) and 0xFF) - ((out shr 8) and 0xFF)
                b += (inn and 0xFF) - (out and 0xFF)
            }
        }
    }
}
