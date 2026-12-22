package com.example.photos

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.example.photos.databinding.ActivityEditBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Simple photo editing: rotate, crop and filters.
 * The original is never changed: the result is saved as a new photo in the same folder.
 */
class EditActivity : ComponentActivity() {

    private lateinit var binding: ActivityEditBinding

    /** Photo being edited (already rotated as wanted), at most [MAX_SIDE] pixels. */
    private var photo: Bitmap? = null
    private var original: Bitmap? = null
    private var exifTags: Map<String, String> = emptyMap()
    private var filterIndex = 0

    private enum class Tool { NONE, CROP, FILTER }
    private var tool = Tool.NONE

    private class Filter(val name: Int, val matrix: ColorMatrix?)

    private val filters: List<Filter> by lazy {
        fun m(vararg v: Float) = ColorMatrix(v)
        listOf(
            Filter(R.string.filter_none, null),
            Filter(R.string.filter_bw, ColorMatrix().apply { setSaturation(0f) }),
            Filter(R.string.filter_sepia, ColorMatrix().apply {
                setSaturation(0f)
                postConcat(m(1f, 0f, 0f, 0f, 40f, 0f, 1f, 0f, 0f, 20f, 0f, 0f, 1f, 0f, -20f, 0f, 0f, 0f, 1f, 0f))
            }),
            Filter(R.string.filter_vivid, ColorMatrix().apply {
                setSaturation(1.5f)
                postConcat(m(1.1f, 0f, 0f, 0f, -12f, 0f, 1.1f, 0f, 0f, -12f, 0f, 0f, 1.1f, 0f, -12f, 0f, 0f, 0f, 1f, 0f))
            }),
            Filter(R.string.filter_warm, m(1.08f, 0f, 0f, 0f, 12f, 0f, 1f, 0f, 0f, 4f, 0f, 0f, 0.88f, 0f, -8f, 0f, 0f, 0f, 1f, 0f)),
            Filter(R.string.filter_cold, m(0.9f, 0f, 0f, 0f, -6f, 0f, 1f, 0f, 0f, 2f, 0f, 0f, 1.1f, 0f, 14f, 0f, 0f, 0f, 1f, 0f)),
            Filter(R.string.filter_bright, m(1.15f, 0f, 0f, 0f, 18f, 0f, 1.15f, 0f, 0f, 18f, 0f, 0f, 1.15f, 0f, 18f, 0f, 0f, 0f, 1f, 0f)),
            Filter(R.string.filter_faded, ColorMatrix().apply {
                setSaturation(0.6f)
                postConcat(m(0.85f, 0f, 0f, 0f, 30f, 0f, 0.85f, 0f, 0f, 30f, 0f, 0f, 0.85f, 0f, 34f, 0f, 0f, 0f, 1f, 0f))
            }),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.backButton.setOnClickListener { finish() }
        binding.saveButton.setOnClickListener { save() }
        binding.rotateButton.setOnClickListener { rotate() }
        binding.cropButton.setOnClickListener { selectTool(if (tool == Tool.CROP) Tool.NONE else Tool.CROP) }
        binding.filterButton.setOnClickListener { selectTool(if (tool == Tool.FILTER) Tool.NONE else Tool.FILTER) }
        binding.resetButton.setOnClickListener {
            photo = original
            filterIndex = 0
            binding.cropView.filter = null
            binding.cropView.ratio = null
            binding.cropView.bitmap = photo
            selectTool(Tool.NONE)
        }
        setBusy(true)
        val uri = intent.data ?: return finish()
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { load(uri) }
            setBusy(false)
            if (loaded == null) {
                Toast.makeText(this@EditActivity, R.string.edit_cannot_open, Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }
            original = loaded
            photo = loaded
            binding.cropView.bitmap = loaded
        }
    }

    private fun setBusy(busy: Boolean) {
        binding.progress.visibility = if (busy) View.VISIBLE else View.GONE
        binding.saveButton.isEnabled = !busy
    }

    /** Reads the photo, upright, small enough for the phone's memory. */
    private fun load(uri: Uri): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        val bitmap = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return@runCatching null
        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
        exifTags = bytes?.let { PhotoExif.read(it) } ?: emptyMap()
        val orientation = bytes?.let {
            ExifInterface(it.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            // Mirrored selfies taken sideways
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            else -> return@runCatching bitmap
        }
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }.onFailure { Log.e(TAG, "Cannot open $uri", it) }.getOrNull()

    private fun rotate() {
        val b = photo ?: return
        photo = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(90f) }, true)
        binding.cropView.bitmap = photo
    }

    private fun selectTool(t: Tool) {
        tool = t
        binding.cropView.cropping = t == Tool.CROP
        val options = binding.options
        options.removeAllViews()
        fun option(text: String, selected: Boolean, onClick: () -> Unit) {
            options.addView(Button(this).apply {
                this.text = text
                isAllCaps = false
                backgroundTintList = ColorStateList.valueOf(if (selected) 0xFFFFC107.toInt() else 0xFF333333.toInt())
                setTextColor(if (selected) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (6 * resources.displayMetrics.density).toInt()
            })
        }
        when (t) {
            Tool.CROP -> {
                val ratios = listOf(getString(R.string.crop_free) to null, "1:1" to 1f, "4:3" to 4f / 3, "3:4" to 3f / 4, "16:9" to 16f / 9, "9:16" to 9f / 16)
                for ((label, r) in ratios) option(label, binding.cropView.ratio == r) {
                    binding.cropView.ratio = r
                    selectTool(Tool.CROP)
                }
            }
            Tool.FILTER -> filters.forEachIndexed { i, f ->
                option(getString(f.name), i == filterIndex) {
                    filterIndex = i
                    binding.cropView.filter = f.matrix?.let { ColorMatrixColorFilter(it) }
                    selectTool(Tool.FILTER)
                }
            }
            Tool.NONE -> Unit
        }
    }

    private fun save() {
        val b = photo ?: return
        val uri = intent.data ?: return
        val crop = android.graphics.RectF(binding.cropView.crop)
        val matrix = filters[filterIndex].matrix
        setBusy(true)
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    // Crop, then apply the filter
                    val x = (crop.left * b.width).toInt().coerceIn(0, b.width - 1)
                    val y = (crop.top * b.height).toInt().coerceIn(0, b.height - 1)
                    val w = (crop.width() * b.width).toInt().coerceIn(1, b.width - x)
                    val h = (crop.height() * b.height).toInt().coerceIn(1, b.height - y)
                    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    Canvas(out).drawBitmap(
                        b, android.graphics.Rect(x, y, x + w, y + h), android.graphics.Rect(0, 0, w, h),
                        Paint(Paint.FILTER_BITMAP_FLAG).apply { matrix?.let { colorFilter = ColorMatrixColorFilter(it) } },
                    )
                    saveCopy(uri, out)
                }.onFailure { Log.e(TAG, "Cannot save", it) }.getOrDefault(false)
            }
            setBusy(false)
            Toast.makeText(this@EditActivity, if (ok) R.string.edit_saved else R.string.edit_save_error, Toast.LENGTH_LONG).show()
            if (ok) finish()
        }
    }

    /** Saves [bitmap] as a new photo next to the original. */
    private fun saveCopy(source: Uri, bitmap: Bitmap): Boolean {
        val folder = SavedFolder(relativePath = folderOf(source) ?: PhotoStorage.current(this).relativePath ?: "Pictures")
        val name = "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + "_retouche.jpg"
        val target = PhotoStorage.newImage(this, name, "image/jpeg", System.currentTimeMillis(), folder) ?: return false
        val temp = File.createTempFile("edit", ".jpg", cacheDir)
        return try {
            temp.writeBytes(ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray())
            PhotoExif.write(temp, exifTags, bitmap.width, bitmap.height)
            temp.inputStream().use { it.copyTo(target.stream) }
            target.commit()
            true
        } catch (e: Exception) {
            target.abort()
            throw e
        } finally {
            temp.delete()
        }
    }

    /** Folder of a library photo, e.g. "DCIM/Camera". */
    private fun folderOf(uri: Uri): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0)?.trim('/') else null }
        } else {
            @Suppress("DEPRECATION")
            val root = android.os.Environment.getExternalStorageDirectory().absolutePath
            @Suppress("DEPRECATION")
            contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { File(it).parent?.removePrefix(root)?.trim('/') } else null }
        }
    }.getOrNull()

    companion object {
        private const val TAG = "EditActivity"
        private const val MAX_SIDE = 3000
    }
}
