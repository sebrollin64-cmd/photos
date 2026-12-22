package com.example.photos

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.util.Log

/** Sharing and copying photos of the library. */
object PhotoActions {

    /** Opens Android's share sheet (WhatsApp, e-mail…) for the photos. */
    fun share(activity: Activity, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        intent.type = when {
            uris.all { Gallery.isVideo(it) } -> "video/*"
            uris.none { Gallery.isVideo(it) } -> "image/*"
            else -> "*/*"
        }
        intent.clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.share)))
    }

    /** Copies the photos into [folder]. Returns those copied successfully. */
    fun copyTo(context: Context, uris: List<Uri>, folder: SavedFolder): List<Uri> = uris.filter { uri ->
        try {
            var name = "IMG_${System.currentTimeMillis()}.jpg"
            var mime = "image/jpeg"
            var date = System.currentTimeMillis()
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
                    MediaStore.Images.Media.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    c.getString(1)?.let { mime = it }
                    date = c.getLong(2).takeIf { it > 0 } ?: (c.getLong(3) * 1000).takeIf { it > 0 } ?: date
                }
            }
            val target = PhotoStorage.newImage(context, name, mime, date, folder) ?: return@filter false
            try {
                context.contentResolver.openInputStream(uri)!!.use { it.copyTo(target.stream) }
                target.commit()
                true
            } catch (e: Exception) {
                target.abort()
                throw e
            }
        } catch (e: Exception) {
            Log.e("PhotoActions", "Cannot copy $uri", e)
            false
        }
    }
}
