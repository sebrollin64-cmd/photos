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
import android.graphics.Typeface
import android.view.View
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.edit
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.captureButton.setOnClickListener { takePhoto() }
        binding.menuButton.setOnClickListener { showMenu() }
        binding.switchCameraButton.setOnClickListener { switchCamera() }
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
                    R.id.action_choose_folder -> startActivity(Intent(this@MainActivity, FoldersActivity::class.java))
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
        if (PhotoStorage.isCameraFolder(PhotoStorage.current(this))) {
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

    private var cameraProvider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null

    /** Back or front camera, remembered between launches. */
    private var lensFacing: Int
        get() = PhotoStorage.prefs(this).getInt("lens", CameraSelector.LENS_FACING_BACK)
        set(value) = PhotoStorage.prefs(this).edit { putInt("lens", value) }

    /** Normal, portrait, night or HDR, remembered between launches. */
    private var cameraMode: Int
        get() = PhotoStorage.prefs(this).getInt("mode", ExtensionMode.NONE)
        set(value) = PhotoStorage.prefs(this).edit { putInt("mode", value) }

    /** Modes offered, in this order, when the phone supports them. */
    private val modeLabels = linkedMapOf(
        ExtensionMode.BOKEH to R.string.mode_portrait,
        ExtensionMode.NIGHT to R.string.mode_night,
        ExtensionMode.HDR to R.string.mode_hdr,
    )

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            cameraProvider = provider
            // Asks the phone which special modes (portrait, night, HDR) it supports
            val extensionsFuture = ExtensionsManager.getInstanceAsync(this, provider)
            extensionsFuture.addListener({
                extensionsManager = try {
                    extensionsFuture.get()
                } catch (e: Exception) {
                    Log.w(TAG, "Camera extensions not available", e)
                    null
                }
                bindCamera()
            }, ContextCompat.getMainExecutor(this))
        }, ContextCompat.getMainExecutor(this))
    }

    private fun hasLens(provider: ProcessCameraProvider, facing: Int) = try {
        provider.hasCamera(CameraSelector.Builder().requireLensFacing(facing).build())
    } catch (e: Exception) {
        false
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        val hasBack = hasLens(provider, CameraSelector.LENS_FACING_BACK)
        val hasFront = hasLens(provider, CameraSelector.LENS_FACING_FRONT)
        if (lensFacing == CameraSelector.LENS_FACING_FRONT && !hasFront) lensFacing = CameraSelector.LENS_FACING_BACK
        if (lensFacing == CameraSelector.LENS_FACING_BACK && !hasBack) lensFacing = CameraSelector.LENS_FACING_FRONT
        binding.switchCameraButton.visibility = if (hasBack && hasFront) View.VISIBLE else View.INVISIBLE

        val baseSelector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        val manager = extensionsManager
        val available = modeLabels.keys.filter { mode ->
            manager != null && runCatching { manager.isExtensionAvailable(baseSelector, mode) }.getOrDefault(false)
        }
        if (cameraMode != ExtensionMode.NONE && cameraMode !in available) cameraMode = ExtensionMode.NONE
        val selector = if (manager != null && cameraMode != ExtensionMode.NONE) {
            manager.getExtensionEnabledCameraSelector(baseSelector, cameraMode)
        } else {
            baseSelector
        }

        val preview = Preview.Builder().build().also {
            it.surfaceProvider = binding.previewView.surfaceProvider
        }
        imageCapture = ImageCapture.Builder().apply {
            // Special modes need their own (slower) processing: only speed up normal mode
            if (cameraMode == ExtensionMode.NONE) setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
        }.build()

        try {
            provider.unbindAll()
            provider.bindToLifecycle(this, selector, preview, imageCapture)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start the camera", e)
            if (cameraMode != ExtensionMode.NONE) {
                // The mode failed on this phone: go back to normal
                cameraMode = ExtensionMode.NONE
                Toast.makeText(this, R.string.mode_unavailable, Toast.LENGTH_SHORT).show()
                bindCamera()
                return
            }
            Toast.makeText(this, "Erreur caméra : ${e.message}", Toast.LENGTH_LONG).show()
        }
        showModes(available)
    }

    private fun switchCamera() {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        bindCamera()
    }

    /** Mode bar above the shutter; hidden when the phone has no special mode. */
    private fun showModes(available: List<Int>) {
        val bar = binding.modeBar
        bar.removeAllViews()
        if (available.isEmpty()) {
            bar.visibility = View.GONE
            return
        }
        bar.visibility = View.VISIBLE
        val pad = (10 * resources.displayMetrics.density).toInt()
        val modes = listOf(ExtensionMode.NONE to R.string.mode_normal) +
            available.map { it to modeLabels.getValue(it) }
        for ((mode, label) in modes) {
            val selected = mode == cameraMode
            bar.addView(TextView(this).apply {
                setText(label)
                textSize = 14f
                setPadding(pad, pad / 2, pad, pad / 2)
                setTextColor(if (selected) 0xFFFFC107.toInt() else 0xFFFFFFFF.toInt())
                setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setShadowLayer(4f, 0f, 1f, 0xCC000000.toInt())
                setOnClickListener {
                    if (mode != cameraMode) {
                        cameraMode = mode
                        bindCamera()
                    }
                }
            })
        }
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
