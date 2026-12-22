package com.example.photos

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * A destination folder in the user's list.
 * Either a path in the phone storage created by the app (e.g. "Pictures/Vacances"),
 * or a folder picked with the Android folder picker ([treeUri]).
 */
data class SavedFolder(
    val relativePath: String? = null,
    val treeUri: Uri? = null,
) {
    val id: String get() = if (treeUri != null) "tree:$treeUri" else "path:$relativePath"
}

/**
 * The list of destination folders and the current one.
 * Shared by the camera screen, the folder list and the automatic mover.
 */
object PhotoStorage {

    private const val TAG = "PhotoStorage"

    /** Folder used when the list is empty: /storage/emulated/0/Pictures/MesPhotos */
    const val FOLDER_NAME = "MesPhotos"
    val DEFAULT_FOLDER = SavedFolder(relativePath = "${Environment.DIRECTORY_PICTURES}/$FOLDER_NAME")

    private const val KEY_FOLDERS = "folders"
    private const val KEY_SELECTED = "selected_folder"
    private const val KEY_OLD_FOLDER_URI = "folder_uri" // before the list existed

    private val INVALID_NAME_CHARS = Regex("""[\\/:*?"<>|]""")

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // --- The list ---

    fun folders(context: Context): List<SavedFolder> {
        val prefs = prefs(context)
        val json = prefs.getString(KEY_FOLDERS, null)
        if (json == null) {
            // First launch, or update from the version with a single chosen folder
            val old = prefs.getString(KEY_OLD_FOLDER_URI, null)?.let(Uri::parse)
            val initial = listOfNotNull(DEFAULT_FOLDER, old?.let { SavedFolder(treeUri = it) })
            save(context, initial)
            prefs.edit {
                remove(KEY_OLD_FOLDER_URI)
                putString(KEY_SELECTED, initial.last().id)
            }
            return initial
        }
        val array = JSONArray(json)
        val list = (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            SavedFolder(
                relativePath = o.optString("path").ifEmpty { null },
                treeUri = o.optString("tree").ifEmpty { null }?.let(Uri::parse),
            )
        }
        // Forget picked folders Android no longer lets us write to
        val granted = context.contentResolver.persistedUriPermissions
            .filter { it.isWritePermission }.map { it.uri }.toSet()
        val usable = list.filter { it.treeUri == null || it.treeUri in granted }
        if (usable.size != list.size) save(context, usable)
        return usable
    }

    private fun save(context: Context, list: List<SavedFolder>) {
        val array = JSONArray()
        list.forEach { f ->
            array.put(JSONObject().apply {
                f.relativePath?.let { put("path", it) }
                f.treeUri?.let { put("tree", it.toString()) }
            })
        }
        prefs(context).edit { putString(KEY_FOLDERS, array.toString()) }
    }

    /** The folder photos are saved to. */
    fun current(context: Context): SavedFolder {
        val list = folders(context)
        val selected = prefs(context).getString(KEY_SELECTED, null)
        return list.firstOrNull { it.id == selected } ?: list.firstOrNull() ?: DEFAULT_FOLDER.also {
            save(context, listOf(it))
        }
    }

    fun select(context: Context, folder: SavedFolder) {
        if (folders(context).none { it.id == folder.id }) save(context, folders(context) + folder)
        prefs(context).edit { putString(KEY_SELECTED, folder.id) }
    }

    /** Removes the folder from the list (photos are not touched). */
    fun remove(context: Context, folder: SavedFolder) {
        val wasCurrent = current(context).id == folder.id
        save(context, folders(context).filter { it.id != folder.id })
        folder.treeUri?.let { uri ->
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
        }
        if (wasCurrent) folders(context).firstOrNull()?.let { select(context, it) }
    }

    /** Checks a folder name typed by the user. Returns an error message, or null if it is fine. */
    fun checkName(name: String): String? {
        val clean = name.trim()
        return when {
            clean.isEmpty() -> "Tape un nom de dossier."
            clean.startsWith(".") -> "Le nom ne peut pas commencer par un point."
            INVALID_NAME_CHARS.containsMatchIn(clean) -> "Caractères interdits : \\ / : * ? \" < > |"
            else -> null
        }
    }

    /**
     * Renames a folder of the phone (not one picked with the Android folder picker) and its
     * entry in the list. Returns the renamed folder, or null with the reason.
     */
    fun rename(context: Context, folder: SavedFolder, newName: String): Pair<SavedFolder?, String?> {
        val old = folder.relativePath?.trim('/') ?: return null to "Ce dossier a été choisi avec le sélecteur d'Android : renomme-le avec l'appli Fichiers."
        checkName(newName)?.let { return null to it }
        val parent = old.substringBeforeLast('/', "")
        if (parent.isEmpty()) return null to "Les dossiers principaux (DCIM, Pictures…) ne peuvent pas être renommés."
        val newPath = "$parent/${newName.trim()}"
        if (newPath.equals(old, ignoreCase = false)) return folder to null
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory()
        val oldDir = File(root, old)
        val newDir = File(root, newPath)
        if (newDir.exists() && !newPath.equals(old, ignoreCase = true)) return null to "Un dossier « ${newName.trim()} » existe déjà."
        if (oldDir.exists()) {
            val oldFiles = oldDir.listFiles().orEmpty().filter { it.isFile }.map { it.absolutePath }
            if (!oldDir.renameTo(newDir)) return null to "Android n'a pas laissé renommer le dossier."
            // The phone library forgets the old paths and finds the files at their new place
            val newFiles = newDir.listFiles().orEmpty().filter { it.isFile }.map { it.absolutePath }
            if (oldFiles.isNotEmpty() || newFiles.isNotEmpty()) {
                MediaScannerConnection.scanFile(context, (oldFiles + newFiles).toTypedArray(), null, null)
            }
        }
        val renamed = SavedFolder(relativePath = newPath)
        val wasCurrent = current(context).id == folder.id
        save(context, folders(context).map { if (it.id == folder.id) renamed else it })
        if (wasCurrent) prefs(context).edit { putString(KEY_SELECTED, renamed.id) }
        return renamed to null
    }

    /** Checks a new folder name. Returns an error message, or null if the name is fine. */
    fun checkNewName(context: Context, name: String): String? {
        val clean = name.trim()
        return when {
            clean.isEmpty() -> "Tape un nom de dossier."
            clean.startsWith(".") -> "Le nom ne peut pas commencer par un point."
            INVALID_NAME_CHARS.containsMatchIn(clean) -> "Caractères interdits : \\ / : * ? \" < > |"
            folders(context).any { it.relativePath.equals("${Environment.DIRECTORY_PICTURES}/$clean", true) } ->
                "Ce dossier est déjà dans la liste."
            else -> null
        }
    }

    /** Creates Pictures/[name], adds it to the list and makes it the current folder. */
    fun create(context: Context, name: String): SavedFolder {
        val folder = SavedFolder(relativePath = "${Environment.DIRECTORY_PICTURES}/${name.trim()}")
        // On Android 10+ the folder really appears with its first photo; create it now when allowed
        runCatching { folderFile(folder)?.mkdirs() }
        select(context, folder)
        return folder
    }

    @Suppress("DEPRECATION")
    private fun folderFile(folder: SavedFolder): File? =
        folder.relativePath?.let { File(Environment.getExternalStorageDirectory(), it) }

    // --- Names ---

    /** Path inside its volume, e.g. "primary:DCIM/Vacances" -> "DCIM/Vacances". */
    private fun treePath(uri: Uri): String {
        val docId = DocumentsContract.getTreeDocumentId(uri)
        return docId.substringAfter(':', docId)
    }

    fun name(folder: SavedFolder): String =
        displayPath(folder).substringAfterLast('/').ifEmpty { displayPath(folder) }

    fun displayPath(folder: SavedFolder): String {
        folder.relativePath?.let { return it }
        val uri = folder.treeUri!!
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val path = treePath(uri)
        val volume = docId.substringBefore(':', "")
        return when {
            volume == "primary" || volume.isEmpty() -> path.ifEmpty { "Stockage interne" }
            else -> "Carte SD/$path"
        }
    }

    fun displayName(context: Context): String = displayPath(current(context))

    /** True if the folder is the phone camera folder (or inside it): auto-move can't target it. */
    fun isCameraFolder(folder: SavedFolder): Boolean {
        val path = (folder.relativePath ?: folder.treeUri?.let(::treePath) ?: return false)
            .trim('/').lowercase()
        return path == "dcim/camera" || path.startsWith("dcim/camera/")
    }

    // --- Writing a photo ---

    /** A new image being written to the destination folder. */
    class NewImage(
        val stream: OutputStream,
        /** Where the file is (content:// or, on Android 9 and older, file://). */
        val uri: Uri,
        private val onCommit: () -> Unit,
        private val onAbort: () -> Unit,
    ) {
        /** Closes the file and makes it visible. */
        fun commit() {
            stream.close()
            onCommit()
        }

        /** Closes and deletes the partly written file. */
        fun abort() {
            runCatching { stream.close() }
            runCatching { onAbort() }
        }
    }

    /**
     * Creates a new image named [fileName] (with extension) in the current folder.
     * Returns null if the folder can't be written to.
     */
    fun newImage(
        context: Context,
        fileName: String,
        mimeType: String,
        dateTakenMillis: Long,
        folder: SavedFolder = current(context),
    ): NewImage? {
        val resolver = context.contentResolver
        val isVideo = mimeType.startsWith("video/")
        try {
            val tree = folder.treeUri
            if (tree != null) {
                // Folder picked with the Android folder picker
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val doc = DocumentsContract.createDocument(resolver, parent, mimeType, fileName) ?: return null
                val stream = resolver.openOutputStream(doc)
                if (stream == null) {
                    runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                    return null
                }
                return NewImage(stream, doc, onCommit = {}, onAbort = { DocumentsContract.deleteDocument(resolver, doc) })
            }

            val relativePath = folder.relativePath!!
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Android 10+: MediaStore
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Images.Media.DATE_TAKEN, dateTakenMillis)
                    put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val item = resolver.insert(collection, values) ?: return null
                val stream = resolver.openOutputStream(item)
                if (stream == null) {
                    resolver.delete(item, null, null)
                    return null
                }
                return NewImage(stream, item, onCommit = {
                    resolver.update(item, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                }, onAbort = {
                    resolver.delete(item, null, null)
                })
            }

            // Android 9 and older: write the file directly
            val dir = folderFile(folder)!!
            if (!dir.exists()) dir.mkdirs()
            val file = uniqueFile(dir, fileName)
            return NewImage(FileOutputStream(file), Uri.fromFile(file), onCommit = {
                file.setLastModified(dateTakenMillis)
                // Makes the photo visible in the gallery
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mimeType), null)
            }, onAbort = {
                file.delete()
            })
        } catch (e: Exception) {
            Log.e(TAG, "Cannot create $fileName", e)
            return null
        }
    }

    /** Android 9 and older: a new file in a path-type folder (for video recording). */
    fun newLegacyFile(folder: SavedFolder, fileName: String): File? {
        val dir = folderFile(folder) ?: return null
        if (!dir.exists()) dir.mkdirs()
        return uniqueFile(dir, fileName)
    }

    // --- Last photo / video taken with the app (thumbnail on the camera screen) ---

    fun setLastCaptured(context: Context, uri: Uri, mimeType: String) = prefs(context).edit {
        putString("last_uri", uri.toString())
        putString("last_mime", mimeType)
    }

    fun lastCaptured(context: Context): Pair<Uri, String>? {
        val uri = prefs(context).getString("last_uri", null) ?: return null
        return Uri.parse(uri) to (prefs(context).getString("last_mime", null) ?: "image/jpeg")
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        var file = File(dir, fileName)
        val base = fileName.substringBeforeLast('.')
        val ext = fileName.substringAfterLast('.', "")
        var n = 1
        while (file.exists()) {
            file = File(dir, if (ext.isEmpty()) "${base}_$n" else "${base}_$n.$ext")
            n++
        }
        return file
    }

    // --- Photos inside a folder (count, delete) ---

    /** The photos directly inside [folder]. */
    fun photosIn(context: Context, folder: SavedFolder): List<Uri> {
        val resolver = context.contentResolver
        val result = ArrayList<Uri>()
        val tree = folder.treeUri
        if (tree != null) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            runCatching {
                resolver.query(
                    children,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE),
                    null, null, null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        if (c.getString(1)?.startsWith("image/") == true) {
                            result += DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                        }
                    }
                }
            }
            return result
        }

        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val path = folder.relativePath!!.trim('/')
        @Suppress("DEPRECATION")
        val dataColumn = MediaStore.Images.Media.DATA
        val (selection, args) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Images.Media.RELATIVE_PATH} = ?" to arrayOf("$path/")
        } else {
            val dir = folderFile(folder)!!.absolutePath
            "$dataColumn LIKE ? AND $dataColumn NOT LIKE ?" to arrayOf("$dir/%", "$dir/%/%")
        }
        runCatching {
            resolver.query(collection, arrayOf(MediaStore.Images.Media._ID), selection, args, null)?.use { c ->
                while (c.moveToNext()) result += ContentUris.withAppendedId(collection, c.getLong(0))
            }
        }
        return result
    }

    /**
     * Deletes the photos inside [folder]. Returns the photos Android would not let
     * the app delete directly (Android 11+ can delete them after asking the user).
     */
    fun deletePhotos(context: Context, folder: SavedFolder): List<Uri> {
        val resolver = context.contentResolver
        val notDeleted = ArrayList<Uri>()
        for (uri in photosIn(context, folder)) {
            val ok = try {
                if (folder.treeUri != null) {
                    DocumentsContract.deleteDocument(resolver, uri)
                } else {
                    resolver.delete(uri, null, null) > 0
                }
            } catch (e: Exception) {
                false
            }
            if (!ok) notDeleted += uri
        }
        return notDeleted
    }

    /**
     * Deletes photos of the phone library. Returns those Android would not let the app
     * delete directly (Android 11+ can delete them after asking the user).
     */
    fun deleteMediaUris(context: Context, uris: List<Uri>): List<Uri> = uris.filter { uri ->
        val ok = try {
            context.contentResolver.delete(uri, null, null) > 0
        } catch (e: Exception) {
            false
        }
        !ok
    }

    /** Removes an empty folder given by its path in the storage, e.g. "Pictures/Vacances". */
    fun deleteEmptyDir(relativePath: String) {
        runCatching {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStorageDirectory(), relativePath)
            if (dir.list()?.isEmpty() == true) dir.delete()
        }
    }

    /**
     * Removes the folder itself once its photos are erased, with the files left directly in it
     * (videos, hidden files…). Never touches sub-folders, nor a top-level folder such as
     * DCIM or Pictures. Returns true if the folder no longer exists.
     */
    fun deleteFolderIfEmpty(context: Context, folder: SavedFolder): Boolean = runCatching {
        val path = displayPath(folder).trim('/')
        if (!path.contains('/')) return@runCatching false // DCIM, Pictures… stay
        val resolver = context.contentResolver
        val tree = folder.treeUri
        if (tree != null) {
            val treeId = DocumentsContract.getTreeDocumentId(tree)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeId)
            val hasSubFolder = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)
                ?.use { c -> generateSequence { if (c.moveToNext()) c.getString(0) else null }.any { it == DocumentsContract.Document.MIME_TYPE_DIR } }
                ?: true
            if (hasSubFolder) return@runCatching false
            DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, treeId))
        } else {
            val relative = folder.relativePath?.trim('/') ?: return@runCatching false
            // Videos and other files of the library saved directly in this folder
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    resolver.delete(
                        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                        "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf("$relative/"),
                    )
                }
            }
            val dir = folderFile(folder) ?: return@runCatching false
            // Files, plus hidden leftovers such as Android's trash (".trashed-…") or ".thumbnails"
            val deleted = ArrayList<String>()
            for (f in dir.listFiles().orEmpty()) {
                when {
                    f.isFile -> if (f.delete()) deleted += f.path
                    f.name.startsWith(".") -> f.walkBottomUp().forEach { if (it.delete() && it != f) deleted += it.path }
                }
            }
            // Let the phone library forget the deleted files
            if (deleted.isNotEmpty()) MediaScannerConnection.scanFile(context, deleted.toTypedArray(), null, null)
            dir.delete() // only works if nothing is left (sub-folders stay)
            !dir.exists()
        }
    }.getOrDefault(false)
}
