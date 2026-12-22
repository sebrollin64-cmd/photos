package com.example.photos

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Typeface
import android.media.AudioManager
import android.media.MediaActionSound
import android.media.MediaScannerConnection
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.util.Rational
import android.util.Size
import android.view.Gravity
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.MirrorMode
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileDescriptorOutputOptions
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.OutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import coil.load
import com.example.photos.databinding.ActivityMainBinding
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "Photos"
        private const val MODE_NIGHT_FUSION = 100
        private const val MODE_PORTRAIT_ML = 101
        private const val MODE_VIDEO = 102
        private const val NEW_FOLDER = 10_000
        private const val MANAGE_FOLDERS = 10_001
        private const val MAX_BURST = 60
    }

    private lateinit var binding: ActivityMainBinding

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

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) Toast.makeText(this, R.string.video_no_audio, Toast.LENGTH_LONG).show()
        }

    /** Turns auto-move on (asks the permissions step by step). */
    private val autoMoveEnabler = AutoMoveEnabler(this) { updateUi() }

    // --- Settings remembered between launches ---

    private val prefs by lazy { PhotoStorage.prefs(this) }

    /** Back or front camera. */
    private var lensFacing: Int
        get() = prefs.getInt("lens", CameraSelector.LENS_FACING_BACK)
        set(value) = prefs.edit { putInt("lens", value) }

    /** Normal, video, the app's modes or a phone mode (ExtensionMode). */
    private var cameraMode: Int
        get() = prefs.getInt("mode", ExtensionMode.NONE)
        set(value) = prefs.edit { putInt("mode", value) }

    /** Flash: auto, on or off (ImageCapture.FLASH_MODE_*). */
    private var flashMode: Int
        get() = prefs.getInt("flash", ImageCapture.FLASH_MODE_AUTO)
        set(value) = prefs.edit { putInt("flash", value) }

    /** Timer: 0 (off), 3 or 10 seconds. */
    private var timerSeconds: Int
        get() = prefs.getInt("timer", 0)
        set(value) = prefs.edit { putInt("timer", value) }

    /** Photo format: "4:3", "16:9" or "1:1". */
    private var aspect: String
        get() = prefs.getString("aspect", "4:3") ?: "4:3"
        set(value) = prefs.edit { putString("aspect", value) }

    private var showGrid: Boolean
        get() = prefs.getBoolean("grid", false)
        set(value) = prefs.edit { putBoolean("grid", value) }

    private var showLevel: Boolean
        get() = prefs.getBoolean("level", false)
        set(value) = prefs.edit { putBoolean("level", value) }

    /** Look for QR codes in the normal photo mode. */
    private var scanQr: Boolean
        get() = prefs.getBoolean("qr", true)
        set(value) = prefs.edit { putBoolean("qr", value) }

    /** Front camera: keep the photo as seen in the preview (mirror). */
    private var mirrorSelfie: Boolean
        get() = prefs.getBoolean("mirror", false)
        set(value) = prefs.edit { putBoolean("mirror", value) }

    /** True when the photo of the front camera must be mirrored. */
    private val mirrorNow: Boolean get() = mirrorSelfie && lensFacing == CameraSelector.LENS_FACING_FRONT

    /** Portrait mode blur strength, 0…4. */
    private var blurStrength: Int
        get() = prefs.getInt("blur", PortraitBlur.DEFAULT_STRENGTH)
        set(value) = prefs.edit { putInt("blur", value) }

    // --- Camera state ---

    private var cameraProvider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var zoomRatio = 1f
    private var busy = false
    private var countdownJob: Job? = null

    /** True while a photo is being taken, the timer runs or a video records: settings can't change. */
    private val locked: Boolean get() = busy || recording != null || countdownJob?.isActive == true

    private val sounds = MediaActionSound().apply {
        load(MediaActionSound.SHUTTER_CLICK)
        load(MediaActionSound.START_VIDEO_RECORDING)
        load(MediaActionSound.STOP_VIDEO_RECORDING)
    }
    private val beeper by lazy { runCatching { ToneGenerator(AudioManager.STREAM_SYSTEM, 80) }.getOrNull() }

    /** Image loader that can also show the first frame of a video. */
    private val thumbnailLoader by lazy {
        ImageLoader.Builder(this).components { add(VideoFrameDecoder.Factory()) }.build()
    }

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
        MODE_VIDEO to R.string.mode_video,
    )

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

    /** Tap on the preview: focus and set the exposure there. */
    private val tapDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                focusAt(e.x, e.y)
                return true
            }
        })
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
        binding.lastPhoto.setOnClickListener { openLastCaptured() }
        binding.folderLabel.setOnClickListener { if (!locked) showFolderPicker() }
        binding.autoMoveChip.setOnClickListener { if (!locked) showAutoMoveMenu() }
        setUpBurst()
        setUpExposure()
        updateTimerButton()
        binding.previewView.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            if (!scaleDetector.isInProgress) tapDetector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP) v.performClick()
            true
        }
        binding.blurSeek.max = PortraitBlur.MAX_STRENGTH
        binding.blurSeek.progress = blurStrength
        binding.blurSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) blurStrength = progress
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
        // Click (not "checked changed") so updateUi() can set the switch without side effects

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            permissionLauncher.launch(requiredPermissions)
        }
    }

    override fun onResume() {
        super.onResume()
        autoMoveEnabler.onResume()
        updateUi()
        updateLastCaptured()
        if (showLevel) binding.levelView.start()
    }

    override fun onPause() {
        super.onPause()
        binding.levelView.stop()
        burstActive = false
    }

    override fun onStop() {
        super.onStop()
        // Leaving the app stops a video being recorded (it is saved)
        recording?.stop()
    }

    /** Volume buttons take the photo (or start / stop the video). */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.repeatCount == 0) takePhoto()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) return true
        return super.onKeyUp(keyCode, event)
    }

    /** ⋮ menu: folder, gallery, grid, format. */
    private fun showMenu() {
        PopupMenu(this, binding.menuButton).apply {
            menuInflater.inflate(R.menu.main_menu, menu)
            menu.findItem(R.id.action_grid).isChecked = showGrid
            menu.findItem(R.id.action_level).isChecked = showLevel
            menu.findItem(R.id.action_qr).isChecked = scanQr
            menu.findItem(R.id.action_mirror).isChecked = mirrorSelfie
            menu.findItem(
                when (aspect) {
                    "16:9" -> R.id.ratio_16_9
                    "1:1" -> R.id.ratio_1_1
                    else -> R.id.ratio_4_3
                }
            ).isChecked = true
            menu.findItem(R.id.action_ratio).isEnabled = !locked
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_choose_folder -> startActivity(Intent(this@MainActivity, FoldersActivity::class.java))
                    R.id.action_gallery -> startActivity(Intent(this@MainActivity, GalleryActivity::class.java))
                    R.id.action_auto_move -> startActivity(Intent(this@MainActivity, AutoMoveActivity::class.java))
                    R.id.action_level -> {
                        showLevel = !showLevel
                        updateUi()
                        if (showLevel) binding.levelView.start() else binding.levelView.stop()
                    }
                    R.id.action_qr -> {
                        scanQr = !scanQr
                        Toast.makeText(this@MainActivity, if (scanQr) R.string.qr_on else R.string.qr_off, Toast.LENGTH_SHORT).show()
                        if (!locked) bindCamera()
                    }
                    R.id.action_mirror -> {
                        mirrorSelfie = !mirrorSelfie
                        Toast.makeText(this@MainActivity, if (mirrorSelfie) R.string.mirror_on else R.string.mirror_off, Toast.LENGTH_LONG).show()
                        if (!locked) bindCamera() // videos too
                    }
                    R.id.action_grid -> {
                        showGrid = !showGrid
                        binding.gridOverlay.visibility = if (showGrid) View.VISIBLE else View.GONE
                    }
                    R.id.ratio_4_3 -> changeAspect("4:3")
                    R.id.ratio_16_9 -> changeAspect("16:9")
                    R.id.ratio_1_1 -> changeAspect("1:1")
                }
                true
            }
            show()
        }
    }

    private fun changeAspect(value: String) {
        if (value == aspect || locked) return
        aspect = value
        bindCamera()
    }

    private fun allPermissionsGranted() = requiredPermissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun updateUi() {
        binding.folderLabel.text = PhotoStorage.name(PhotoStorage.current(this))
        val enabled = AutoMove.isEnabled(this)
        binding.autoMoveChip.text = if (enabled) {
            getString(R.string.auto_move_chip_on, AutoMove.movedCount(this))
        } else {
            getString(R.string.auto_move_chip_off)
        }
        binding.autoMoveChip.setBackgroundResource(if (enabled) R.drawable.chip_auto_on else R.drawable.chip_background)
        binding.gridOverlay.visibility = if (showGrid) View.VISIBLE else View.GONE
        binding.levelView.visibility = if (showLevel) View.VISIBLE else View.GONE
    }

    // --- Auto-move chip (top left) ---

    private fun showAutoMoveMenu() {
        val enabled = AutoMove.isEnabled(this)
        PopupMenu(this, binding.autoMoveChip).apply {
            menu.add(0, 1, 0, if (enabled) R.string.auto_move_turn_off else R.string.auto_move_turn_on)
            menu.add(0, 2, 1, R.string.auto_move_open)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> if (enabled) autoMoveEnabler.disable() else autoMoveEnabler.enable()
                    2 -> startActivity(Intent(this@MainActivity, AutoMoveActivity::class.java))
                }
                true
            }
            show()
        }
    }

    // --- Quick folder switch (touch the folder name) ---

    private fun showFolderPicker() {
        val folders = PhotoStorage.folders(this)
        val currentId = PhotoStorage.current(this).id
        PopupMenu(this, binding.folderLabel).apply {
            folders.forEachIndexed { i, f ->
                val mark = if (f.id == currentId) "✓  " else "     "
                menu.add(0, i, i, mark + PhotoStorage.name(f))
            }
            menu.add(1, NEW_FOLDER, folders.size, getString(R.string.quick_new_folder))
            menu.add(1, MANAGE_FOLDERS, folders.size + 1, getString(R.string.quick_manage_folders))
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    NEW_FOLDER -> startActivity(
                        Intent(this@MainActivity, FoldersActivity::class.java).putExtra(FoldersActivity.EXTRA_NEW, true)
                    )
                    MANAGE_FOLDERS -> startActivity(Intent(this@MainActivity, FoldersActivity::class.java))
                    else -> folders.getOrNull(item.itemId)?.let { f ->
                        if (AutoMove.isEnabled(this@MainActivity) && AutoMove.isSourceFolder(this@MainActivity, f)) {
                            Toast.makeText(this@MainActivity, R.string.auto_move_camera_folder, Toast.LENGTH_LONG).show()
                        } else {
                            PhotoStorage.select(this@MainActivity, f)
                            updateUi()
                            Toast.makeText(this@MainActivity, getString(R.string.folder_chosen, PhotoStorage.name(f)), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                true
            }
            show()
        }
    }

    // --- Last photo / video thumbnail ---

    private fun updateLastCaptured() {
        val last = PhotoStorage.lastCaptured(this)
        if (last == null) {
            binding.lastPhoto.visibility = View.INVISIBLE
            return
        }
        binding.lastPhoto.visibility = View.VISIBLE
        binding.lastPhoto.load(last.first, thumbnailLoader) {
            crossfade(true)
            listener(onError = { _, _ -> binding.lastPhoto.visibility = View.INVISIBLE })
        }
    }

    private fun openLastCaptured() {
        val (uri, mime) = PhotoStorage.lastCaptured(this) ?: return
        lifecycleScope.launch {
            val place = withContext(Dispatchers.IO) { Gallery.locate(this@MainActivity, uri, mime) }
            if (place?.bucketId != null && !mime.startsWith("video/")) {
                startActivity(
                    Intent(this@MainActivity, PhotoActivity::class.java)
                        .putExtra(PhotoActivity.EXTRA_BUCKET_ID, place.bucketId)
                        .putExtra(PhotoActivity.EXTRA_POSITION, place.position)
                )
            } else {
                // Video, or a folder the phone library doesn't index: open with the phone's viewer
                try {
                    startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(place?.contentUri ?: uri, mime)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Impossible d'ouvrir ce fichier", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // --- Camera ---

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

    /** Width / height of the photo in portrait, from the chosen format. */
    private fun portraitRatio(): Rational = when (aspect) {
        "16:9" -> Rational(9, 16)
        "1:1" -> Rational(1, 1)
        else -> Rational(3, 4)
    }

    /** Sizes the preview (and grid) to the chosen format, centered on the screen. */
    private fun sizePreview(): Boolean {
        val w = binding.root.width
        val h = binding.root.height
        if (w == 0 || h == 0) return false
        val r = portraitRatio()
        var pw = w
        var ph = (w * r.denominator.toFloat() / r.numerator).roundToInt()
        if (ph > h) {
            ph = h
            pw = (h * r.numerator.toFloat() / r.denominator).roundToInt()
        }
        for (v in listOf(binding.previewView, binding.gridOverlay)) {
            v.layoutParams = (v.layoutParams as FrameLayout.LayoutParams).apply {
                width = pw
                height = ph
                gravity = Gravity.CENTER
            }
        }
        return true
    }

    private fun bindCamera() {
        if (!sizePreview()) {
            // Screen not measured yet
            binding.root.post { bindCamera() }
            return
        }
        val provider = cameraProvider ?: return
        val hasBack = hasLens(provider, CameraSelector.LENS_FACING_BACK)
        val hasFront = hasLens(provider, CameraSelector.LENS_FACING_FRONT)
        if (lensFacing == CameraSelector.LENS_FACING_FRONT && !hasFront) lensFacing = CameraSelector.LENS_FACING_BACK
        if (lensFacing == CameraSelector.LENS_FACING_BACK && !hasBack) lensFacing = CameraSelector.LENS_FACING_FRONT
        binding.switchCameraButton.visibility = if (hasBack && hasFront) View.VISIBLE else View.GONE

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

        val ratioStrategy = if (aspect == "16:9") {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        } else {
            AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        }
        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratioStrategy).build())
            .build()
            .also { it.surfaceProvider = binding.previewView.surfaceProvider }

        val isVideo = cameraMode == MODE_VIDEO
        imageCapture = null
        videoCapture = null
        val mainUseCase = if (isVideo) {
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                .setAspectRatio(if (aspect == "16:9") AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3)
                .build()
            VideoCapture.Builder(recorder)
                .setMirrorMode(if (mirrorSelfie) MirrorMode.MIRROR_MODE_ON_FRONT_ONLY else MirrorMode.MIRROR_MODE_OFF)
                .build()
                .also { videoCapture = it }
        } else {
            ImageCapture.Builder().apply {
                // No flash for the night mode: it merges several quick shots
                setFlashMode(if (cameraMode == MODE_NIGHT_FUSION) ImageCapture.FLASH_MODE_OFF else flashMode)
                when (cameraMode) {
                    MODE_NIGHT_FUSION -> {
                        // Several quick shots, at ~5 megapixels so merging stays fast
                        setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        val size = if (aspect == "16:9") Size(2560, 1440) else Size(2560, 1920)
                        setResolutionSelector(
                            ResolutionSelector.Builder()
                                .setAspectRatioStrategy(ratioStrategy)
                                .setResolutionStrategy(
                                    ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                                )
                                .build()
                        )
                    }
                    MODE_PORTRAIT_ML -> {
                        setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratioStrategy).build())
                    }
                    ExtensionMode.NONE -> {
                        setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratioStrategy).build())
                    }
                    // Phone modes: let the phone choose (special modes need their own processing)
                }
            }.build().also { imageCapture = it }
        }

        // Crops the photo / video exactly like the preview (4:3, 16:9 or 1:1)
        val viewPort = ViewPort.Builder(portraitRatio(), binding.previewView.display?.rotation ?: Surface.ROTATION_0)
            .setScaleType(ViewPort.FILL_CENTER)
            .build()
        // Normal photo mode: also look for QR codes
        val analysis = if (scanQr && cameraMode == ExtensionMode.NONE && !qrUnsupported) newQrAnalysis() else null
        fun group(withAnalysis: Boolean) = UseCaseGroup.Builder()
            .setViewPort(viewPort)
            .addUseCase(preview)
            .addUseCase(mainUseCase)
            .apply { if (withAnalysis && analysis != null) addUseCase(analysis) }
            .build()

        camera?.cameraInfo?.zoomState?.removeObservers(this)
        hideQr()
        try {
            provider.unbindAll()
            camera = try {
                provider.bindToLifecycle(this, selector, group(true))
            } catch (e: Exception) {
                if (analysis == null) throw e
                // Too many things at once for this phone: no QR codes
                Log.w(TAG, "No QR scanning on this camera", e)
                qrUnsupported = true
                provider.unbindAll()
                provider.bindToLifecycle(this, selector, group(false))
            }
            zoomRatio = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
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
        updateFlashButton()
        updateShutterLook()
        setUpZoomBar()
        binding.exposureBar.visibility = View.GONE
        binding.blurBar.visibility = if (cameraMode == MODE_PORTRAIT_ML) View.VISIBLE else View.GONE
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
                        if (mode == MODE_VIDEO) askAudioPermission()
                        bindCamera()
                    }
                }
            })
        }
    }

    /** Tap to focus: focus and exposure on that spot, with a ring that fades out. */
    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        val point = binding.previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(4, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        runCatching { cam.cameraControl.startFocusAndMetering(action) }
        showExposure()

        val ring = binding.focusRing
        ring.animate().cancel()
        ring.x = binding.previewView.x + x - ring.width.coerceAtLeast(1) / 2f
        ring.y = binding.previewView.y + y - ring.height.coerceAtLeast(1) / 2f
        if (ring.width == 0) {
            // First time: size not known yet
            ring.post { focusRingAt(x, y) }
        }
        ring.alpha = 1f
        ring.scaleX = 1.4f
        ring.scaleY = 1.4f
        ring.visibility = View.VISIBLE
        ring.animate().scaleX(1f).scaleY(1f).setDuration(250).withEndAction {
            ring.animate().alpha(0f).setStartDelay(900).setDuration(300).withEndAction {
                ring.visibility = View.GONE
            }
        }
    }

    private fun focusRingAt(x: Float, y: Float) {
        val ring = binding.focusRing
        ring.x = binding.previewView.x + x - ring.width / 2f
        ring.y = binding.previewView.y + y - ring.height / 2f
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
        // Video: the flash becomes a lamp that stays on while recording
        if (recording != null) camera?.cameraControl?.enableTorch(flashMode == ImageCapture.FLASH_MODE_ON)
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

    private fun updateShutterLook() {
        binding.captureButton.setBackgroundResource(
            when {
                recording != null -> R.drawable.shutter_video_recording
                cameraMode == MODE_VIDEO -> R.drawable.shutter_video_normal
                else -> R.drawable.shutter_button
            }
        )
        binding.captureButton.contentDescription = getString(
            when {
                recording != null -> R.string.stop_video
                cameraMode == MODE_VIDEO -> R.string.start_video
                else -> R.string.take_photo
            }
        )
    }

    // --- Taking a photo / video ---

    private fun takePhoto() {
        // Pressing again during the countdown cancels it
        if (countdownJob?.isActive == true) {
            countdownJob?.cancel()
            Toast.makeText(this, R.string.timer_cancelled, Toast.LENGTH_SHORT).show()
            return
        }
        // Pressing during a video stops it
        if (recording != null) {
            recording?.stop()
            return
        }
        if (busy) return
        if (cameraMode == MODE_VIDEO && videoCapture == null) return
        if (cameraMode != MODE_VIDEO && imageCapture == null) return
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
        if (busy) return
        if (cameraMode == MODE_VIDEO) {
            startRecording()
            return
        }
        val imageCapture = imageCapture ?: return
        sounds.play(MediaActionSound.SHUTTER_CLICK)
        when (cameraMode) {
            MODE_NIGHT_FUSION -> lifecycleScope.launch { takeNightPhoto(imageCapture) }
            MODE_PORTRAIT_ML -> lifecycleScope.launch { takePortraitPhoto(imageCapture) }
            else -> takeNormalPhoto(imageCapture)
        }
    }

    private fun newFileName(prefix: String, ext: String): String =
        prefix + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis()) + ext

    private fun takeNormalPhoto(imageCapture: ImageCapture) {
        val now = System.currentTimeMillis()
        val target = PhotoStorage.newImage(this, newFileName("IMG_", ".jpg"), "image/jpeg", now)
        if (target == null) {
            Toast.makeText(this, "Dossier inaccessible. Choisis un autre dossier.", Toast.LENGTH_LONG).show()
            updateUi()
            return
        }
        val folderName = PhotoStorage.displayName(this)

        binding.captureButton.isEnabled = false
        imageCapture.takePicture(
            ImageCapture.OutputFileOptions.Builder(target.stream)
                .setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal = mirrorNow })
                .build(),
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    binding.captureButton.isEnabled = true
                    try {
                        target.commit()
                        onCaptured(target.uri, "image/jpeg")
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

    /** A photo or video was saved: show it in the thumbnail. */
    private fun onCaptured(uri: Uri, mime: String) {
        PhotoStorage.setLastCaptured(this, uri, mime)
        updateLastCaptured()
    }

    // --- Video ---

    private fun askAudioPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private class VideoTarget(val options: OutputOptions, val uri: Uri?, val pfd: ParcelFileDescriptor?, val file: File?)

    /** Where the video is written, depending on the kind of folder. */
    private fun newVideoTarget(): VideoTarget? {
        val folder = PhotoStorage.current(this)
        val name = newFileName("VID_", ".mp4")
        val tree = folder.treeUri
        return try {
            when {
                tree != null -> {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                        Toast.makeText(this, R.string.video_tree_unsupported, Toast.LENGTH_LONG).show()
                        return null
                    }
                    val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                    val doc = DocumentsContract.createDocument(contentResolver, parent, "video/mp4", name) ?: return null
                    val pfd = contentResolver.openFileDescriptor(doc, "w") ?: return null
                    VideoTarget(FileDescriptorOutputOptions.Builder(pfd).build(), doc, pfd, null)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, name)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(MediaStore.Video.Media.RELATIVE_PATH, folder.relativePath)
                    }
                    val options = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                        .setContentValues(values)
                        .build()
                    VideoTarget(options, null, null, null)
                }
                else -> {
                    val file = PhotoStorage.newLegacyFile(folder, name) ?: return null
                    VideoTarget(FileOutputOptions.Builder(file).build(), Uri.fromFile(file), null, file)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cannot create the video file", e)
            null
        }
    }

    @SuppressLint("MissingPermission") // checked just before
    private fun startRecording() {
        val capture = videoCapture ?: return
        val target = newVideoTarget()
        if (target == null) {
            Toast.makeText(this, "Dossier inaccessible. Choisis un autre dossier.", Toast.LENGTH_LONG).show()
            return
        }
        val pending = when (val options = target.options) {
            is MediaStoreOutputOptions -> capture.output.prepareRecording(this, options)
            is FileDescriptorOutputOptions ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) capture.output.prepareRecording(this, options) else return
            is FileOutputOptions -> capture.output.prepareRecording(this, options)
            else -> return
        }
        val withSound = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (withSound) pending.withAudioEnabled()

        sounds.play(MediaActionSound.START_VIDEO_RECORDING)
        if (flashMode == ImageCapture.FLASH_MODE_ON) camera?.cameraControl?.enableTorch(true)
        recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Status -> {
                    val seconds = event.recordingStats.recordedDurationNanos / 1_000_000_000
                    binding.recordingLabel.text = String.format(Locale.US, "● %02d:%02d", seconds / 60, seconds % 60)
                }
                is VideoRecordEvent.Finalize -> onRecordingFinished(event, target)
            }
        }
        binding.recordingLabel.text = "● 00:00"
        binding.recordingLabel.visibility = View.VISIBLE
        updateShutterLook()
    }

    private fun onRecordingFinished(event: VideoRecordEvent.Finalize, target: VideoTarget) {
        recording = null
        runCatching { target.pfd?.close() }
        camera?.cameraControl?.enableTorch(false)
        sounds.play(MediaActionSound.STOP_VIDEO_RECORDING)
        binding.recordingLabel.visibility = View.GONE
        updateShutterLook()

        val failed = event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE
        if (failed) {
            Log.e(TAG, "Video failed: ${event.error}", event.cause)
            Toast.makeText(this, getString(R.string.video_error, event.cause?.message ?: event.error.toString()), Toast.LENGTH_LONG).show()
            return
        }
        target.file?.let { MediaScannerConnection.scanFile(this, arrayOf(it.absolutePath), arrayOf("video/mp4"), null) }
        val uri = target.uri ?: event.outputResults.outputUri
        if (uri != Uri.EMPTY) onCaptured(uri, "video/mp4")
        Toast.makeText(this, getString(R.string.video_saved, PhotoStorage.displayName(this)), Toast.LENGTH_SHORT).show()
    }

    // --- App modes: night (several photos merged) and portrait (ML Kit) ---

    private fun setBusy(text: String?) {
        busy = text != null
        binding.captureButton.isEnabled = !busy
        binding.busyLabel.text = text
        binding.busyLabel.visibility = if (busy) View.VISIBLE else View.GONE
    }

    /** A photo taken in memory: the picture, how much it must be turned, and its information (EXIF). */
    private class Frame(val bitmap: Bitmap, val rotation: Int, val exif: Map<String, String>)

    private suspend fun captureFrame(capture: ImageCapture, readExif: Boolean): Frame =
        suspendCancellableCoroutine { cont ->
            capture.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val exif = if (readExif && image.planes.size == 1) {
                            val buffer = image.planes[0].buffer
                            val bytes = ByteArray(buffer.remaining())
                            buffer.duplicate().get(bytes)
                            PhotoExif.read(bytes)
                        } else {
                            emptyMap()
                        }
                        var bitmap = image.toBitmap()
                        // Keep only the part matching the chosen format (4:3, 16:9, 1:1)
                        val crop = image.cropRect
                        if (bitmap.width == image.width && bitmap.height == image.height &&
                            (crop.width() < bitmap.width || crop.height() < bitmap.height) && !crop.isEmpty
                        ) {
                            val cropped = Bitmap.createBitmap(bitmap, crop.left, crop.top, crop.width(), crop.height())
                            if (cropped !== bitmap) bitmap.recycle()
                            bitmap = cropped
                        }
                        val rotation = image.imageInfo.rotationDegrees
                        image.close()
                        cont.resume(Frame(bitmap, rotation, exif))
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

    /** Selfie in mirror mode: flip left / right, like the preview. */
    private fun mirrored(bitmap: Bitmap): Bitmap {
        if (!mirrorNow) return bitmap
        val out = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postScale(-1f, 1f) }, true)
        if (out !== bitmap) bitmap.recycle()
        return out
    }

    /** Saves a processed photo, with the information (EXIF) of the original shot. */
    private suspend fun saveBitmap(bitmap: Bitmap, exif: Map<String, String>): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val target = PhotoStorage.newImage(this@MainActivity, newFileName("IMG_", ".jpg"), "image/jpeg", now)
            ?: return@withContext false
        val temp = File.createTempFile("photo", ".jpg", cacheDir)
        try {
            val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
            temp.writeBytes(bytes)
            PhotoExif.write(temp, exif, bitmap.width, bitmap.height)
            temp.inputStream().use { it.copyTo(target.stream) }
            target.commit()
            withContext(Dispatchers.Main) { onCaptured(target.uri, "image/jpeg") }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Cannot save the photo", e)
            target.abort()
            false
        } finally {
            temp.delete()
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
            val first = captureFrame(capture, readExif = true)
            val fusion = withContext(Dispatchers.Default) { NightFusion(first.bitmap).also { first.bitmap.recycle() } }
            for (i in 2..frames) {
                setBusy(getString(R.string.night_hold_still, i, frames))
                val frame = captureFrame(capture, readExif = false)
                withContext(Dispatchers.Default) {
                    fusion.addFrame(frame.bitmap)
                    frame.bitmap.recycle()
                }
            }
            if (cam != null && exposure?.isExposureCompensationSupported == true) cam.cameraControl.setExposureCompensationIndex(0)
            setBusy(getString(R.string.processing))
            val result = withContext(Dispatchers.Default) { mirrored(rotated(fusion.result(), first.rotation)) }
            val ok = saveBitmap(result, first.exif)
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
            val frame = captureFrame(capture, readExif = true)
            val photo = withContext(Dispatchers.Default) {
                val r = mirrored(rotated(frame.bitmap, frame.rotation))
                if (r.isMutable) r else r.copy(Bitmap.Config.ARGB_8888, true).also { r.recycle() }
            }
            val strength = blurStrength
            val blurred = withContext(Dispatchers.Default) { PortraitBlur.apply(photo, strength) }
            val ok = saveBitmap(blurred ?: photo, frame.exif)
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

    // --- Zoom shortcuts: 0.5× / 1× / 2× ---

    private fun setUpZoomBar() {
        val bar = binding.zoomBar
        bar.removeAllViews()
        val info = camera?.cameraInfo ?: return
        val state = info.zoomState.value
        val min = state?.minZoomRatio ?: 1f
        val max = state?.maxZoomRatio ?: 1f
        val stops = buildList {
            if (min < 0.95f) add(min)
            add(1f)
            if (max >= 2f) add(2f)
            if (max >= 5f) add(5f)
        }
        if (stops.size < 2 || cameraMode == MODE_NIGHT_FUSION) {
            bar.visibility = View.GONE
            return
        }
        bar.visibility = View.VISIBLE
        val size = (38 * resources.displayMetrics.density).toInt()
        val chips = stops.map { ratio ->
            TextView(this).apply {
                text = formatZoom(ratio)
                gravity = Gravity.CENTER
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setOnClickListener {
                    zoomRatio = ratio
                    camera?.cameraControl?.setZoomRatio(ratio)
                }
            }.also { bar.addView(it, android.widget.LinearLayout.LayoutParams(size, size)) }
        }
        // Highlights the shortcut closest to the current zoom
        info.zoomState.observe(this) { z ->
            val nearest = stops.indices.minByOrNull { kotlin.math.abs(stops[it] - z.zoomRatio) } ?: 0
            chips.forEachIndexed { i, chip ->
                val on = i == nearest
                chip.setTextColor(if (on) 0xFFFFC107.toInt() else 0xFFFFFFFF.toInt())
                chip.setBackgroundResource(if (on) R.drawable.zoom_chip_selected else 0)
                if (on) chip.text = if (kotlin.math.abs(z.zoomRatio - stops[i]) < 0.05f) formatZoom(stops[i]) else formatZoom(z.zoomRatio)
                else chip.text = formatZoom(stops[i])
            }
        }
    }

    private fun formatZoom(ratio: Float): String {
        val rounded = (ratio * 10).roundToInt() / 10f
        return if (rounded == rounded.toInt().toFloat()) "${rounded.toInt()}×" else String.format(Locale.FRANCE, "%.1f×", rounded)
    }

    // --- Brightness after a tap to focus ---

    private val hideExposure = Runnable { binding.exposureBar.visibility = View.GONE }

    private fun setUpExposure() {
        binding.exposureSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                val state = camera?.cameraInfo?.exposureState ?: return
                val index = state.exposureCompensationRange.lower + progress
                if (fromUser) camera?.cameraControl?.setExposureCompensationIndex(index)
                showExposureValue(index * state.exposureCompensationStep.toFloat())
                keepExposureVisible()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = keepExposureVisible()
            override fun onStopTrackingTouch(seekBar: SeekBar) = keepExposureVisible()
        })
    }

    private fun showExposure() {
        val state = camera?.cameraInfo?.exposureState ?: return
        if (!state.isExposureCompensationSupported || busy || cameraMode == MODE_NIGHT_FUSION) return
        val range = state.exposureCompensationRange
        binding.exposureSeek.max = range.upper - range.lower
        binding.exposureSeek.progress = state.exposureCompensationIndex - range.lower
        showExposureValue(state.exposureCompensationIndex * state.exposureCompensationStep.toFloat())
        binding.exposureBar.visibility = View.VISIBLE
        keepExposureVisible()
    }

    private fun showExposureValue(ev: Float) {
        binding.exposureValue.text = String.format(Locale.FRANCE, "%+.1f", ev)
    }

    private fun keepExposureVisible() {
        binding.exposureBar.removeCallbacks(hideExposure)
        binding.exposureBar.postDelayed(hideExposure, 5000)
    }

    // --- Burst: hold the shutter button ---

    private var burstActive = false

    @SuppressLint("ClickableViewAccessibility")
    private fun setUpBurst() {
        binding.captureButton.setOnLongClickListener {
            if (cameraMode == ExtensionMode.NONE && !locked && timerSeconds == 0 && imageCapture != null) {
                startBurst()
                true
            } else {
                false
            }
        }
        binding.captureButton.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                burstActive = false
            }
            false // the button still handles clicks and long clicks
        }
    }

    private fun startBurst() {
        val capture = imageCapture ?: return
        burstActive = true
        busy = true
        lifecycleScope.launch {
            var count = 0
            binding.burstLabel.visibility = View.VISIBLE
            try {
                while (burstActive && count < MAX_BURST) {
                    val target = PhotoStorage.newImage(
                        this@MainActivity, newFileName("IMG_", "_RAFALE_${count + 1}.jpg"), "image/jpeg", System.currentTimeMillis(),
                    ) ?: break
                    sounds.play(MediaActionSound.SHUTTER_CLICK)
                    val ok = suspendCancellableCoroutine { cont ->
                        capture.takePicture(
                            ImageCapture.OutputFileOptions.Builder(target.stream)
                                .setMetadata(ImageCapture.Metadata().apply { isReversedHorizontal = mirrorNow })
                                .build(),
                            ContextCompat.getMainExecutor(this@MainActivity),
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                    val saved = runCatching { target.commit() }.isSuccess
                                    if (!saved) target.abort()
                                    cont.resume(saved)
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    target.abort()
                                    cont.resume(false)
                                }
                            },
                        )
                    }
                    if (!ok) break
                    count++
                    binding.burstLabel.text = getString(R.string.burst_count, count)
                    onCaptured(target.uri, "image/jpeg")
                }
            } finally {
                burstActive = false
                busy = false
                binding.burstLabel.visibility = View.GONE
            }
            if (count > 0) {
                Toast.makeText(
                    this@MainActivity,
                    resources.getQuantityString(R.plurals.burst_done, count, count, PhotoStorage.displayName(this@MainActivity)),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    // --- QR codes ---

    private var qrUnsupported = false
    private var lastQr: Barcode? = null
    private val hideQrRunnable = Runnable { hideQr() }
    private val barcodeScanner by lazy { BarcodeScanning.getClient() }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun newQrAnalysis(): ImageAnalysis {
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        var lastRun = 0L
        analysis.setAnalyzer(cameraExecutor) { proxy ->
            val media = proxy.image
            val now = System.currentTimeMillis()
            if (media == null || now - lastRun < 400) {
                proxy.close()
                return@setAnalyzer
            }
            lastRun = now
            barcodeScanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                .addOnSuccessListener(ContextCompat.getMainExecutor(this)) { codes ->
                    codes.firstOrNull { !it.rawValue.isNullOrBlank() }?.let { showQr(it) }
                }
                .addOnCompleteListener { proxy.close() }
        }
        return analysis
    }

    private fun showQr(code: Barcode) {
        if (locked) return
        val chip = binding.qrChip
        chip.removeCallbacks(hideQrRunnable)
        chip.postDelayed(hideQrRunnable, 4000)
        if (lastQr?.rawValue == code.rawValue && chip.visibility == View.VISIBLE) return
        lastQr = code
        val value = code.rawValue ?: return
        chip.text = when (code.valueType) {
            Barcode.TYPE_URL -> getString(R.string.qr_open, code.url?.url ?: value)
            Barcode.TYPE_WIFI -> getString(R.string.qr_wifi, code.wifi?.ssid ?: "", code.wifi?.password ?: "")
            Barcode.TYPE_PHONE -> getString(R.string.qr_call, code.phone?.number ?: value)
            Barcode.TYPE_EMAIL -> getString(R.string.qr_email, code.email?.address ?: value)
            else -> getString(R.string.qr_copy, value)
        }
        chip.visibility = View.VISIBLE
        chip.setOnClickListener { useQr(code) }
    }

    private fun hideQr() {
        binding.qrChip.visibility = View.GONE
        lastQr = null
    }

    private fun useQr(code: Barcode) {
        val value = code.rawValue ?: return
        val intent = when (code.valueType) {
            Barcode.TYPE_URL -> Intent(Intent.ACTION_VIEW, Uri.parse(code.url?.url ?: value))
            Barcode.TYPE_PHONE -> Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + (code.phone?.number ?: "")))
            Barcode.TYPE_EMAIL -> Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + (code.email?.address ?: "")))
            else -> null
        }
        val opened = intent != null && runCatching { startActivity(intent) }.isSuccess
        if (!opened) {
            // Text, Wi-Fi password…: copy it
            val copy = if (code.valueType == Barcode.TYPE_WIFI) code.wifi?.password ?: value else value
            val clipboard = getSystemService(android.content.ClipboardManager::class.java)
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("QR", copy))
            Toast.makeText(this, R.string.qr_copied, Toast.LENGTH_SHORT).show()
        }
        hideQr()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { barcodeScanner.close() }
        cameraExecutor.shutdown()
        sounds.release()
        beeper?.release()
    }
}
