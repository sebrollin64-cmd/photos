package com.example.photos

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.edit
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Where photos go: the folder the user picked, or Pictures/MesPhotos by default.
 * Shared by the camera screen and the automatic mover.
 */
object PhotoStorage {

    private const val TAG = "PhotoStorage"

    /**
     * Dossier par défaut (dans "Pictures") tant qu'aucun dossier n'a été choisi.
     * Résultat sur le téléphone : /storage/emulated/0/Pictures/MesPhotos
     */
    const val FOLDER_NAME = "MesPhotos"

    private const val KEY_FOLDER_URI = "folder_uri"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Folder picked by the user, or null for the default folder. Forgets it if access was lost. */
    fun chosenFolder(context: Context): Uri? {
        val uri = prefs(context).getString(KEY_FOLDER_URI, null)?.let(Uri::parse) ?: return null
        val stillGranted = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isWritePermission
        }
        if (!stillGranted) {
            setChosenFolder(context, null)
            return null
        }
        return uri
    }

    fun setChosenFolder(context: Context, uri: Uri?) =
        prefs(context).edit { putString(KEY_FOLDER_URI, uri?.toString()) }

    /** Path inside its volume, e.g. "primary:DCIM/Vacances" -> "DCIM/Vacances". */
    private fun treePath(uri: Uri): String {
        val docId = DocumentsContract.getTreeDocumentId(uri)
        return docId.substringAfter(':', docId)
    }

    fun displayName(context: Context, uri: Uri? = chosenFolder(context)): String {
        uri ?: return "${Environment.DIRECTORY_PICTURES}/$FOLDER_NAME"
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val path = treePath(uri)
        val volume = docId.substringBefore(':', "")
        return when {
            volume == "primary" || volume.isEmpty() -> path.ifEmpty { "Stockage interne" }
            else -> "Carte SD/$path"
        }
    }

    /** True if the folder is the phone camera folder (or inside it): auto-move can't target it. */
    fun isCameraFolder(uri: Uri?): Boolean {
        uri ?: return false
        val path = treePath(uri).trim('/').lowercase()
        return path == "dcim/camera" || path.startsWith("dcim/camera/")
    }

    /** A new image being written to the destination folder. */
    class NewImage(
        val stream: OutputStream,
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
     * Creates a new image named [fileName] (with extension) in the destination folder.
     * Returns null if the folder can't be written to.
     */
    fun newImage(context: Context, fileName: String, mimeType: String, dateTakenMillis: Long): NewImage? {
        val resolver = context.contentResolver
        val folder = chosenFolder(context)
        try {
            if (folder != null) {
                // Folder picked by the user (Storage Access Framework)
                val parent = DocumentsContract.buildDocumentUriUsingTree(
                    folder, DocumentsContract.getTreeDocumentId(folder)
                )
                val doc = DocumentsContract.createDocument(resolver, parent, mimeType, fileName)
                    ?: return null
                val stream = resolver.openOutputStream(doc)
                if (stream == null) {
                    runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                    return null
                }
                return NewImage(stream, onCommit = {}, onAbort = {
                    DocumentsContract.deleteDocument(resolver, doc)
                })
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Android 10+: MediaStore, in Pictures/MesPhotos
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Images.Media.DATE_TAKEN, dateTakenMillis)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$FOLDER_NAME")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val item = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                val stream = resolver.openOutputStream(item)
                if (stream == null) {
                    resolver.delete(item, null, null)
                    return null
                }
                return NewImage(stream, onCommit = {
                    resolver.update(item, ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }, null, null)
                }, onAbort = {
                    resolver.delete(item, null, null)
                })
            }

            // Android 9 and older: write the file directly
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER_NAME)
            if (!dir.exists()) dir.mkdirs()
            val file = uniqueFile(dir, fileName)
            return NewImage(FileOutputStream(file), onCommit = {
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
}
