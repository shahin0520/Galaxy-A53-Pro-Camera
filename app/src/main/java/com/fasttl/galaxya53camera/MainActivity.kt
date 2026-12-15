package com.fasttl.galaxya53camera

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MeteringPointFactory
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var executor: ExecutorService
    private lateinit var zoomLabel: TextView
    private lateinit var statusLabel: TextView
    private lateinit var zoomSeek: SeekBar
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var front = false
    private var maxZoom = 1f
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var exposureMin = 0
    private var exposureMax = 0

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        executor = Executors.newSingleThreadExecutor()
        buildUi()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun label(value: String, size: Float = 14f): TextView = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
    }

    private fun button(value: String, action: () -> Unit): Button = Button(this).apply {
        text = value
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundColor(0xFF242424.toInt())
        setOnClickListener { action() }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        header.addView(label("SAMSUNG CAMERA", 17f), LinearLayout.LayoutParams(0, dp(44), 1f))
        header.addView(button("⚙") { showSettingsInfo() }, LinearLayout.LayoutParams(dp(52), dp(44)))
        root.addView(header)

        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            setOnTouchListener { view, event ->
                if (event.action == MotionEvent.ACTION_UP) {
                    focusAt(event.x, event.y)
                    view.performClick()
                }
                true
            }
        }
        root.addView(previewView, LinearLayout.LayoutParams(-1, 0, 1f))
        statusLabel = label("PHOTO  •  1x", 12f).apply { setTextColor(0xFFBDBDBD.toInt()) }
        root.addView(statusLabel, LinearLayout.LayoutParams(-1, dp(28)))

        val zoomRow = LinearLayout(this).apply { gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL }
        listOf(1f, 2f, 3f, 5f).forEach { factor ->
            zoomRow.addView(button("${factor.toInt()}x") { setZoom(factor) }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(3), dp(5), dp(3), dp(2)) })
        }
        root.addView(zoomRow)
        zoomLabel = label("1.0x  •  DIGITAL ZOOM", 12f)
        root.addView(zoomLabel, LinearLayout.LayoutParams(-1, dp(26)))
        zoomSeek = SeekBar(this).apply {
            max = 400
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) setZoom(1f + progress / 100f)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        root.addView(zoomSeek, LinearLayout.LayoutParams(-1, dp(34)))

        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL }
        controls.addView(button("Flash off") { cycleFlash() }, LinearLayout.LayoutParams(0, dp(58), 1f))
        controls.addView(button("●") { takePhoto() }.apply { textSize = 27f }, LinearLayout.LayoutParams(0, dp(64), 1.2f))
        controls.addView(button("Flip") { front = !front; startCamera() }, LinearLayout.LayoutParams(0, dp(58), 1f))
        root.addView(controls)

        val footer = LinearLayout(this).apply { gravity = Gravity.CENTER; orientation = LinearLayout.HORIZONTAL }
        footer.addView(button("Gallery") { openGallery() }, LinearLayout.LayoutParams(0, dp(42), 1f))
        footer.addView(button("Exposure") { showExposureControl() }, LinearLayout.LayoutParams(0, dp(42), 1f))
        root.addView(footer)
        root.addView(label("Tap preview to focus  •  Zoom is digital", 10f), LinearLayout.LayoutParams(-1, dp(22)))
        setContentView(root)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            try {
                provider.unbindAll()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(100)
                    .setFlashMode(flashMode)
                    .build()
                camera = provider.bindToLifecycle(this, selector, preview, imageCapture)
                maxZoom = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f
                exposureMin = camera?.cameraInfo?.exposureState?.exposureCompensationRange?.lower ?: 0
                exposureMax = camera?.cameraInfo?.exposureState?.exposureCompensationRange?.upper ?: 0
                statusLabel.text = if (front) "PHOTO  •  FRONT CAMERA" else "PHOTO  •  REAR CAMERA"
                setZoom(1f)
            } catch (e: Exception) {
                Toast.makeText(this, "Camera could not start: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun setZoom(requested: Float) {
        val actual = requested.coerceIn(1f, maxZoom.coerceAtLeast(1f))
        camera?.cameraControl?.setZoomRatio(actual)
        zoomLabel.text = String.format(Locale.US, "%.1fx  •  DIGITAL ZOOM", actual)
        zoomSeek.progress = ((actual - 1f) * 100).toInt().coerceIn(0, zoomSeek.max)
    }

    private fun cycleFlash() {
        flashMode = when (flashMode) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
            ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
            else -> ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = flashMode
        Toast.makeText(this, when (flashMode) {
            ImageCapture.FLASH_MODE_ON -> "Flash on"
            ImageCapture.FLASH_MODE_AUTO -> "Flash auto"
            else -> "Flash off"
        }, Toast.LENGTH_SHORT).show()
    }

    private fun focusAt(x: Float, y: Float) {
        val factory: MeteringPointFactory = previewView.meteringPointFactory
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        camera?.cameraControl?.startFocusAndMetering(action)
    }

    private fun showExposureControl() {
        if (exposureMin == exposureMax) {
            Toast.makeText(this, "Exposure compensation is not supported by this camera.", Toast.LENGTH_SHORT).show()
            return
        }
        val bar = SeekBar(this).apply {
            max = exposureMax - exposureMin
            progress = -exposureMin
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) camera?.cameraControl?.setExposureCompensationIndex(progress + exposureMin)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        android.app.AlertDialog.Builder(this).setTitle("Exposure compensation")
            .setView(bar).setPositiveButton("Done", null).show()
    }

    private fun showSettingsInfo() {
        android.app.AlertDialog.Builder(this).setTitle("Camera settings")
            .setMessage("Photo capture: maximum-quality mode, JPEG quality 100\\nZoom: camera-reported digital zoom range\\nFocus: tap anywhere on preview\\nFlash: Off / On / Auto\\nExposure: camera-supported range\\nPortrait/Night/AI: not advertised unless supported and validated by this device.")
            .setPositiveButton("OK", null).show()
    }

    private fun takePhoto() {
        val capture = imageCapture ?: run {
            Toast.makeText(this, "Camera is not ready", Toast.LENGTH_SHORT).show()
            return
        }
        val name = "SamsungCamera_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Samsung Camera")
        }
        val output = ImageCapture.OutputFileOptions.Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values).build()
        capture.takePicture(output, executor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                runOnUiThread { Toast.makeText(this@MainActivity, "Saved: Pictures/Samsung Camera", Toast.LENGTH_SHORT).show() }
            }
            override fun onError(exception: ImageCaptureException) {
                runOnUiThread { Toast.makeText(this@MainActivity, "Save failed: ${exception.message}", Toast.LENGTH_LONG).show() }
            }
        })
    }

    private fun openGallery() {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try { startActivity(intent) } catch (_: Exception) { Toast.makeText(this, "No gallery app found", Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::executor.isInitialized) executor.shutdown()
    }
}
