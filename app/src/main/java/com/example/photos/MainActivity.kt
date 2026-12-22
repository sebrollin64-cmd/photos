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
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaActionSound
import android.media.ToneGenerator
import android.graphics.Matrix
import android.util.Size
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.camera.core.Camera
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.text.SimpleDateFormat
import java.util.Locale

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "Photos"
        private const val MODE_NIGHT_FUSION = 100
        private const val MODE_PORTRAIT_ML = 101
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
        binding.switchCameraButton.setOnClickListener { if (!locked) switchCamera() }
        binding.flashButton.setOnClickListener { cycleFlash() }
        binding.timerButton.setOnClickListener { cycleTimer() }
        updateTimerButton()
        binding.previewView.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP) v.performClick()
            true
        }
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

    /** Flash: auto, on or off (ImageCapture.FLASH_MODE_*), remembered between launches. */
    private var flashMode: Int
        get() = PhotoStorage.prefs(this).getInt("flash", ImageCapture.FLASH_MODE_AUTO)
        set(value) = PhotoStorage.prefs(this).edit { putInt("flash", value) }

    /** Timer: 0 (off), 3 or 10 seconds, remembered between launches. */
    private var timerSeconds: Int
        get() = PhotoStorage.prefs(this).getInt("timer", 0)
        set(value) = PhotoStorage.prefs(this).edit { putInt("timer", value) }

    private var countdownJob: Job? = null
    private val beeper by lazy { runCatching { ToneGenerator(AudioManager.STREAM_SYSTEM, 80) }.getOrNull() }

    /** True while a photo is being taken or the timer runs: camera and mode can't change. */
    private val locked: Boolean get() = busy || countdownJob?.isActive == true

    /** Phone modes (CameraX Extensions), offered only when the phone supports them. */
    private val modeLabels = linkedMapOf(
        ExtensionMode.HDR to R.string.mode_hdr,
        ExtensionMode.BOKEH to R.string.mode_portrait_phone,
        ExtensionMode.NIGHT to R.string.mode_night_phone,
    )

    /** The app's own modes, available on every phone. */
    private val customModes = linkedMapOf(
        MODE_PORTRAIT_ML to R.string.mode_portrait,
        MODE_NIGHT_FUSION to R.string.mode_night,
    )

    private var camera: Camera? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()

    /** Android's standard camera "click" sound. */
    private val shutterSound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }
    private var zoomRatio = 1f
    private var busy = false

    private val hideZoomLabel = Runnable { binding.zoomLabel.visibility = View.GONE }

    /** Pinch with two fingers on the preview to zoom. */
    private val scaleDetector by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val cam = camera ?: return false
                val state = cam.cameraInfo.zoomState.value ?: return false
                zoomRatio = (zoomRatio * detector.scaleFactor).coerceIn(state.minZoomRatio, state.maxZoomRatio)
                cam.cameraControl.setZoomRatio(zoomRatio)
                binding.zoomLabel.text = getString(R.string.zoom_label, zoomRatio)
                binding.zoomLabel.visibility = View.VISIBLE
                binding.zoomLabel.removeCallbacks(hideZoomLabel)
                binding.zoomLabel.postDelayed(hideZoomLabel, 1200)
                return true
            }
        })
    }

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
        if (cameraMode != ExtensionMode.NONE && cameraMode !in available && cameraMode !in customModes) {
            cameraMode = ExtensionMode.NONE
        }
        val selector = if (manager != null && cameraMode in available) {
            manager.getExtensionEnabledCameraSelector(baseSelector, cameraMode)
        } else {
            baseSelector
        }

        val preview = Preview.Builder().build().also {
            it.surfaceProvider = binding.previewView.surfaceProvider
        }
        imageCapture = ImageCapture.Builder().apply {
            // No flash for the night mode: it merges several quick shots
            setFlashMode(if (cameraMode == MODE_NIGHT_FUSION) ImageCapture.FLASH_MODE_OFF else flashMode)
            when (cameraMode) {
                ExtensionMode.NONE -> setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                MODE_NIGHT_FUSION -> {
                    // Several quick shots, at ~5 megapixels so merging stays fast
                    setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(2560, 1920), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                            )
                            .build()
                    )
                }
                MODE_PORTRAIT_ML -> setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            }
        }.build()

        try {
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, imageCapture)
            zoomRatio = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
            updateFlashButton()
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start the camera", e)
            camera = null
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

    /** Mode bar above the shutter: Normal, the app's modes, then the phone's modes it supports. */
    private fun showModes(available: List<Int>) {
        val bar = binding.modeBar
        bar.removeAllViews()
        val pad = (10 * resources.displayMetrics.density).toInt()
        val modes = listOf(ExtensionMode.NONE to R.string.mode_normal) +
            customModes.map { it.key to it.value } +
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
                    if (mode != cameraMode && !locked) {
                        cameraMode = mode
                        bindCamera()
                    }
                }
            })
        }
    }

    // --- Flash and timer buttons ---

    private fun cycleFlash() {
        if (cameraMode == MODE_NIGHT_FUSION) {
            Toast.makeText(this, R.string.flash_night, Toast.LENGTH_SHORT).show()
            return
        }
        flashMode = when (flashMode) {
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
            else -> ImageCapture.FLASH_MODE_AUTO
        }
        imageCapture?.flashMode = flashMode
        updateFlashButton()
        val text = when (flashMode) {
            ImageCapture.FLASH_MODE_AUTO -> R.string.flash_auto
            ImageCapture.FLASH_MODE_ON -> R.string.flash_on
            else -> R.string.flash_off
        }
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    /** Shows the flash button only when the current camera has a flash. */
    private fun updateFlashButton() {
        val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
        binding.flashButton.visibility = if (hasFlash) View.VISIBLE else View.GONE
        val night = cameraMode == MODE_NIGHT_FUSION
        binding.flashButton.setImageResource(
            when {
                night -> R.drawable.ic_flash_off
                flashMode == ImageCapture.FLASH_MODE_ON -> R.drawable.ic_flash_on
                flashMode == ImageCapture.FLASH_MODE_OFF -> R.drawable.ic_flash_off
                else -> R.drawable.ic_flash_auto
            }
        )
        binding.flashButton.alpha = if (night) 0.4f else 1f
    }

    private fun cycleTimer() {
        if (countdownJob?.isActive == true) return
        timerSeconds = when (timerSeconds) {
            0 -> 3
            3 -> 10
            else -> 0
        }
        updateTimerButton()
        Toast.makeText(
            this,
            if (timerSeconds == 0) getString(R.string.timer_off) else getString(R.string.timer_on, timerSeconds),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun updateTimerButton() {
        binding.timerButton.text = if (timerSeconds == 0) "" else "${timerSeconds}s"
        binding.timerButton.alpha = if (timerSeconds == 0) 0.7f else 1f
    }

    private fun takePhoto() {
        // Pressing again during the countdown cancels it
        if (countdownJob?.isActive == true) {
            countdownJob?.cancel()
            Toast.makeText(this, R.string.timer_cancelled, Toast.LENGTH_SHORT).show()
            return
        }
        if (busy || imageCapture == null) return
        val seconds = timerSeconds
        if (seconds == 0) {
            shoot()
            return
        }
        countdownJob = lifecycleScope.launch {
            try {
                for (left in seconds downTo 1) {
                    binding.countdownLabel.text = left.toString()
                    binding.countdownLabel.visibility = View.VISIBLE
                    beeper?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
                    delay(1000)
                }
            } finally {
                binding.countdownLabel.visibility = View.GONE
            }
            countdownJob = null
            shoot()
        }
    }

    private fun shoot() {
        val imageCapture = imageCapture ?: return
        if (busy) return
        shutterSound.play(MediaActionSound.SHUTTER_CLICK)
        when (cameraMode) {
            MODE_NIGHT_FUSION -> lifecycleScope.launch { takeNightPhoto(imageCapture) }
            MODE_PORTRAIT_ML -> lifecycleScope.launch { takePortraitPhoto(imageCapture) }
            else -> takeNormalPhoto(imageCapture)
        }
    }

    private fun takeNormalPhoto(imageCapture: ImageCapture) {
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

    // --- App modes: night (several photos merged) and portrait (ML Kit) ---

    private fun setBusy(text: String?) {
        busy = text != null
        binding.captureButton.isEnabled = !busy
        binding.busyLabel.text = text
        binding.busyLabel.visibility = if (busy) View.VISIBLE else View.GONE
    }

    /** Takes a photo in memory. Returns the picture and how much it must be turned. */
    private suspend fun captureFrame(capture: ImageCapture): Pair<Bitmap, Int> =
        suspendCancellableCoroutine { cont ->
            capture.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val bitmap = image.toBitmap()
                        val rotation = image.imageInfo.rotationDegrees
                        image.close()
                        cont.resume(bitmap to rotation)
                    } catch (e: Throwable) {
                        image.close()
                        cont.resumeWithException(e)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    cont.resumeWithException(exception)
                }
            })
        }

    private fun rotated(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return bitmap
        val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        if (out !== bitmap) bitmap.recycle()
        return out
    }

    private suspend fun saveBitmap(bitmap: Bitmap): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val name = "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now) + ".jpg"
        val target = PhotoStorage.newImage(this@MainActivity, name, "image/jpeg", now) ?: return@withContext false
        try {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, target.stream)
            target.commit()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Cannot save the photo", e)
            target.abort()
            false
        }
    }

    private fun toastSaved(ok: Boolean, extra: String? = null) {
        val text = if (ok) {
            extra ?: "Photo enregistrée dans ${PhotoStorage.displayName(this)}"
        } else {
            "Dossier inaccessible. Choisis un autre dossier."
        }
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private suspend fun takeNightPhoto(capture: ImageCapture) {
        val cam = camera
        val exposure = cam?.cameraInfo?.exposureState
        try {
            // Slightly brighter shots (+ about 1 EV) when the phone allows it
            if (cam != null && exposure != null && exposure.isExposureCompensationSupported) {
                val target = exposure.exposureCompensationRange.upper / 2
                if (target > 0) {
                    cam.cameraControl.setExposureCompensationIndex(target)
                    delay(600)
                }
            }
            val frames = NightFusion.FRAMES
            setBusy(getString(R.string.night_hold_still, 1, frames))
            val (first, rotation) = captureFrame(capture)
            val fusion = withContext(Dispatchers.Default) { NightFusion(first).also { first.recycle() } }
            for (i in 2..frames) {
                setBusy(getString(R.string.night_hold_still, i, frames))
                val (frame, _) = captureFrame(capture)
                withContext(Dispatchers.Default) {
                    fusion.addFrame(frame)
                    frame.recycle()
                }
            }
            if (cam != null && exposure?.isExposureCompensationSupported == true) cam.cameraControl.setExposureCompensationIndex(0)
            setBusy(getString(R.string.processing))
            val result = withContext(Dispatchers.Default) { rotated(fusion.result(), rotation) }
            val ok = saveBitmap(result)
            result.recycle()
            toastSaved(ok, if (ok) getString(R.string.night_done, fusion.framesMerged) else null)
        } catch (e: Throwable) {
            Log.e(TAG, "Night photo failed", e)
            Toast.makeText(this, "Erreur : ${e.message}", Toast.LENGTH_LONG).show()
        } finally {
            if (cam != null && exposure?.isExposureCompensationSupported == true) cam.cameraControl.setExposureCompensationIndex(0)
            setBusy(null)
        }
    }

    private suspend fun takePortraitPhoto(capture: ImageCapture) {
        try {
            setBusy(getString(R.string.processing))
            val (raw, rotation) = captureFrame(capture)
            val photo = withContext(Dispatchers.Default) {
                val r = rotated(raw, rotation)
                if (r.isMutable) r else r.copy(Bitmap.Config.ARGB_8888, true).also { r.recycle() }
            }
            val blurred = withContext(Dispatchers.Default) { PortraitBlur.apply(photo) }
            val ok = saveBitmap(blurred ?: photo)
            if (blurred != null) blurred.recycle()
            photo.recycle()
            if (blurred == null && ok) {
                Toast.makeText(this, R.string.portrait_no_person, Toast.LENGTH_LONG).show()
            } else {
                toastSaved(ok)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Portrait photo failed", e)
            Toast.makeText(this, "Erreur : ${e.message}", Toast.LENGTH_LONG).show()
        } finally {
            setBusy(null)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        shutterSound.release()
        beeper?.release()
    }
}
