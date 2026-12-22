package com.example.photos

import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import android.content.Intent
import android.os.Bundle
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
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
        binding.backButton.setOnClickListener { if (selected.isNotEmpty()) clearSelection() else finish() }
        binding.headerDeleteButton.setOnClickListener { photoDeleter.confirmAndDelete(selected.toList()) }
        onBackPressedDispatcher.addCallback(this, clearSelectionOnBack)
        binding.permissionButton.setOnClickListener { permissionLauncher.launch(Gallery.permissions) }

        binding.newFolderButton.visibility = View.GONE
        binding.pickFolderButton.visibility = View.GONE
        binding.showHiddenButton.visibility = View.VISIBLE
        binding.showHiddenButton.setOnClickListener {
            Gallery.showAllHidden(this)
            load()
        }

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
                val (folders, hiddenCount) = withContext(Dispatchers.IO) {
                    Gallery.folders(this@GalleryActivity) to Gallery.hiddenCount(this@GalleryActivity)
                }
                binding.subtitle.text = resources.getQuantityString(R.plurals.folder_count, folders.size, folders.size)
                binding.list.adapter = FolderAdapter(folders, onDelete = { askDelete(it) }) { openFolder(it) }
                binding.footer.visibility = if (hiddenCount > 0) View.VISIBLE else View.GONE
                binding.showHiddenButton.text =
                    resources.getQuantityString(R.plurals.gallery_show_hidden, hiddenCount, hiddenCount)
                showEmpty(folders.isEmpty(), R.string.gallery_empty)
            } else {
                val photos = withContext(Dispatchers.IO) { Gallery.photos(this@GalleryActivity, bucket) }
                binding.subtitle.text = resources.getQuantityString(R.plurals.photo_count, photos.size, photos.size)
                selected.retainAll(photos.toSet())
                binding.list.adapter = PhotoGridAdapter(
                    photos, selected,
                    onClick = { position ->
                        if (selected.isEmpty()) openPhoto(bucket, position) else toggle(photos[position], position)
                    },
                    onLongClick = { position -> toggle(photos[position], position) },
                )
                updateSelectionHeader()
                showEmpty(photos.isEmpty(), R.string.folder_empty)
            }
        }
    }

    private fun showEmpty(empty: Boolean, text: Int) {
        binding.empty.setText(text)
        binding.empty.visibility = if (empty) View.VISIBLE else View.GONE
    }

    // --- Select and delete photos (photo grid) ---

    private val selected = linkedSetOf<android.net.Uri>()

    private val photoDeleter = PhotoDeleter(this) { deleted ->
        if (deleted) selected.clear()
        load()
    }

    /** System "back" leaves the selection first. */
    private val clearSelectionOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = clearSelection()
    }

    private fun toggle(uri: android.net.Uri, position: Int) {
        if (!selected.remove(uri)) selected += uri
        binding.list.adapter?.notifyItemChanged(position)
        updateSelectionHeader()
    }

    private fun clearSelection() {
        selected.clear()
        binding.list.adapter?.notifyDataSetChanged()
        updateSelectionHeader()
    }

    private fun updateSelectionHeader() {
        if (bucketId == null) return
        val n = selected.size
        clearSelectionOnBack.isEnabled = n > 0
        binding.headerDeleteButton.visibility = if (n > 0) View.VISIBLE else View.GONE
        if (n > 0) {
            binding.title.text = resources.getQuantityString(R.plurals.photos_selected, n, n)
        } else {
            binding.title.text = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.gallery_title)
        }
    }

    // --- Delete a folder ---

    /** Folder waiting for the system "delete these photos?" confirmation (Android 11+). */
    private var pendingDelete: PhotoFolder? = null

    private val systemDelete =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val folder = pendingDelete ?: return@registerForActivityResult
            pendingDelete = null
            if (result.resultCode == RESULT_OK) {
                PhotoStorage.deleteEmptyDir(folder.path)
                toast(getString(R.string.folder_deleted_with_photos, folder.name))
            } else {
                toast(getString(R.string.folder_delete_cancelled))
            }
            load()
        }

    private fun askDelete(folder: PhotoFolder) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.folder_delete_title, folder.name))
            .setMessage(
                resources.getQuantityString(R.plurals.folder_delete_message, folder.count, folder.count, folder.path)
            )
            .setPositiveButton(
                resources.getQuantityString(R.plurals.folder_delete_with_photos, folder.count, folder.count)
            ) { _, _ -> deleteWithPhotos(folder) }
            .setNegativeButton(R.string.folder_delete_list_only) { _, _ ->
                Gallery.hide(this, folder.bucketId)
                toast(getString(R.string.gallery_hidden_removed, folder.name))
                load()
            }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteWithPhotos(folder: PhotoFolder) {
        lifecycleScope.launch {
            val notDeleted = withContext(Dispatchers.IO) {
                val photos = Gallery.photos(this@GalleryActivity, folder.bucketId)
                PhotoStorage.deleteMediaUris(this@GalleryActivity, photos).also {
                    if (it.isEmpty()) PhotoStorage.deleteEmptyDir(folder.path)
                }
            }
            when {
                notDeleted.isEmpty() -> {
                    toast(getString(R.string.folder_deleted_with_photos, folder.name))
                    load()
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    // Photos created by another app: Android asks the user once for all of them
                    pendingDelete = folder
                    val request = MediaStore.createDeleteRequest(contentResolver, notDeleted)
                    systemDelete.launch(IntentSenderRequest.Builder(request.intentSender).build())
                }
                else -> {
                    toast(resources.getQuantityString(R.plurals.folder_delete_partial_gallery, notDeleted.size, notDeleted.size))
                    load()
                }
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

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
    private val onDelete: (PhotoFolder) -> Unit,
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
        holder.binding.deleteButton.setOnClickListener { onDelete(folder) }
    }
}

private class PhotoGridAdapter(
    val photos: List<android.net.Uri>,
    /** Selected photos (managed by the activity). */
    val selected: Set<android.net.Uri>,
    private val onClick: (Int) -> Unit,
    private val onLongClick: (Int) -> Unit,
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
        holder.image.foreground = if (photos[position] in selected) {
            holder.image.context.getDrawable(R.drawable.photo_selected)
        } else {
            null
        }
        holder.image.setOnClickListener { onClick(holder.bindingAdapterPosition) }
        holder.image.setOnLongClickListener {
            onLongClick(holder.bindingAdapterPosition)
            true
        }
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
