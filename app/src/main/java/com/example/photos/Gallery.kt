package com.example.photos

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.File

/** A folder that contains photos or videos. */
data class PhotoFolder(
    val bucketId: Long,
    val name: String,
    /** e.g. "Pictures/MesPhotos" */
    val path: String,
    val count: Int,
    val cover: Uri,
    val isDestination: Boolean,
)

/** Reads the phone photo and video library (MediaStore). */
object Gallery {

    enum class Access { FULL, PARTIAL, NONE }

    /** Virtual folder "Favoris". */
    const val FAVORITES = -2L

    /** Permissions to ask to see the photos and videos. */
    val permissions: Array<String>
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
            )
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

    // Photos and videos together: the "files" table, limited to images and videos
    private val files: Uri = MediaStore.Files.getContentUri("external")
    private val images: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private val videos: Uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    private const val MEDIA_TYPE = MediaStore.Files.FileColumns.MEDIA_TYPE
    private const val ONLY_MEDIA =
        "$MEDIA_TYPE IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO})"

    // Literal names: the columns exist on every Android version
    private const val BUCKET_ID = "bucket_id"
    private const val BUCKET_NAME = "bucket_display_name"

    @Suppress("DEPRECATION")
    private val dataColumn = MediaStore.MediaColumns.DATA

    private const val SORT_NEWEST = "datetaken DESC, ${MediaStore.MediaColumns.DATE_ADDED} DESC"

    /** Content URI of one row, as an image or a video. */
    private fun uriOf(id: Long, mediaType: Int): Uri =
        ContentUris.withAppendedId(if (mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO) videos else images, id)

    fun isVideo(uri: Uri): Boolean = uri.toString().contains("/video/")

    // --- Hidden folders ---

    private const val KEY_HIDDEN = "hidden_buckets"

    /** Folders the user removed from the gallery list (their photos are kept). */
    fun hiddenIds(context: Context): Set<Long> =
        PhotoStorage.prefs(context).getStringSet(KEY_HIDDEN, emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()

    fun hide(context: Context, bucketId: Long) = PhotoStorage.prefs(context).edit()
        .putStringSet(KEY_HIDDEN, (hiddenIds(context) + bucketId).map { it.toString() }.toSet()).apply()

    fun showAllHidden(context: Context) = PhotoStorage.prefs(context).edit().remove(KEY_HIDDEN).apply()

    // --- Favorites (kept by the app) ---

    private const val KEY_FAVORITES = "favorites"

    private fun favoriteSet(context: Context): Set<String> =
        PhotoStorage.prefs(context).getStringSet(KEY_FAVORITES, emptySet())!!

    fun isFavorite(context: Context, uri: Uri) = uri.toString() in favoriteSet(context)

    /** Adds or removes the favorite. Returns true if it is now a favorite. */
    fun toggleFavorite(context: Context, uri: Uri): Boolean {
        val set = favoriteSet(context).toMutableSet()
        val now = if (uri.toString() in set) { set.remove(uri.toString()); false } else { set.add(uri.toString()); true }
        PhotoStorage.prefs(context).edit().putStringSet(KEY_FAVORITES, set).apply()
        return now
    }

    fun setFavorite(context: Context, uris: List<Uri>, favorite: Boolean) {
        val set = favoriteSet(context).toMutableSet()
        uris.forEach { if (favorite) set += it.toString() else set -= it.toString() }
        PhotoStorage.prefs(context).edit().putStringSet(KEY_FAVORITES, set).apply()
    }

    /** Favorites that still exist, newest first. */
    private fun favorites(context: Context): List<Uri> {
        val wanted = favoriteSet(context)
        if (wanted.isEmpty()) return emptyList()
        return allMedia(context, null, null).filter { it.toString() in wanted }
    }

    private fun favoritesFolder(context: Context): PhotoFolder? {
        val list = favorites(context)
        if (list.isEmpty()) return null
        return PhotoFolder(FAVORITES, context.getString(R.string.favorites), "", list.size, list.first(), false)
    }

    // --- Folders ---

    /** Favorites, then every folder with photos or videos (except hidden ones), the destination first. */
    fun folders(context: Context): List<PhotoFolder> {
        val hidden = hiddenIds(context)
        return listOfNotNull(favoritesFolder(context)) + allFolders(context).filter { it.bucketId !in hidden }
    }

    /** Number of hidden folders that still contain photos. */
    fun hiddenCount(context: Context): Int {
        val hidden = hiddenIds(context)
        return allFolders(context).count { it.bucketId in hidden }
    }

    private fun allFolders(context: Context): List<PhotoFolder> {
        val pathColumn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.MediaColumns.RELATIVE_PATH else dataColumn
        val projection = arrayOf(MediaStore.MediaColumns._ID, BUCKET_ID, BUCKET_NAME, pathColumn, MEDIA_TYPE)
        val destination = destinationPath(context)

        // Rows come newest first, so the first item seen in a folder is its cover
        val byBucket = LinkedHashMap<Long, PhotoFolder>()
        runCatching {
            context.contentResolver.query(files, projection, ONLY_MEDIA, null, SORT_NEWEST)?.use { c ->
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
                        cover = uriOf(c.getLong(0), c.getInt(4)),
                        isDestination = destination != null && path.equals(destination, ignoreCase = true),
                    )
                }
            }
        }
        return byBucket.values.sortedByDescending { it.isDestination } // stable: keeps newest-first order
    }

    /** Photos/videos directly in a folder path such as "Pictures/Vacances": count and newest one. */
    fun summaryOf(context: Context, relativePath: String): Pair<Int, Uri?> = runCatching {
        val rel = relativePath.trim('/')
        val (selection, args) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "$ONLY_MEDIA AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?" to arrayOf("$rel/")
        } else {
            @Suppress("DEPRECATION")
            val root = Environment.getExternalStorageDirectory().absolutePath
            "$ONLY_MEDIA AND $dataColumn LIKE ? AND $dataColumn NOT LIKE ?" to arrayOf("$root/$rel/%", "$root/$rel/%/%")
        }
        context.contentResolver.query(files, arrayOf(MediaStore.MediaColumns._ID, MEDIA_TYPE), selection, args, SORT_NEWEST)
            ?.use { c -> c.count to (if (c.moveToFirst()) uriOf(c.getLong(0), c.getInt(1)) else null) }
            ?: (0 to null)
    }.getOrDefault(0 to null)

    /** Where a saved photo or video is: its folder in the library and its position there. */
    class Place(val bucketId: Long?, val position: Int, val contentUri: Uri?)

    fun locate(context: Context, uri: Uri, mime: String): Place? = runCatching {
        val col = if (mime.startsWith("video/")) videos else images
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
        val bucket = context.contentResolver.query(contentUri, arrayOf(BUCKET_ID), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getLong(0) else null } ?: return@runCatching Place(null, 0, contentUri)
        Place(bucket, photos(context, bucket).indexOf(contentUri).coerceAtLeast(0), contentUri)
    }.getOrNull()

    /** Photos and videos in the trash (Android 11+), most recently deleted first. */
    fun trashed(context: Context): List<Uri> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, ONLY_MEDIA)
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")
        }
        val result = ArrayList<Uri>()
        runCatching {
            context.contentResolver.query(files, arrayOf(MediaStore.MediaColumns._ID, MEDIA_TYPE), args, null)?.use { c ->
                while (c.moveToNext()) result += uriOf(c.getLong(0), c.getInt(1))
            }
        }
        return result
    }

    /** Photos and videos of one folder (or of the favorites), newest first. */
    fun photos(context: Context, bucketId: Long): List<Uri> =
        if (bucketId == FAVORITES) favorites(context) else allMedia(context, "$BUCKET_ID = ?", arrayOf(bucketId.toString()))

    private fun allMedia(context: Context, selection: String?, args: Array<String>?): List<Uri> {
        val result = ArrayList<Uri>()
        runCatching {
            context.contentResolver.query(
                files,
                arrayOf(MediaStore.MediaColumns._ID, MEDIA_TYPE),
                if (selection == null) ONLY_MEDIA else "$ONLY_MEDIA AND $selection",
                args,
                SORT_NEWEST,
            )?.use { c ->
                while (c.moveToNext()) result += uriOf(c.getLong(0), c.getInt(1))
            }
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
