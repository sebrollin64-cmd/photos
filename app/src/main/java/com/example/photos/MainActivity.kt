package com.example.photos

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.example.photos.databinding.ActivityMainBinding
import java.text.SimpleDateFormat
import java.util.Locale

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "Photos"
    }

    private lateinit var binding: ActivityMainBinding
    private var imageCapture: ImageCapture? = null

    /** True while the user is in the "All files access" settings screen. */
    private var waitingForAllFilesAccess = false

    private val requiredPermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            arrayOf(Manifest.permission.CAMERA, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            arrayOf(Manifest.permission.CAMERA)
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.all { it }) {
                startCamera()
            } else {
                Toast.makeText(this, R.string.permission_denied, Toast.LENGTH_LONG).show()
            }
        }

    /** Read permission for the auto-move option. */
    private val readPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (!AutoMove.needsAllFilesAccess && !result.values.all { it }) {
                autoMoveFailed(getString(R.string.auto_move_permission_denied))
            } else {
                continueEnablingAutoMove()
            }
        }

    /** Android folder picker. */
    private val folderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult // cancelled: keep the current choice
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            try {
                // Keep access to the folder after the app or the phone restarts
                contentResolver.takePersistableUriPermission(uri, flags)
            } catch (e: SecurityException) {
                Log.e(TAG, "Cannot keep access to the folder", e)
                Toast.makeText(this, "Ce dossier ne peut pas être utilisé", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            // Release the previous folder
            PhotoStorage.chosenFolder(this)?.takeIf { it != uri }?.let { old ->
                try {
                    contentResolver.releasePersistableUriPermission(old, flags)
                } catch (_: SecurityException) {
                }
            }
            PhotoStorage.setChosenFolder(this, uri)
            if (AutoMove.isEnabled(this) && PhotoStorage.isCameraFolder(uri)) {
                AutoMove.disable(this)
                Toast.makeText(this, R.string.auto_move_camera_folder, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "Dossier : ${PhotoStorage.displayName(this)}", Toast.LENGTH_SHORT).show()
            }
            updateUi()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.captureButton.setOnClickListener { takePhoto() }
        binding.menuButton.setOnClickListener { showMenu() }
        // Click (not "checked changed") so updateUi() can set the switch without side effects
        binding.autoMoveSwitch.setOnClickListener {
            if (binding.autoMoveSwitch.isChecked) {
                startEnablingAutoMove()
            } else {
                AutoMove.disable(this)
                updateUi()
            }
        }

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            permissionLauncher.launch(requiredPermissions)
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingForAllFilesAccess) {
            // Back from the "All files access" settings screen
            waitingForAllFilesAccess = false
            if (AutoMove.hasAllFilesAccess()) {
                finishEnablingAutoMove()
            } else {
                autoMoveFailed(getString(R.string.auto_move_all_files_denied))
            }
        } else if (AutoMove.isEnabled(this)) {
            if (AutoMove.hasPermissions(this)) {
                AutoMove.schedule(this) // also moves right away what is waiting
            } else {
                AutoMove.disable(this)
                Toast.makeText(this, R.string.auto_move_permission_lost, Toast.LENGTH_LONG).show()
            }
        }
        updateUi()
    }

    /** ⋮ menu: choose the folder, open the gallery. */
    private fun showMenu() {
        PopupMenu(this, binding.menuButton).apply {
            menuInflater.inflate(R.menu.main_menu, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_choose_folder -> folderPicker.launch(PhotoStorage.chosenFolder(this@MainActivity))
                    R.id.action_gallery -> startActivity(Intent(this@MainActivity, GalleryActivity::class.java))
                }
                true
            }
            show()
        }
    }

    private fun allPermissionsGranted() = requiredPermissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun updateUi() {
        binding.folderLabel.text = "Dossier : ${PhotoStorage.displayName(this)}"
        val enabled = AutoMove.isEnabled(this)
        binding.autoMoveSwitch.isChecked = enabled
        binding.autoMoveStatus.text = if (enabled) {
            getString(R.string.auto_move_status, AutoMove.movedCount(this))
        } else {
            getString(R.string.auto_move_off)
        }
    }

    // --- Auto-move option: permissions step by step ---

    private fun startEnablingAutoMove() {
        if (PhotoStorage.isCameraFolder(PhotoStorage.chosenFolder(this))) {
            autoMoveFailed(getString(R.string.auto_move_camera_folder))
            return
        }
        val missing = AutoMove.runtimePermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            readPermissionLauncher.launch(missing.toTypedArray())
        } else {
            continueEnablingAutoMove()
        }
    }

    private fun continueEnablingAutoMove() {
        if (AutoMove.hasAllFilesAccess()) {
            finishEnablingAutoMove()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.auto_move_dialog_title)
            .setMessage(R.string.auto_move_dialog_message)
            .setPositiveButton(R.string.auto_move_dialog_ok) { _, _ -> openAllFilesAccessSettings() }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                autoMoveFailed(getString(R.string.auto_move_all_files_denied))
            }
            .setOnCancelListener { autoMoveFailed(getString(R.string.auto_move_all_files_denied)) }
            .show()
    }

    private fun openAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        waitingForAllFilesAccess = true
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    private fun finishEnablingAutoMove() {
        AutoMove.enable(this)
        updateUi()
        Toast.makeText(this, R.string.auto_move_enabled, Toast.LENGTH_LONG).show()
    }

    private fun autoMoveFailed(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        updateUi()
    }

    // --- Camera ---

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val cameraProvider = providerFuture.get()

            val preview = Preview.Builder().build().also {
                it.surfaceProvider = binding.previewView.surfaceProvider
            }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture
                )
            } catch (e: Exception) {
                Log.e(TAG, "Cannot start the camera", e)
                Toast.makeText(this, "Erreur caméra : ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val imageCapture = imageCapture ?: return
        val now = System.currentTimeMillis()
        val name = "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now) + ".jpg"

        val target = PhotoStorage.newImage(this, name, "image/jpeg", now)
        if (target == null) {
            Toast.makeText(this, "Dossier inaccessible. Choisis un autre dossier.", Toast.LENGTH_LONG).show()
            updateUi()
            return
        }
        val folderName = PhotoStorage.displayName(this)

        binding.captureButton.isEnabled = false
        imageCapture.takePicture(
            ImageCapture.OutputFileOptions.Builder(target.stream).build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    binding.captureButton.isEnabled = true
                    try {
                        target.commit()
                        Toast.makeText(
                            this@MainActivity, "Photo enregistrée dans $folderName", Toast.LENGTH_SHORT
                        ).show()
                    } catch (e: Exception) {
                        Log.e(TAG, "Cannot finish saving the photo", e)
                        target.abort()
                        Toast.makeText(this@MainActivity, "Erreur : ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }

                override fun onError(exc: ImageCaptureException) {
                    target.abort()
                    binding.captureButton.isEnabled = true
                    Log.e(TAG, "Photo capture failed", exc)
                    Toast.makeText(this@MainActivity, "Erreur : ${exc.message}", Toast.LENGTH_LONG).show()
                }
            }
        )
    }
}
