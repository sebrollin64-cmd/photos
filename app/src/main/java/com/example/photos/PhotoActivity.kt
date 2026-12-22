package com.example.photos

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.load
import com.example.photos.databinding.ActivityPhotoBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/** One photo or video full screen; swipe left/right for the others of the same folder. */
class PhotoActivity : ComponentActivity() {

    companion object {
        const val EXTRA_BUCKET_ID = "bucket_id"
        const val EXTRA_POSITION = "position"
    }

    private lateinit var binding: ActivityPhotoBinding

    private val current: Uri? get() = photos.getOrNull(binding.pager.currentItem)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPhotoBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.backButton.setOnClickListener { finish() }
        binding.shareButton.setOnClickListener { current?.let { PhotoActions.share(this, listOf(it)) } }
        binding.deleteButton.setOnClickListener { current?.let { deleter.confirmAndDelete(listOf(it)) } }
        binding.favoriteButton.setOnClickListener {
            val uri = current ?: return@setOnClickListener
            val now = Gallery.toggleFavorite(this, uri)
            Toast.makeText(this, if (now) R.string.favorite_added else R.string.favorite_removed, Toast.LENGTH_SHORT).show()
            updateActions()
        }
        binding.editButton.setOnClickListener {
            current?.let { startActivity(Intent(this, EditActivity::class.java).setData(it)) }
        }
        binding.infoButton.setOnClickListener { askLocationThenShowInfo() }
        binding.pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) = updateActions()
        })
        load(savedInstanceState?.getInt(EXTRA_POSITION) ?: intent.getIntExtra(EXTRA_POSITION, 0))
    }

    private var photos: List<Uri> = emptyList()
    private var loaded = false

    override fun onResume() {
        super.onResume()
        // Back from the editor: the edited copy is a new photo of the folder
        if (loaded) load(binding.pager.currentItem)
    }

    /** After a deletion: reload and stay at the same place. */
    private val deleter = PhotoDeleter(this) { deleted ->
        if (deleted) load(binding.pager.currentItem)
    }

    private fun load(start: Int) {
        val bucketId = intent.getLongExtra(EXTRA_BUCKET_ID, 0)
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { Gallery.photos(this@PhotoActivity, bucketId) }
            if (list.isEmpty()) {
                finish()
                return@launch
            }
            loaded = true
            if (list == photos) return@launch
            photos = list
            binding.pager.adapter = PagerAdapter(photos) { playVideo(it) }
            binding.pager.setCurrentItem(start.coerceIn(0, photos.size - 1), false)
            updateActions()
        }
    }

    private fun updateActions() {
        val uri = current ?: return
        binding.counter.text = "${binding.pager.currentItem + 1} / ${photos.size}"
        val favorite = Gallery.isFavorite(this, uri)
        binding.favoriteButton.setCompoundDrawablesWithIntrinsicBounds(
            0, if (favorite) R.drawable.ic_favorite else R.drawable.ic_favorite_border, 0, 0,
        )
        // The editor is for photos only
        val video = Gallery.isVideo(uri)
        binding.editButton.alpha = if (video) 0.3f else 1f
        binding.editButton.isEnabled = !video
    }

    private fun playVideo(uri: Uri) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { Toast.makeText(this, R.string.no_video_player, Toast.LENGTH_LONG).show() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(EXTRA_POSITION, binding.pager.currentItem)
    }

    // --- Info ---

    /** Android 10+ hides the place where a photo was taken unless the app is allowed to see it. */
    private val locationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { showInfo() }

    private fun askLocationThenShowInfo() {
        val prefs = PhotoStorage.prefs(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !prefs.getBoolean("asked_media_location", false) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            prefs.edit().putBoolean("asked_media_location", true).apply()
            locationPermission.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        } else {
            showInfo()
        }
    }

    private fun showInfo() {
        val uri = current ?: return
        lifecycleScope.launch {
            val (text, place) = withContext(Dispatchers.IO) { readInfo(uri) }
            val dialog = AlertDialog.Builder(this@PhotoActivity)
                .setTitle(R.string.info_title)
                .setMessage(text)
                .setPositiveButton(android.R.string.ok, null)
            if (place != null) {
                dialog.setNeutralButton(R.string.info_map) { _, _ ->
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${place.first},${place.second}?q=${place.first},${place.second}")))
                    }
                }
            }
            dialog.show()
        }
    }

    /** Text to show, and the place (latitude, longitude) if known. */
    private fun readInfo(uri: Uri): Pair<String, Pair<Double, Double>?> {
        val lines = ArrayList<String>()
        @Suppress("DEPRECATION")
        val pathColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.MediaColumns.DATA
        val video = Gallery.isVideo(uri)
        runCatching {
            contentResolver.query(
                uri,
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
                    "datetaken", MediaStore.MediaColumns.DATE_ADDED, pathColumn,
                    if (video) "duration" else MediaStore.MediaColumns.SIZE,
                ),
                null, null, null,
            )?.use { c ->
                if (!c.moveToFirst()) return@use
                val date = c.getLong(4).takeIf { it > 0 } ?: (c.getLong(5) * 1000)
                lines += getString(R.string.info_name, c.getString(0) ?: "?")
                if (date > 0) lines += getString(
                    R.string.info_date,
                    DateFormat.getLongDateFormat(this).format(Date(date)) + " · " + DateFormat.getTimeFormat(this).format(Date(date)),
                )
                if (c.getInt(2) > 0) {
                    val mp = c.getInt(2).toLong() * c.getInt(3) / 1_000_000.0
                    lines += getString(R.string.info_size, c.getInt(2), c.getInt(3), mp)
                }
                if (video && c.getLong(7) > 0) {
                    val s = c.getLong(7) / 1000
                    lines += getString(R.string.info_duration, s / 60, s % 60)
                }
                lines += getString(R.string.info_weight, Formatter.formatShortFileSize(this, c.getLong(1)))
                c.getString(6)?.let { lines += getString(R.string.info_folder, it.trim('/')) }
            }
        }
        var place: Pair<Double, Double>? = null
        if (!video) runCatching {
            val source = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
            ) MediaStore.setRequireOriginal(uri) else uri
            contentResolver.openInputStream(source)?.use { input ->
                val exif = ExifInterface(input)
                val camera = listOfNotNull(exif.getAttribute(ExifInterface.TAG_MAKE), exif.getAttribute(ExifInterface.TAG_MODEL))
                    .joinToString(" ").trim()
                if (camera.isNotEmpty()) lines += getString(R.string.info_camera, camera)
                val settings = listOfNotNull(
                    exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.toDoubleOrNull()?.let { "f/%.1f".format(it) },
                    exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.toDoubleOrNull()?.let {
                        if (it < 1) "1/${(1 / it).toInt()} s" else "%.1f s".format(it)
                    },
                    exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" },
                    exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 }?.let { "%.1f mm".format(it) },
                )
                if (settings.isNotEmpty()) lines += getString(R.string.info_settings, settings.joinToString(" · "))
                exif.latLong?.let { ll ->
                    place = ll[0] to ll[1]
                    lines += getString(R.string.info_place, ll[0], ll[1])
                }
            }
        }
        return lines.joinToString("\n\n") to place
    }

    // --- Pages ---

    private class PagerAdapter(
        private val photos: List<Uri>,
        private val onPlay: (Uri) -> Unit,
    ) : RecyclerView.Adapter<PagerAdapter.Holder>() {
        class Holder(root: FrameLayout, val image: ZoomImageView, val play: ImageView) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val root = FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            val image = ZoomImageView(parent.context)
            root.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val size = (88 * parent.resources.displayMetrics.density).toInt()
            val play = ImageView(parent.context).apply {
                setImageResource(R.drawable.ic_play_big)
                contentDescription = parent.context.getString(R.string.play_video)
            }
            root.addView(play, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            return Holder(root, image, play)
        }

        override fun getItemCount() = photos.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val uri = photos[position]
            holder.image.load(uri) { size(2560) } // sharp enough to zoom in
            holder.play.visibility = if (Gallery.isVideo(uri)) View.VISIBLE else View.GONE
            holder.play.setOnClickListener { onPlay(uri) }
        }
    }
}
