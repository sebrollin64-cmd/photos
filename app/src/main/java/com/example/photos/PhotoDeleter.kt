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
 * Deletes photos of the phone library after asking "Supprimer N photos ?".
 * On Android 11+, photos made by another app need one more confirmation from Android.
 * Must be created while the activity is being built (it registers a result callback).
 */
class PhotoDeleter(
    private val activity: ComponentActivity,
    /** Called after the deletion attempt, with true if the photos were deleted. */
    private val onDone: (deleted: Boolean) -> Unit,
) {
    private var pendingCount = 0

    private val systemConfirm =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val ok = result.resultCode == Activity.RESULT_OK
            toast(
                if (ok) activity.resources.getQuantityString(R.plurals.photos_deleted, pendingCount, pendingCount)
                else activity.getString(R.string.photos_not_deleted)
            )
            onDone(ok)
        }

    fun confirmAndDelete(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val n = uris.size
        AlertDialog.Builder(activity)
            .setTitle(activity.resources.getQuantityString(R.plurals.delete_photos_title, n, n))
            .setMessage(R.string.delete_photos_message)
            .setPositiveButton(R.string.delete) { _, _ -> delete(uris) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun delete(uris: List<Uri>) {
        activity.lifecycleScope.launch {
            val notDeleted = withContext(Dispatchers.IO) { PhotoStorage.deleteMediaUris(activity, uris) }
            pendingCount = uris.size
            when {
                notDeleted.isEmpty() -> {
                    toast(activity.resources.getQuantityString(R.plurals.photos_deleted, uris.size, uris.size))
                    onDone(true)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    val request = MediaStore.createDeleteRequest(activity.contentResolver, notDeleted)
                    systemConfirm.launch(IntentSenderRequest.Builder(request.intentSender).build())
                }
                else -> {
                    val n = notDeleted.size
                    toast(activity.resources.getQuantityString(R.plurals.folder_delete_partial_gallery, n, n))
                    onDone(notDeleted.size < uris.size)
                }
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}
