package com.example.photos

import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.GradientDrawable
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
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.photos.databinding.ActivityFoldersBinding
import com.example.photos.databinding.ItemFolderCardBinding
import com.example.photos.databinding.ItemNewFolderCardBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Mes dossiers": the folders where photos can be saved, as cards with their last photo.
 * Touch = save the next photos there, "+" = new folder, ⋮ = rename or delete.
 */
class FoldersActivity : ComponentActivity() {

    companion object {
        /** Opens the "new folder" window right away. */
        const val EXTRA_NEW = "new"

        /** Emoji shown on an empty folder, chosen from words of its name. */
        private val EMOJIS = listOf(
            listOf("vacance", "plage", "mer", "été") to "🏖",
            listOf("voyage", "trip", "vol") to "✈️",
            listOf("famil", "parent", "enfant") to "👨‍👩‍👧",
            listOf("bébé", "bebe", "naissance") to "👶",
            listOf("chat", "chien", "animal", "animaux") to "🐾",
            listOf("travail", "boulot", "bureau", "pro") to "💼",
            listOf("fête", "fete", "anniv", "soirée") to "🎉",
            listOf("noël", "noel") to "🎄",
            listOf("mariage") to "💍",
            listOf("recette", "cuisine", "repas", "resto") to "🍽",
            listOf("maison", "déco", "jardin", "travaux") to "🏠",
            listOf("sport", "foot", "match", "vélo") to "⚽",
            listOf("ami", "copain", "pote") to "🤗",
            listOf("nature", "montagne", "rando", "fleur") to "🌿",
            listOf("voiture", "auto", "moto") to "🚗",
            listOf("document", "papier", "facture", "ticket") to "🧾",
        )
        private val COLORS = intArrayOf(
            0xFF5C6BC0.toInt(), 0xFF26A69A.toInt(), 0xFFEF5350.toInt(), 0xFFAB47BC.toInt(),
            0xFF42A5F5.toInt(), 0xFFFF7043.toInt(), 0xFF66BB6A.toInt(), 0xFFEC407A.toInt(),
        )
        private val SUGGESTIONS = listOf(
            "🏖 Vacances", "👨‍👩‍👧 Famille", "🐾 Animaux", "🎉 Fêtes", "✈️ Voyages",
            "💼 Travail", "🍽 Recettes", "🏠 Maison", "🧾 Documents",
        )

        fun emojiFor(name: String): String {
            val n = name.lowercase()
            return EMOJIS.firstOrNull { (words, _) -> words.any { n.contains(it) } }?.second ?: "📁"
        }
    }

    private lateinit var binding: ActivityFoldersBinding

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
        binding = ActivityFoldersBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backButton.setOnClickListener { finish() }
        binding.list.layoutManager = GridLayoutManager(this, 2)
        binding.pickFolderButton.setOnClickListener { folderPicker.launch(null) }

        // To show photo counts and covers for folders filled by other apps
        if (Gallery.access(this) == Gallery.Access.NONE) readPermission.launch(Gallery.permissions)
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_NEW, false)) askNewFolderName()
    }

    override fun onResume() {
        super.onResume()
        // Back from the settings screen: finish what we were asked to do
        waitingForAccess?.let { action ->
            waitingForAccess = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && android.os.Environment.isExternalStorageManager()) {
                action()
            } else {
                toast(getString(R.string.folder_delete_access_denied))
            }
        }
        load()
    }

    private class Row(val folder: SavedFolder, val count: Int, val cover: Uri?, val isCurrent: Boolean)

    private fun load() {
        lifecycleScope.launch {
            val current = PhotoStorage.current(this@FoldersActivity)
            binding.currentName.text = PhotoStorage.name(current)
            val rows = withContext(Dispatchers.IO) {
                PhotoStorage.folders(this@FoldersActivity).map { f ->
                    val path = f.relativePath
                    if (path != null) {
                        val (count, cover) = Gallery.summaryOf(this@FoldersActivity, path)
                        Row(f, count, cover, f.id == current.id)
                    } else {
                        val photos = PhotoStorage.photosIn(this@FoldersActivity, f)
                        Row(f, photos.size, photos.lastOrNull(), f.id == current.id)
                    }
                }
            }
            binding.list.adapter = Adapter(rows)
        }
    }

    // --- Choose ---

    private fun choose(folder: SavedFolder) {
        if (AutoMove.isEnabled(this) && AutoMove.isSourceFolder(this, folder)) {
            toast(getString(R.string.auto_move_camera_folder))
            return
        }
        PhotoStorage.select(this, folder)
        toast(getString(R.string.folder_chosen, PhotoStorage.name(folder)))
        finish()
    }

    // --- Create ---

    /** Text field with name ideas under it. */
    private fun nameField(initial: String, withIdeas: Boolean): Pair<View, EditText> {
        val d = resources.displayMetrics.density
        val input = EditText(this).apply {
            hint = getString(R.string.new_folder_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine()
            setText(initial)
            setSelection(initial.length)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
            addView(input)
        }
        if (withIdeas) {
            box.addView(TextView(this).apply {
                setText(R.string.new_folder_ideas)
                textSize = 13f
                setPadding(0, (12 * d).toInt(), 0, (6 * d).toInt())
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (idea in SUGGESTIONS) {
                row.addView(TextView(this).apply {
                    text = idea
                    textSize = 14f
                    setBackgroundResource(R.drawable.suggestion_chip)
                    setPadding((12 * d).toInt(), (7 * d).toInt(), (12 * d).toInt(), (7 * d).toInt())
                    setOnClickListener {
                        val name = idea.substringAfter(' ')
                        input.setText(name)
                        input.setSelection(name.length)
                    }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = (8 * d).toInt()
                })
            }
            box.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            })
        }
        return box to input
    }

    private fun askNewFolderName() {
        val (view, input) = nameField("", withIdeas = true)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.new_folder_title)
            .setMessage(R.string.new_folder_message)
            .setView(view)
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
                    toast(getString(R.string.new_folder_done, PhotoStorage.name(folder)))
                    finish()
                }
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    // --- Rename ---

    private fun askRename(folder: SavedFolder) {
        if (folder.treeUri != null) {
            toast(getString(R.string.rename_picked_folder))
            return
        }
        val (view, input) = nameField(PhotoStorage.name(folder), withIdeas = false)
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.rename_title, PhotoStorage.name(folder)))
            .setView(view)
            .setPositiveButton(R.string.rename, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text.toString()
                val error = PhotoStorage.checkName(name)
                if (error != null) {
                    input.error = error
                    return@setOnClickListener
                }
                dialog.dismiss()
                withAllFilesAccess(R.string.rename_need_access) { rename(folder, name) }
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun rename(folder: SavedFolder, name: String) {
        lifecycleScope.launch {
            val (renamed, error) = withContext(Dispatchers.IO) { PhotoStorage.rename(this@FoldersActivity, folder, name) }
            if (renamed != null) toast(getString(R.string.renamed, PhotoStorage.name(renamed))) else toast(error ?: "")
            load()
        }
    }

    /** Action to run once "All files access" is granted. */
    private var waitingForAccess: (() -> Unit)? = null

    /**
     * Android 11+: an app may only rename or delete a folder (and the hidden files Android
     * leaves in it, such as trashed photos) with "All files access". Asks for it first if needed.
     */
    private fun withAllFilesAccess(message: Int, withoutAccess: (() -> Unit)? = null, action: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || android.os.Environment.isExternalStorageManager()) {
            action()
            return
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.auto_move_dialog_title)
            .setMessage(message)
            .setPositiveButton(R.string.open_settings) { _, _ ->
                waitingForAccess = action
                runCatching {
                    startActivity(
                        Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                    )
                }.onFailure {
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
        if (withoutAccess != null) {
            dialog.setNegativeButton(R.string.folder_delete_without_access) { _, _ -> withoutAccess() }
                .setNeutralButton(android.R.string.cancel, null)
        } else {
            dialog.setNegativeButton(android.R.string.cancel, null)
        }
        dialog.show()
    }

    // --- ⋮ on a card ---

    private fun showActions(anchor: View, row: Row) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, R.string.folder_use)
            menu.add(0, 2, 1, R.string.rename)
            menu.add(0, 3, 2, R.string.folder_delete)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> choose(row.folder)
                    2 -> askRename(row.folder)
                    3 -> askDelete(row)
                }
                true
            }
            show()
        }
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
        val count = row.count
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

    private fun deleteWithAccess(folder: SavedFolder) {
        if (folder.treeUri != null) {
            deleteWithPhotos(folder)
            return
        }
        withAllFilesAccess(R.string.folder_delete_need_access, withoutAccess = { deleteWithPhotos(folder) }) {
            deleteWithPhotos(folder)
        }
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

    private inner class Adapter(private val rows: List<Row>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        inner class NewHolder(val b: ItemNewFolderCardBinding) : RecyclerView.ViewHolder(b.root)
        inner class Holder(val b: ItemFolderCardBinding) : RecyclerView.ViewHolder(b.root)

        // First card: "+ Nouveau dossier"
        override fun getItemViewType(position: Int) = if (position == 0) 0 else 1
        override fun getItemCount() = rows.size + 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) {
                NewHolder(ItemNewFolderCardBinding.inflate(inflater, parent, false))
            } else {
                Holder(ItemFolderCardBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is NewHolder) {
                holder.b.card.setOnClickListener { askNewFolderName() }
                return
            }
            val row = rows[position - 1]
            val b = (holder as Holder).b
            val name = PhotoStorage.name(row.folder)
            b.name.text = name
            b.details.text = if (row.count == 0) {
                getString(R.string.folder_empty_card)
            } else {
                resources.getQuantityString(R.plurals.photo_count, row.count, row.count)
            }
            b.currentBadge.visibility = if (row.isCurrent) View.VISIBLE else View.GONE
            b.card.setBackgroundResource(if (row.isCurrent) R.drawable.folder_card_current else R.drawable.folder_card)
            // Rounded top corners, coloured from the name
            val r = 16 * resources.displayMetrics.density
            b.cover.background = GradientDrawable().apply {
                setColor(COLORS[Math.floorMod(name.hashCode(), COLORS.size)])
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            b.cover.clipToOutline = true
            if (row.cover != null) {
                b.emoji.visibility = View.GONE
                b.cover.load(row.cover) { crossfade(true) }
            } else {
                b.cover.setImageDrawable(null)
                b.emoji.visibility = View.VISIBLE
                b.emoji.text = emojiFor(name)
            }
            b.card.setOnClickListener { choose(row.folder) }
            b.moreButton.setOnClickListener { showActions(it, row) }
        }
    }
}
