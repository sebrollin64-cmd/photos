package com.example.photos

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File

/** A folder that contains photos. */
data class PhotoFolder(
    val bucketId: Long,
    val name: String,
    /** e.g. "Pictures/MesPhotos" */
    val path: String,
    val count: Int,
    val cover: Uri,
    val isDestination: Boolean,
)

/** Reads the phone photo library (MediaStore). */
object Gallery {

    enum class Access { FULL, PARTIAL, NONE }

    /** Permissions to ask to see the photos. */
    val permissions: Array<String>
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    fun access(context: Context): Access {
        fun granted(p: String) =
            ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) return Access.FULL
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && granted(Manifest.permission.READ_MEDIA_IMAGES) -> Access.FULL
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> Access.FULL
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Access.PARTIAL
            else -> Access.NONE
        }
    }

    private val collection: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    @Suppress("DEPRECATION")
    private val dataColumn = MediaStore.Images.Media.DATA

    private const val SORT_NEWEST =
        "${MediaStore.Images.Media.DATE_TAKEN} DESC, ${MediaStore.Images.Media.DATE_ADDED} DESC"

    private const val KEY_HIDDEN = "hidden_buckets"

    /** Folders the user removed from the gallery list (their photos are kept). */
    fun hiddenIds(context: Context): Set<Long> =
        PhotoStorage.prefs(context).getStringSet(KEY_HIDDEN, emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()

    fun hide(context: Context, bucketId: Long) = PhotoStorage.prefs(context).edit()
        .putStringSet(KEY_HIDDEN, (hiddenIds(context) + bucketId).map { it.toString() }.toSet()).apply()

    fun showAllHidden(context: Context) = PhotoStorage.prefs(context).edit().remove(KEY_HIDDEN).apply()

    /** Every folder with at least one photo, except hidden ones; the destination first, then newest first. */
    fun folders(context: Context): List<PhotoFolder> {
        val hidden = hiddenIds(context)
        return allFolders(context).filter { it.bucketId !in hidden }
    }

    /** Number of hidden folders that still contain photos. */
    fun hiddenCount(context: Context): Int {
        val hidden = hiddenIds(context)
        return allFolders(context).count { it.bucketId in hidden }
    }

    private fun allFolders(context: Context): List<PhotoFolder> {
        val pathColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.RELATIVE_PATH
        } else {
            dataColumn
        }
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            pathColumn,
        )
        val destination = destinationPath(context)

        // Rows come newest first, so the first photo seen in a folder is its cover
        val byBucket = LinkedHashMap<Long, PhotoFolder>()
        context.contentResolver.query(collection, projection, null, null, SORT_NEWEST)?.use { c ->
            while (c.moveToNext()) {
                val bucketId = c.getLong(1)
                val existing = byBucket[bucketId]
                if (existing != null) {
                    byBucket[bucketId] = existing.copy(count = existing.count + 1)
                    continue
                }
                val path = folderPath(c.getString(3))
                byBucket[bucketId] = PhotoFolder(
                    bucketId = bucketId,
                    name = c.getString(2) ?: path.substringAfterLast('/').ifEmpty { "Sans nom" },
                    path = path,
                    count = 1,
                    cover = ContentUris.withAppendedId(collection, c.getLong(0)),
                    isDestination = destination != null && path.equals(destination, ignoreCase = true),
                )
            }
        }
        return byBucket.values.sortedByDescending { it.isDestination } // stable: keeps newest-first order
    }

    /** Where a saved photo is: its folder in the library and its position there. */
    class Place(val bucketId: Long?, val position: Int, val contentUri: Uri?)

    fun locate(context: Context, uri: Uri, mime: String): Place? = runCatching {
        val video = mime.startsWith("video/")
        val col = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else collection
        // Find the library entry (id) of the file
        val id: Long? = when {
            uri.scheme == "file" -> context.contentResolver.query(
                col, arrayOf(MediaStore.MediaColumns._ID), "$dataColumn = ?", arrayOf(uri.path), null,
            )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
            uri.authority == MediaStore.AUTHORITY -> ContentUris.parseId(uri)
            else -> null // folder picked with the Android folder picker
        }
        id ?: return@runCatching Place(null, 0, null)
        val contentUri = ContentUris.withAppendedId(col, id)
        if (video) return@runCatching Place(null, 0, contentUri)
        val bucket = context.contentResolver.query(
            contentUri, arrayOf(MediaStore.Images.Media.BUCKET_ID), null, null, null,
        )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null } ?: return@runCatching Place(null, 0, contentUri)
        Place(bucket, photos(context, bucket).indexOf(contentUri).coerceAtLeast(0), contentUri)
    }.getOrNull()

    /** Photos in the trash (Android 11+), most recently deleted first. */
    fun trashed(context: Context): List<Uri> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val args = android.os.Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")
        }
        val result = ArrayList<Uri>()
        runCatching {
            context.contentResolver.query(collection, arrayOf(MediaStore.Images.Media._ID), args, null)?.use { c ->
                while (c.moveToNext()) result += ContentUris.withAppendedId(collection, c.getLong(0))
            }
        }
        return result
    }

    /** Photos of one folder, newest first. */
    fun photos(context: Context, bucketId: Long): List<Uri> {
        val result = ArrayList<Uri>()
        context.contentResolver.query(
            collection,
            arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.BUCKET_ID} = ?",
            arrayOf(bucketId.toString()),
            SORT_NEWEST,
        )?.use { c ->
            while (c.moveToNext()) result += ContentUris.withAppendedId(collection, c.getLong(0))
        }
        return result
    }

    /** "DCIM/Camera/" (Android 10+) or "/storage/emulated/0/DCIM/Camera/x.jpg" -> "DCIM/Camera". */
    private fun folderPath(raw: String?): String {
        raw ?: return ""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return raw.trim('/')
        val dir = File(raw).parent ?: return ""
        @Suppress("DEPRECATION")
        val root = Environment.getExternalStorageDirectory().absolutePath
        return dir.removePrefix(root).trim('/')
    }

    /** The destination folder as a path like "Pictures/MesPhotos" (internal storage only). */
    private fun destinationPath(context: Context): String? {
        val path = PhotoStorage.displayName(context)
        return if (path.startsWith("Carte SD/")) null else path.trim('/')
    }
}
