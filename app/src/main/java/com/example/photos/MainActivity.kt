package com.example.photos

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.example.photos.databinding.ActivityMainBinding
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Locale

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "Photos"

        /**
         * Dossier par défaut (dans "Pictures") tant qu'aucun dossier n'a été choisi
         * avec le bouton "Choisir le dossier".
         * Résultat sur le téléphone : /storage/emulated/0/Pictures/MesPhotos
         */
        const val FOLDER_NAME = "MesPhotos"

        private const val PREFS = "settings"
        private const val KEY_FOLDER_URI = "folder_uri"
    }

    private lateinit var binding: ActivityMainBinding
    private var imageCapture: ImageCapture? = null

    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /** Dossier choisi par l'utilisateur (null = dossier par défaut). */
    private var chosenFolder: Uri?
        get() = prefs.getString(KEY_FOLDER_URI, null)?.let(Uri::parse)
        set(value) = prefs.edit { putString(KEY_FOLDER_URI, value?.toString()) }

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

    /** Sélecteur de dossier Android. */
    private val folderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult // annulé : on garde le choix actuel
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            try {
                // Garde l'accès au dossier même après redémarrage de l'appli / du téléphone
                contentResolver.takePersistableUriPermission(uri, flags)
            } catch (e: SecurityException) {
                Log.e(TAG, "Impossible de garder l'accès au dossier", e)
                Toast.makeText(this, "Ce dossier ne peut pas être utilisé", Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            // Libère l'accès à l'ancien dossier
            chosenFolder?.takeIf { it != uri }?.let { old ->
                try {
                    contentResolver.releasePersistableUriPermission(old, flags)
                } catch (_: SecurityException) {
                }
            }
            chosenFolder = uri
            updateFolderLabel()
            Toast.makeText(this, "Dossier : ${folderDisplayName()}", Toast.LENGTH_SHORT).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        checkFolderStillAccessible()
        updateFolderLabel()
        binding.captureButton.setOnClickListener { takePhoto() }
        binding.chooseFolderButton.setOnClickListener { folderPicker.launch(chosenFolder) }

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            permissionLauncher.launch(requiredPermissions)
        }
    }

    private fun allPermissionsGranted() = requiredPermissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    /** Si l'accès au dossier choisi a été perdu, on revient au dossier par défaut. */
    private fun checkFolderStillAccessible() {
        val uri = chosenFolder ?: return
        val stillGranted = contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isWritePermission
        }
        if (!stillGranted) chosenFolder = null
    }

    private fun folderDisplayName(): String {
        val uri = chosenFolder ?: return "Pictures/$FOLDER_NAME"
        // Exemple d'identifiant : "primary:DCIM/Vacances" -> "DCIM/Vacances"
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val path = docId.substringAfter(':', docId)
        val volume = docId.substringBefore(':', "")
        return when {
            volume == "primary" || volume.isEmpty() -> path.ifEmpty { "Stockage interne" }
            else -> "Carte SD/$path"
        }
    }

    private fun updateFolderLabel() {
        binding.folderLabel.text = "Dossier : ${folderDisplayName()}"
    }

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
                Log.e(TAG, "Impossible de démarrer la caméra", e)
                Toast.makeText(this, "Erreur caméra : ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val imageCapture = imageCapture ?: return
        val name = "IMG_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            .format(System.currentTimeMillis())

        val outputOptions: ImageCapture.OutputFileOptions
        var legacyFile: File? = null
        var stream: OutputStream? = null
        var createdDoc: Uri? = null
        val folder = chosenFolder

        if (folder != null) {
            // Dossier choisi par l'utilisateur
            try {
                val parent = DocumentsContract.buildDocumentUriUsingTree(
                    folder, DocumentsContract.getTreeDocumentId(folder)
                )
                createdDoc = DocumentsContract.createDocument(contentResolver, parent, "image/jpeg", "$name.jpg")
                stream = createdDoc?.let { contentResolver.openOutputStream(it) }
            } catch (e: Exception) {
                Log.e(TAG, "Impossible d'écrire dans le dossier choisi", e)
            }
            if (stream == null) {
                createdDoc?.let { runCatching { DocumentsContract.deleteDocument(contentResolver, it) } }
                Toast.makeText(
                    this, "Dossier inaccessible. Choisis un autre dossier.", Toast.LENGTH_LONG
                ).show()
                return
            }
            outputOptions = ImageCapture.OutputFileOptions.Builder(stream).build()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+ : MediaStore, enregistré dans Pictures/MesPhotos
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$FOLDER_NAME")
            }
            outputOptions = ImageCapture.OutputFileOptions.Builder(
                contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
            ).build()
        } else {
            // Android 9 et inférieur : écriture directe dans le fichier
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                FOLDER_NAME
            )
            if (!dir.exists()) dir.mkdirs()
            legacyFile = File(dir, "$name.jpg")
            outputOptions = ImageCapture.OutputFileOptions.Builder(legacyFile).build()
        }

        val folderName = folderDisplayName()
        binding.captureButton.isEnabled = false
        imageCapture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    runCatching { stream?.close() }
                    binding.captureButton.isEnabled = true
                    legacyFile?.let {
                        // Rend la photo visible dans la galerie
                        MediaScannerConnection.scanFile(
                            this@MainActivity, arrayOf(it.absolutePath), arrayOf("image/jpeg"), null
                        )
                    }
                    Toast.makeText(
                        this@MainActivity, "Photo enregistrée dans $folderName", Toast.LENGTH_SHORT
                    ).show()
                }

                override fun onError(exc: ImageCaptureException) {
                    runCatching { stream?.close() }
                    // Supprime le fichier vide créé dans le dossier choisi
                    createdDoc?.let { runCatching { DocumentsContract.deleteDocument(contentResolver, it) } }
                    binding.captureButton.isEnabled = true
                    Log.e(TAG, "Échec de la prise de photo", exc)
                    Toast.makeText(
                        this@MainActivity, "Erreur : ${exc.message}", Toast.LENGTH_LONG
                    ).show()
                }
            }
        )
    }
}
