package com.example.photos

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

/**
 * Night mode: merges several photos of the same scene.
 *
 * Each frame is aligned on the first one (to cancel small hand movements),
 * then all frames are averaged: random noise cancels out while the scene stays.
 * Finally dark tones are brightened.
 */
class NightFusion(reference: Bitmap) {

    private val width = reference.width
    private val height = reference.height
    private val size = width * height

    // Sum of each channel and number of frames added, per pixel
    private val sumR = ShortArray(size)
    private val sumG = ShortArray(size)
    private val sumB = ShortArray(size)
    private val count = ByteArray(size)

    private val pixels = IntArray(size)
    private val referencePixels: IntArray
    private val referencePyramid: List<Gray>

    var framesMerged = 0
        private set

    init {
        reference.getPixels(pixels, 0, width, 0, 0, width, height)
        referencePixels = pixels.copyOf()
        referencePyramid = pyramid(pixels)
        add(0, 0)
    }

    /** Aligns [frame] on the reference and adds it. Returns false if it was too different (skipped). */
    fun addFrame(frame: Bitmap): Boolean {
        if (frame.width != width || frame.height != height) return false
        frame.getPixels(pixels, 0, width, 0, 0, width, height)
        val (dx, dy, error) = align(pyramid(pixels))
        // Strong movement or scene change: merging would make the photo blurry
        if (error > MAX_ALIGN_ERROR) return false
        add(dx, dy)
        return true
    }

    /** Adds [pixels] shifted by (dx, dy). */
    private fun add(dx: Int, dy: Int) {
        for (y in 0 until height) {
            val sy = y + dy
            if (sy < 0 || sy >= height) continue
            val row = y * width
            val srcRow = sy * width
            for (x in 0 until width) {
                val sx = x + dx
                if (sx < 0 || sx >= width) continue
                val i = row + x
                var p = pixels[srcRow + sx]
                if (framesMerged > 0) {
                    // Anti-ghost: where something moved, keep the first photo instead of mixing
                    val ref = referencePixels[i]
                    val diff = abs(luma(p) - luma(ref))
                    if (diff > GHOST_THRESHOLD) p = ref
                }
                sumR[i] = (sumR[i] + ((p shr 16) and 0xFF)).toShort()
                sumG[i] = (sumG[i] + ((p shr 8) and 0xFF)).toShort()
                sumB[i] = (sumB[i] + (p and 0xFF)).toShort()
                count[i] = (count[i] + 1).toByte()
            }
        }
        framesMerged++
    }

    /** The merged photo, with dark tones brightened. */
    fun result(): Bitmap {
        // Average brightness, to choose how much to brighten
        var lumaSum = 0L
        var samples = 0
        for (i in 0 until size step 16) {
            val n = count[i].toInt()
            if (n == 0) continue
            lumaSum += (sumR[i] * 3 + sumG[i] * 6 + sumB[i]) / (10 * n)
            samples++
        }
        val mean = (lumaSum.toDouble() / samples.coerceAtLeast(1) / 255.0).coerceIn(0.01, 0.99)
        // Curve so that the average brightness becomes ~0.42; never darkens, brightens at most a lot
        val gamma = (ln(TARGET_BRIGHTNESS) / ln(mean)).coerceIn(0.4, 1.0)
        val curve = IntArray(256) { v -> (255.0 * (v / 255.0).pow(gamma)).toInt().coerceIn(0, 255) }

        for (i in 0 until size) {
            val n = count[i].toInt().coerceAtLeast(1)
            val r = curve[(sumR[i] / n).coerceIn(0, 255)]
            val g = curve[(sumG[i] / n).coerceIn(0, 255)]
            val b = curve[(sumB[i] / n).coerceIn(0, 255)]
            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun luma(p: Int) = (((p shr 16) and 0xFF) * 3 + ((p shr 8) and 0xFF) * 6 + (p and 0xFF)) / 10

    // --- Alignment: compare small grey versions, from coarse to fine ---

    private class Gray(val w: Int, val h: Int, val v: ByteArray, val scale: Int)

    private fun pyramid(argb: IntArray): List<Gray> {
        // Level 0: half size
        val w0 = width / 2
        val h0 = height / 2
        val base = ByteArray(w0 * h0)
        for (y in 0 until h0) for (x in 0 until w0) {
            val p = argb[(y * 2) * width + x * 2]
            base[y * w0 + x] = ((((p shr 16) and 0xFF) * 3 + ((p shr 8) and 0xFF) * 6 + (p and 0xFF)) / 10).toByte()
        }
        val levels = arrayListOf(Gray(w0, h0, base, 2))
        while (levels.size < 4) {
            val prev = levels.last()
            val w = prev.w / 2
            val h = prev.h / 2
            val v = ByteArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                val i = (y * 2) * prev.w + x * 2
                val s = (prev.v[i].toInt() and 0xFF) + (prev.v[i + 1].toInt() and 0xFF) +
                    (prev.v[i + prev.w].toInt() and 0xFF) + (prev.v[i + prev.w + 1].toInt() and 0xFF)
                v[y * w + x] = (s / 4).toByte()
            }
            levels += Gray(w, h, v, prev.scale * 2)
        }
        return levels // half, 1/4, 1/8, 1/16
    }

    private data class Shift(val dx: Int, val dy: Int, val error: Double)

    private fun align(frame: List<Gray>): Shift {
        var dx = 0
        var dy = 0
        var error = 0.0
        for (level in frame.indices.reversed()) {
            val radius = if (level == frame.lastIndex) 6 else 2
            if (level != frame.lastIndex) {
                dx *= 2
                dy *= 2
            }
            var best = Shift(dx, dy, Double.MAX_VALUE)
            for (ty in dy - radius..dy + radius) for (tx in dx - radius..dx + radius) {
                val e = difference(referencePyramid[level], frame[level], tx, ty)
                if (e < best.error) best = Shift(tx, ty, e)
            }
            dx = best.dx
            dy = best.dy
            error = best.error
        }
        // Level 0 is half size
        return Shift(dx * 2, dy * 2, error)
    }

    /** Mean absolute difference between ref(x, y) and frame(x + dx, y + dy). */
    private fun difference(ref: Gray, frame: Gray, dx: Int, dy: Int): Double {
        val step = if (ref.w > 400) 2 else 1
        var total = 0L
        var n = 0
        val margin = 2
        var y = maxOf(margin, -dy + margin)
        val yEnd = minOf(ref.h - margin, ref.h - dy - margin)
        val xStart = maxOf(margin, -dx + margin)
        val xEnd = minOf(ref.w - margin, ref.w - dx - margin)
        while (y < yEnd) {
            var x = xStart
            val r = y * ref.w
            val f = (y + dy) * frame.w + dx
            while (x < xEnd) {
                total += abs((ref.v[r + x].toInt() and 0xFF) - (frame.v[f + x].toInt() and 0xFF))
                n++
                x += step
            }
            y += step
        }
        return if (n == 0) Double.MAX_VALUE else total.toDouble() / n
    }

    companion object {
        const val FRAMES = 6
        private const val TARGET_BRIGHTNESS = 0.42
        private const val MAX_ALIGN_ERROR = 18.0
        /** Brightness difference above which a pixel is considered "moved" (noise stays below). */
        private const val GHOST_THRESHOLD = 45
    }
}
