package com.example.photos

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.photos.databinding.ActivityListBinding
import com.example.photos.databinding.ItemFolderBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Gallery screen. Without a folder: the list of folders.
 * With [EXTRA_BUCKET_ID]: the grid of that folder's photos only.
 */
class GalleryActivity : ComponentActivity() {

    companion object {
        const val EXTRA_BUCKET_ID = "bucket_id"
        const val EXTRA_TITLE = "title"
    }

    private lateinit var binding: ActivityListBinding
    private val bucketId: Long? by lazy {
        intent.getLongExtra(EXTRA_BUCKET_ID, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { load() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.title.text = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.gallery_title)
        binding.backButton.setOnClickListener { finish() }
        binding.permissionButton.setOnClickListener { permissionLauncher.launch(Gallery.permissions) }

        binding.list.layoutManager = if (bucketId == null) {
            LinearLayoutManager(this)
        } else {
            GridLayoutManager(this, 3)
        }

        if (Gallery.access(this) == Gallery.Access.NONE) {
            permissionLauncher.launch(Gallery.permissions)
        }
    }

    override fun onResume() {
        super.onResume()
        load() // refresh: photos may have been taken or moved meanwhile
    }

    private fun load() {
        val access = Gallery.access(this)
        binding.banner.visibility = if (access == Gallery.Access.FULL) View.GONE else View.VISIBLE
        binding.bannerText.setText(
            if (access == Gallery.Access.PARTIAL) R.string.gallery_partial else R.string.gallery_no_permission
        )
        if (access == Gallery.Access.NONE) {
            binding.list.adapter = null
            binding.empty.visibility = View.GONE
            return
        }

        val bucket = bucketId
        lifecycleScope.launch {
            if (bucket == null) {
                val folders = withContext(Dispatchers.IO) { Gallery.folders(this@GalleryActivity) }
                binding.subtitle.text = resources.getQuantityString(R.plurals.folder_count, folders.size, folders.size)
                binding.list.adapter = FolderAdapter(folders) { openFolder(it) }
                showEmpty(folders.isEmpty(), R.string.gallery_empty)
            } else {
                val photos = withContext(Dispatchers.IO) { Gallery.photos(this@GalleryActivity, bucket) }
                binding.subtitle.text = resources.getQuantityString(R.plurals.photo_count, photos.size, photos.size)
                binding.list.adapter = PhotoGridAdapter(photos) { position -> openPhoto(bucket, position) }
                showEmpty(photos.isEmpty(), R.string.folder_empty)
            }
        }
    }

    private fun showEmpty(empty: Boolean, text: Int) {
        binding.empty.setText(text)
        binding.empty.visibility = if (empty) View.VISIBLE else View.GONE
    }

    private fun openFolder(folder: PhotoFolder) {
        startActivity(
            Intent(this, GalleryActivity::class.java)
                .putExtra(EXTRA_BUCKET_ID, folder.bucketId)
                .putExtra(EXTRA_TITLE, folder.name)
        )
    }

    private fun openPhoto(bucket: Long, position: Int) {
        startActivity(
            Intent(this, PhotoActivity::class.java)
                .putExtra(PhotoActivity.EXTRA_BUCKET_ID, bucket)
                .putExtra(PhotoActivity.EXTRA_POSITION, position)
        )
    }
}

private class FolderAdapter(
    private val folders: List<PhotoFolder>,
    private val onClick: (PhotoFolder) -> Unit,
) : RecyclerView.Adapter<FolderAdapter.Holder>() {

    class Holder(val binding: ItemFolderBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemFolderBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = folders.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val folder = folders[position]
        val ctx = holder.binding.root.context
        holder.binding.name.text = folder.name
        holder.binding.details.text = buildString {
            append(ctx.resources.getQuantityString(R.plurals.photo_count, folder.count, folder.count))
            if (folder.path.isNotEmpty()) append(" · ").append(folder.path)
        }
        holder.binding.destinationBadge.visibility = if (folder.isDestination) View.VISIBLE else View.GONE
        holder.binding.cover.load(folder.cover) { crossfade(true) }
        holder.binding.root.setOnClickListener { onClick(folder) }
    }
}

private class PhotoGridAdapter(
    private val photos: List<android.net.Uri>,
    private val onClick: (Int) -> Unit,
) : RecyclerView.Adapter<PhotoGridAdapter.Holder>() {

    class Holder(val image: SquareImageView) : RecyclerView.ViewHolder(image)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val image = SquareImageView(parent.context).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0).apply {
                val m = (1 * resources.displayMetrics.density).toInt()
                setMargins(m, m, m, m)
            }
            setBackgroundColor(0xFF222222.toInt())
        }
        return Holder(image)
    }

    override fun getItemCount() = photos.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.image.load(photos[position]) { crossfade(true) }
        holder.image.setOnClickListener { onClick(holder.bindingAdapterPosition) }
    }
}

/** Image as tall as it is wide, for the photo grid. */
class SquareImageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : android.widget.ImageView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}
