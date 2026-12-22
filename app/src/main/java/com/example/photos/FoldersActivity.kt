package com.example.photos

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.photos.databinding.ActivityListBinding
import com.example.photos.databinding.ItemSavedFolderBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Mes dossiers": the list of destination folders.
 * Tap = save photos there, + = new folder, trash = remove (with or without its photos).
 */
class FoldersActivity : ComponentActivity() {

    private lateinit var binding: ActivityListBinding

    /** Folder waiting for the system "delete these photos?" confirmation (Android 11+). */
    private var pendingDelete: SavedFolder? = null

    private val folderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) addPickedFolder(uri)
        }

    private val readPermission =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { load() }

    private val systemDelete =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val folder = pendingDelete ?: return@registerForActivityResult
            pendingDelete = null
            if (result.resultCode == RESULT_OK) {
                lifecycleScope.launch {
                    val gone = withContext(Dispatchers.IO) { PhotoStorage.deleteFolderIfEmpty(this@FoldersActivity, folder) }
                    removeFromList(folder, deletedMessage(folder, gone))
                }
            } else {
                toast(getString(R.string.folder_delete_cancelled))
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.title.setText(R.string.folders_title)
        binding.backButton.setOnClickListener { finish() }
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.footer.visibility = View.VISIBLE
        binding.newFolderButton.setOnClickListener { askNewFolderName() }
        binding.pickFolderButton.setOnClickListener { folderPicker.launch(null) }

        // To show photo counts and covers for folders filled by other apps
        if (Gallery.access(this) == Gallery.Access.NONE) readPermission.launch(Gallery.permissions)
    }

    override fun onResume() {
        super.onResume()
        // Back from the settings screen: delete the folder we were asked to
        waitingForAccess?.let { folder ->
            waitingForAccess = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && android.os.Environment.isExternalStorageManager()) {
                deleteWithPhotos(folder)
            } else {
                toast(getString(R.string.folder_delete_access_denied))
            }
        }
        load()
    }

    private class Row(val folder: SavedFolder, val photos: List<Uri>, val isCurrent: Boolean)

    private fun load() {
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) {
                val current = PhotoStorage.current(this@FoldersActivity)
                PhotoStorage.folders(this@FoldersActivity).map {
                    Row(it, PhotoStorage.photosIn(this@FoldersActivity, it), it.id == current.id)
                }
            }
            binding.subtitle.setText(R.string.folders_subtitle)
            binding.list.adapter = Adapter(rows)
        }
    }

    // --- Choose ---

    private fun choose(folder: SavedFolder) {
        PhotoStorage.select(this, folder)
        if (AutoMove.isEnabled(this) && AutoMove.isSourceFolder(this, folder)) {
            AutoMove.disable(this)
            toast(getString(R.string.auto_move_camera_folder))
        } else {
            toast(getString(R.string.folder_chosen, PhotoStorage.displayPath(folder)))
        }
        finish()
    }

    // --- Create ---

    private fun askNewFolderName() {
        val input = EditText(this).apply {
            hint = getString(R.string.new_folder_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine()
        }
        val container = FrameLayout(this).apply {
            val m = (20 * resources.displayMetrics.density).toInt()
            setPadding(m, m / 2, m, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.new_folder_title)
            .setMessage(R.string.new_folder_message)
            .setView(container)
            .setPositiveButton(R.string.new_folder_create, null) // set below, to keep the dialog open on error
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString()
                val error = PhotoStorage.checkNewName(this, name)
                if (error != null) {
                    input.error = error
                } else {
                    val folder = PhotoStorage.create(this, name)
                    dialog.dismiss()
                    if (AutoMove.isEnabled(this) && AutoMove.isSourceFolder(this, folder)) AutoMove.disable(this)
                    toast(getString(R.string.new_folder_done, PhotoStorage.displayPath(folder)))
                    finish()
                }
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun addPickedFolder(uri: Uri) {
        try {
            // Keep access to the folder after the app or the phone restarts
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: SecurityException) {
            Log.e("Folders", "Cannot keep access to the folder", e)
            toast("Ce dossier ne peut pas être utilisé")
            return
        }
        choose(SavedFolder(treeUri = uri))
    }

    // --- Delete ---

    private fun askDelete(row: Row) {
        val folder = row.folder
        if (PhotoStorage.folders(this).size <= 1) {
            toast(getString(R.string.folder_keep_one))
            return
        }
        val count = row.photos.size
        val name = PhotoStorage.name(folder)
        val builder = AlertDialog.Builder(this)
            .setTitle(getString(R.string.folder_delete_title, name))
            .setNeutralButton(android.R.string.cancel, null)
            .setNegativeButton(R.string.folder_delete_list_only) { _, _ ->
                removeFromList(folder, getString(R.string.folder_removed, name))
            }
        if (count > 0) {
            builder.setMessage(
                resources.getQuantityString(R.plurals.folder_delete_message, count, count, PhotoStorage.displayPath(folder))
            ).setPositiveButton(
                resources.getQuantityString(R.plurals.folder_delete_with_photos, count, count)
            ) { _, _ -> confirmAgain(folder, count) }
        } else {
            builder.setMessage(getString(R.string.folder_delete_message_empty, PhotoStorage.displayPath(folder)))
                .setPositiveButton(R.string.folder_delete_empty) { _, _ -> confirmAgain(folder, count) }
        }
        builder.show()
    }

    /** Second confirmation: deleting from the phone can't be undone. */
    private fun confirmAgain(folder: SavedFolder, count: Int) {
        val message = if (count > 0) {
            resources.getQuantityString(R.plurals.folder_delete_sure_message, count, count, PhotoStorage.name(folder))
        } else {
            getString(R.string.folder_delete_sure_message_empty, PhotoStorage.name(folder))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.folder_delete_sure_title)
            .setMessage(message)
            .setPositiveButton(R.string.folder_delete_sure_yes) { _, _ -> deleteWithAccess(folder) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Folder to delete once "All files access" is granted. */
    private var waitingForAccess: SavedFolder? = null

    /**
     * Android 11+: an app may only delete a folder (and the hidden files Android leaves in it,
     * such as trashed photos) with "All files access". Asks for it first if needed.
     */
    private fun deleteWithAccess(folder: SavedFolder) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || folder.treeUri != null ||
            android.os.Environment.isExternalStorageManager()
        ) {
            deleteWithPhotos(folder)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.auto_move_dialog_title)
            .setMessage(R.string.folder_delete_need_access)
            .setPositiveButton(R.string.open_settings) { _, _ ->
                waitingForAccess = folder
                runCatching {
                    startActivity(
                        android.content.Intent(
                            android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:$packageName"),
                        )
                    )
                }.onFailure {
                    startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
            .setNegativeButton(R.string.folder_delete_without_access) { _, _ -> deleteWithPhotos(folder) }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteWithPhotos(folder: SavedFolder) {
        lifecycleScope.launch {
            var gone = false
            val notDeleted = withContext(Dispatchers.IO) {
                PhotoStorage.deletePhotos(this@FoldersActivity, folder).also {
                    if (it.isEmpty()) gone = PhotoStorage.deleteFolderIfEmpty(this@FoldersActivity, folder)
                }
            }
            when {
                notDeleted.isEmpty() -> removeFromList(folder, deletedMessage(folder, gone))
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && folder.treeUri == null -> {
                    // Photos created by another app: Android asks the user once for all of them
                    pendingDelete = folder
                    val request = android.provider.MediaStore.createDeleteRequest(contentResolver, notDeleted)
                    systemDelete.launch(IntentSenderRequest.Builder(request.intentSender).build())
                }
                else -> {
                    toast(resources.getQuantityString(R.plurals.folder_delete_partial, notDeleted.size, notDeleted.size))
                    load()
                }
            }
        }
    }

    private fun deletedMessage(folder: SavedFolder, gone: Boolean) = getString(
        if (gone) R.string.folder_deleted_with_photos else R.string.folder_photos_deleted_dir_kept,
        PhotoStorage.name(folder),
    )

    private fun removeFromList(folder: SavedFolder, message: String) {
        PhotoStorage.remove(this, folder)
        toast(message)
        load()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private inner class Adapter(private val rows: List<Row>) : RecyclerView.Adapter<Adapter.Holder>() {
        inner class Holder(val b: ItemSavedFolderBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemSavedFolderBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            val b = holder.b
            b.name.text = PhotoStorage.name(row.folder)
            b.details.text = buildString {
                append(resources.getQuantityString(R.plurals.photo_count, row.photos.size, row.photos.size))
                append(" · ").append(PhotoStorage.displayPath(row.folder))
            }
            b.currentBadge.visibility = if (row.isCurrent) View.VISIBLE else View.GONE
            if (row.photos.isNotEmpty()) {
                b.cover.load(row.photos.last()) { crossfade(true) }
            } else {
                b.cover.setImageResource(R.drawable.ic_folder)
            }
            b.root.setOnClickListener { choose(row.folder) }
            b.deleteButton.setOnClickListener { askDelete(row) }
        }
    }
}
