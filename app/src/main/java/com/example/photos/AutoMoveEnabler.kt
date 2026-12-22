package com.example.photos

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/**
 * Turns the auto-move option on, asking step by step for what Android needs:
 * reading the photos, "All files access" (Android 11+), then notifications (Android 13+).
 * Must be created while the activity is being built; call [onResume] from the activity's onResume.
 */
class AutoMoveEnabler(
    private val activity: ComponentActivity,
    /** Called when the option changed or its permissions may have. */
    private val onChanged: () -> Unit,
) {
    /** True while the user is in the "All files access" settings screen. */
    private var waitingForAllFilesAccess = false

    private val readPermission =
        activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (!AutoMove.needsAllFilesAccess && !result.values.all { it }) {
                failed(R.string.auto_move_permission_denied)
            } else {
                askAllFilesAccess()
            }
        }

    private val notificationPermission =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { onChanged() }

    fun enable() {
        if (AutoMove.isSourceFolder(activity, PhotoStorage.current(activity))) {
            failed(R.string.auto_move_camera_folder)
            return
        }
        val missing = AutoMove.runtimePermissions.filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) readPermission.launch(missing.toTypedArray()) else askAllFilesAccess()
    }

    fun disable() {
        AutoMove.disable(activity)
        onChanged()
    }

    private fun askAllFilesAccess() {
        if (AutoMove.hasAllFilesAccess()) {
            finish()
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.auto_move_dialog_title)
            .setMessage(R.string.auto_move_dialog_message)
            .setPositiveButton(R.string.auto_move_dialog_ok) { _, _ -> openAllFilesAccessSettings() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> failed(R.string.auto_move_all_files_denied) }
            .setOnCancelListener { failed(R.string.auto_move_all_files_denied) }
            .show()
    }

    fun openAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        waitingForAllFilesAccess = true
        try {
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${activity.packageName}"))
            )
        } catch (_: Exception) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    fun askNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotifications()) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun hasNotifications(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun hasReadPermission(): Boolean = AutoMove.runtimePermissions.all {
        ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
    } || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && AutoMove.hasAllFilesAccess())

    private fun finish() {
        AutoMove.enable(activity)
        onChanged()
        Toast.makeText(activity, R.string.auto_move_enabled, Toast.LENGTH_LONG).show()
        askNotifications() // to show "N photos moved"
    }

    private fun failed(message: Int) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        onChanged()
    }

    /** Back from the settings screen, or the user removed a permission meanwhile. */
    fun onResume() {
        if (waitingForAllFilesAccess) {
            waitingForAllFilesAccess = false
            if (AutoMove.hasAllFilesAccess()) {
                if (!AutoMove.isEnabled(activity)) finish() else onChanged()
            } else if (!AutoMove.isEnabled(activity)) {
                failed(R.string.auto_move_all_files_denied)
            }
        } else if (AutoMove.isEnabled(activity)) {
            if (AutoMove.hasPermissions(activity)) {
                AutoMove.schedule(activity) // also moves right away what is waiting
            } else {
                AutoMove.disable(activity)
                Toast.makeText(activity, R.string.auto_move_permission_lost, Toast.LENGTH_LONG).show()
            }
        }
        onChanged()
    }
}
