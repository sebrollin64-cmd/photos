package com.example.photos

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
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
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
            )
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

    // --- Last files moved (shown on the auto-move screen) ---

    private const val KEY_RECENT = "auto_move_recent"
    private const val KEY_LAST_TIME = "auto_move_last_time"

    /** Copies made by the last moves, newest first. */
    fun recent(context: Context): List<Uri> =
        PhotoStorage.prefs(context).getString(KEY_RECENT, "")!!.split('\n').filter { it.isNotBlank() }.map { Uri.parse(it) }

    /** When the last file was moved (milliseconds), or 0. */
    fun lastMoveTime(context: Context) = PhotoStorage.prefs(context).getLong(KEY_LAST_TIME, 0)

    private fun addRecent(context: Context, uri: Uri) {
        val list = (listOf(uri) + recent(context)).distinct().take(20)
        PhotoStorage.prefs(context).edit {
            putString(KEY_RECENT, list.joinToString("\n"))
            putLong(KEY_LAST_TIME, System.currentTimeMillis())
        }
    }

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
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .setTriggerContentUpdateDelay(3, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(15, TimeUnit.SECONDS)
            .build()
        val request = OneTimeWorkRequestBuilder<AutoMoveWorker>()
            .setConstraints(constraints)
            .addTag(TAG_TRIGGER)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_TRIGGER, policy, request)
    }

    // --- Watched folder ---

    /** Folder watched by auto-move: the phone camera's folder. */
    private const val SOURCE = "DCIM/Camera"

    private fun sourcePath(@Suppress("UNUSED_PARAMETER") context: Context): String = SOURCE

    /** True if [folder] is the watched folder (or inside it): it can't also be the destination. */
    fun isSourceFolder(context: Context, folder: SavedFolder): Boolean {
        val source = sourcePath(context).trim('/').lowercase()
        val path = PhotoStorage.displayPath(folder).trim('/').lowercase()
        return path == source || path.startsWith("$source/")
    }

    /** Moves the new photos and videos of the watched folder. Returns how many were moved. */
    fun moveNewCameraPhotos(context: Context): Int = synchronized(lock) {
        if (!isEnabled(context) || !hasPermissions(context)) return 0
        val destination = PhotoStorage.current(context)
        if (isSourceFolder(context, destination)) {
            Log.w(TAG, "Destination is the watched folder: nothing to do")
            return 0
        }

        val prefs = PhotoStorage.prefs(context)
        val since = prefs.getLong(KEY_SINCE, Long.MAX_VALUE)
        val done = prefs.getString(KEY_DONE_IDS, "")!!
            .split(',').mapNotNull { it.toLongOrNull() }.toMutableSet()
        val source = sourcePath(context).trim('/')

        var moved = 0
        for (collection in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            moved += moveFrom(context, collection, source, since, done)
        }

        prefs.edit {
            putString(KEY_DONE_IDS, done.sortedDescending().take(500).joinToString(","))
            putInt(KEY_MOVED_COUNT, movedCount(context) + moved)
        }
        if (moved > 0) notifyMoved(context, moved, PhotoStorage.name(destination))
        return moved
    }

    private fun moveFrom(context: Context, collection: Uri, source: String, since: Long, done: MutableSet<Long>): Int {
        @Suppress("DEPRECATION")
        val dataColumn = MediaStore.MediaColumns.DATA
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            dataColumn,
        )
        val (selection, args) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.DATE_ADDED} >= ?" to
                arrayOf("$source/%", since.toString())
        } else {
            "$dataColumn LIKE ? AND ${MediaStore.MediaColumns.DATE_ADDED} >= ?" to
                arrayOf("%/$source/%", since.toString())
        }

        var moved = 0
        context.contentResolver.query(
            collection, projection, selection, args, "${MediaStore.MediaColumns.DATE_ADDED} ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (id in done) continue
                val mime = c.getString(2) ?: "image/jpeg"
                val name = c.getString(1) ?: (if (mime.startsWith("video/")) "VID_$id.mp4" else "IMG_$id.jpg")
                val size = c.getLong(3)
                val dateTaken = c.getLong(4).takeIf { it > 0 } ?: (c.getLong(5) * 1000)
                val path = c.getString(6)
                val uri = ContentUris.withAppendedId(collection, id)

                val copyUri = copy(context, uri, name, mime, size, dateTaken) ?: continue
                addRecent(context, copyUri)
                // Copy succeeded: never copy this file again, even if deleting fails
                done += id
                if (deleteOriginal(context, uri, path)) {
                    moved++
                    Log.i(TAG, "Moved $name")
                } else {
                    Log.w(TAG, "Copied $name but could not delete the original")
                }
            }
        }
        return moved
    }

    // --- Notification "N photos moved" ---

    private const val CHANNEL_ID = "auto_move"
    private const val NOTIFICATION_ID = 1

    private fun notifyMoved(context: Context, count: Int, folderName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, AutoMoveActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Total since the option was turned on, so one notification is updated instead of piling up
        val total = movedCount(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle(context.resources.getQuantityString(R.plurals.notif_moved, count, count, folderName))
            .setContentText(context.resources.getQuantityString(R.plurals.notif_total, total, total))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification) }
    }

    /** Copies the file into the destination folder. Returns the copy, or null. */
    private fun copy(context: Context, source: Uri, name: String, mime: String, size: Long, dateTaken: Long): Uri? {
        val input = try {
            context.contentResolver.openInputStream(source)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot read $name", e)
            null
        } ?: return null

        val target = PhotoStorage.newImage(context, name, mime, dateTaken)
        if (target == null) {
            input.close()
            return null
        }
        return try {
            val copied = input.use { it.copyTo(target.stream) }
            if (size > 0 && copied != size) {
                Log.e(TAG, "Incomplete copy of $name ($copied / $size bytes)")
                target.abort()
                null
            } else {
                target.commit()
                target.uri
            }
        } catch (e: Exception) {
            Log.e(TAG, "Copy of $name failed", e)
            target.abort()
            null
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
