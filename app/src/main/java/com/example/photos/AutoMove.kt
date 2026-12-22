package com.example.photos

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Watches the phone camera folder (DCIM/Camera) and moves new photos
 * into the destination folder (PhotoStorage).
 *
 * Only photos taken after the option was turned on are moved.
 * The original is deleted only after the copy was written in full.
 */
object AutoMove {

    private const val TAG = "AutoMove"

    private const val KEY_ENABLED = "auto_move_enabled"
    private const val KEY_SINCE = "auto_move_since"     // seconds, like MediaStore DATE_ADDED
    private const val KEY_DONE_IDS = "auto_move_done_ids"
    private const val KEY_MOVED_COUNT = "auto_move_count"

    private const val WORK_TRIGGER = "auto-move-trigger"
    private const val WORK_PERIODIC = "auto-move-periodic"
    private const val WORK_NOW = "auto-move-now"
    const val TAG_TRIGGER = "trigger"

    private val lock = Any()

    /** Runtime permissions needed to read other apps' photos. */
    val runtimePermissions: Array<String>
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            else -> arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
        }

    /** Android 11+: deleting another app's photo without asking each time needs "All files access". */
    val needsAllFilesAccess: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    fun hasPermissions(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager()
        return runtimePermissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun isEnabled(context: Context) = PhotoStorage.prefs(context).getBoolean(KEY_ENABLED, false)

    fun movedCount(context: Context) = PhotoStorage.prefs(context).getInt(KEY_MOVED_COUNT, 0)

    fun enable(context: Context) {
        PhotoStorage.prefs(context).edit {
            putBoolean(KEY_ENABLED, true)
            putLong(KEY_SINCE, System.currentTimeMillis() / 1000)
            putInt(KEY_MOVED_COUNT, 0) // counter starts again from 0 each time the option is turned on
        }
        schedule(context)
    }

    fun disable(context: Context) {
        PhotoStorage.prefs(context).edit { putBoolean(KEY_ENABLED, false) }
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(WORK_TRIGGER)
        wm.cancelUniqueWork(WORK_PERIODIC)
        wm.cancelUniqueWork(WORK_NOW)
    }

    /** Makes sure the watchers are scheduled and checks right away. */
    fun schedule(context: Context) {
        if (!isEnabled(context)) return
        val wm = WorkManager.getInstance(context)
        scheduleTrigger(context, ExistingWorkPolicy.KEEP)
        // Safety net in case the phone delays the "new photo" signal
        wm.enqueueUniquePeriodicWork(
            WORK_PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AutoMoveWorker>(15, TimeUnit.MINUTES).build()
        )
        wm.enqueueUniqueWork(
            WORK_NOW, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<AutoMoveWorker>().build()
        )
    }

    /** Job that runs when the photo library changes (also when the app is closed). */
    fun scheduleTrigger(context: Context, policy: ExistingWorkPolicy) {
        val constraints = Constraints.Builder()
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .setTriggerContentUpdateDelay(3, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(15, TimeUnit.SECONDS)
            .build()
        val request = OneTimeWorkRequestBuilder<AutoMoveWorker>()
            .setConstraints(constraints)
            .addTag(TAG_TRIGGER)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_TRIGGER, policy, request)
    }

    /** Moves the new camera photos. Returns how many were moved. */
    fun moveNewCameraPhotos(context: Context): Int = synchronized(lock) {
        if (!isEnabled(context) || !hasPermissions(context)) return 0
        if (PhotoStorage.isCameraFolder(PhotoStorage.current(context))) {
            Log.w(TAG, "Destination is the camera folder: nothing to do")
            return 0
        }

        val prefs = PhotoStorage.prefs(context)
        val since = prefs.getLong(KEY_SINCE, Long.MAX_VALUE)
        val done = prefs.getString(KEY_DONE_IDS, "")!!
            .split(',').mapNotNull { it.toLongOrNull() }.toMutableSet()

        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        @Suppress("DEPRECATION")
        val dataColumn = MediaStore.Images.Media.DATA
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            dataColumn,
        )
        val (selection, args) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Images.Media.DATE_ADDED} >= ?" to
                arrayOf("DCIM/Camera/%", since.toString())
        } else {
            "$dataColumn LIKE ? AND ${MediaStore.Images.Media.DATE_ADDED} >= ?" to
                arrayOf("%/DCIM/Camera/%", since.toString())
        }

        var moved = 0
        context.contentResolver.query(
            collection, projection, selection, args, "${MediaStore.Images.Media.DATE_ADDED} ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (id in done) continue
                val name = c.getString(1) ?: "IMG_$id.jpg"
                val mime = c.getString(2) ?: "image/jpeg"
                val size = c.getLong(3)
                val dateTaken = c.getLong(4).takeIf { it > 0 } ?: (c.getLong(5) * 1000)
                val path = c.getString(6)
                val uri = ContentUris.withAppendedId(collection, id)

                if (!copy(context, uri, name, mime, size, dateTaken)) continue
                // Copy succeeded: never copy this photo again, even if deleting fails
                done += id
                if (deleteOriginal(context, uri, path)) {
                    moved++
                    Log.i(TAG, "Moved $name")
                } else {
                    Log.w(TAG, "Copied $name but could not delete the original")
                }
            }
        }

        prefs.edit {
            putString(KEY_DONE_IDS, done.sortedDescending().take(500).joinToString(","))
            putInt(KEY_MOVED_COUNT, movedCount(context) + moved)
        }
        return moved
    }

    private fun copy(context: Context, source: Uri, name: String, mime: String, size: Long, dateTaken: Long): Boolean {
        val input = try {
            context.contentResolver.openInputStream(source)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot read $name", e)
            null
        } ?: return false

        val target = PhotoStorage.newImage(context, name, mime, dateTaken)
        if (target == null) {
            input.close()
            return false
        }
        return try {
            val copied = input.use { it.copyTo(target.stream) }
            if (size > 0 && copied != size) {
                Log.e(TAG, "Incomplete copy of $name ($copied / $size bytes)")
                target.abort()
                false
            } else {
                target.commit()
                true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Copy of $name failed", e)
            target.abort()
            false
        }
    }

    private fun deleteOriginal(context: Context, uri: Uri, path: String?): Boolean {
        val rows = try {
            context.contentResolver.delete(uri, null, null)
        } catch (e: SecurityException) {
            0
        }
        if (rows > 0) return true
        // Fallback: delete the file, then update the gallery
        if (path != null) {
            val file = File(path)
            if (file.exists() && file.delete()) {
                MediaScannerConnection.scanFile(context, arrayOf(path), null, null)
                return true
            }
        }
        return false
    }
}

class AutoMoveWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        try {
            AutoMove.moveNewCameraPhotos(ctx)
        } catch (e: Exception) {
            Log.e("AutoMove", "Error while moving photos", e)
        } finally {
            if (AutoMove.isEnabled(ctx)) {
                if (AutoMove.TAG_TRIGGER in tags) {
                    // A "content changed" job only fires once: queue the next one
                    AutoMove.scheduleTrigger(ctx, ExistingWorkPolicy.APPEND_OR_REPLACE)
                } else {
                    AutoMove.scheduleTrigger(ctx, ExistingWorkPolicy.KEEP)
                }
            }
        }
        return Result.success()
    }
}
