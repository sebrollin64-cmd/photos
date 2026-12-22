package com.example.photos

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Deletes, trashes and restores photos of the phone library.
 *
 * Android 11+: photos go to the trash (recoverable for 30 days); Android itself asks for
 * confirmation. Older versions: the app asks, then deletes for good.
 * Must be created while the activity is being built (it registers a result callback).
 */
class PhotoDeleter(
    private val activity: ComponentActivity,
    /** Called after the action, with true if it was done. */
    private val onDone: (done: Boolean) -> Unit,
) {
    private var successMessage = ""

    private val systemConfirm =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val ok = result.resultCode == Activity.RESULT_OK
            toast(if (ok) successMessage else activity.getString(R.string.photos_not_deleted))
            onDone(ok)
        }

    private fun quantity(id: Int, n: Int) = activity.resources.getQuantityString(id, n, n)

    private fun askSystem(request: android.app.PendingIntent, message: String) {
        successMessage = message
        systemConfirm.launch(IntentSenderRequest.Builder(request.intentSender).build())
    }

    /** "Delete" button: trash on Android 11+, otherwise ask then delete for good. */
    fun confirmAndDelete(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val n = uris.size
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            askSystem(MediaStore.createTrashRequest(activity.contentResolver, uris, true), quantity(R.plurals.photos_trashed, n))
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(quantity(R.plurals.delete_photos_title, n))
            .setMessage(R.string.delete_photos_message)
            .setPositiveButton(R.string.delete) { _, _ -> deleteDirectly(uris) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Trash screen: delete for good (Android asks for confirmation). */
    fun deleteForever(uris: List<Uri>) {
        if (uris.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        askSystem(MediaStore.createDeleteRequest(activity.contentResolver, uris), quantity(R.plurals.photos_deleted, uris.size))
    }

    /** Trash screen: put the photos back in their folder. */
    fun restore(uris: List<Uri>) {
        if (uris.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        askSystem(MediaStore.createTrashRequest(activity.contentResolver, uris, false), quantity(R.plurals.photos_restored, uris.size))
    }

    /** After a move: removes the originals (Android may ask once for photos made by another app). */
    fun deleteAfterMove(uris: List<Uri>) {
        activity.lifecycleScope.launch {
            val left = withContext(Dispatchers.IO) { PhotoStorage.deleteMediaUris(activity, uris) }
            when {
                left.isEmpty() -> {
                    toast(quantity(R.plurals.photos_moved, uris.size))
                    onDone(true)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                    askSystem(MediaStore.createDeleteRequest(activity.contentResolver, left), quantity(R.plurals.photos_moved, uris.size))
                else -> {
                    toast(quantity(R.plurals.move_partial, left.size))
                    onDone(false)
                }
            }
        }
    }

    private fun deleteDirectly(uris: List<Uri>) {
        activity.lifecycleScope.launch {
            val left = withContext(Dispatchers.IO) { PhotoStorage.deleteMediaUris(activity, uris) }
            if (left.isEmpty()) {
                toast(quantity(R.plurals.photos_deleted, uris.size))
            } else {
                toast(quantity(R.plurals.folder_delete_partial_gallery, left.size))
            }
            onDone(left.size < uris.size)
        }
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}
