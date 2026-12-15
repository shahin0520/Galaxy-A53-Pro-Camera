package com.fasttl.galaxya53camera

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Camera2 capture pipeline. Uses only modes reported by the active camera;
 * it deliberately does not pretend that unsupported HDR/RAW/telephoto features exist.
 */
class MainActivity : Activity() {
    private lateinit var preview: TextureView
    private lateinit var status: TextView
    private lateinit var zoomText: TextView
    private lateinit var cameraManager: CameraManager
    private lateinit var cameraThread: HandlerThread
    private lateinit var cameraHandler: Handler
    private val cameraLock = Semaphore(1)
    private var cameraDevice: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var characteristics: CameraCharacteristics? = null
    private var cameraId: String? = null
    private var jpegSize = Size(1920, 1080)
    private var previewSize = Size(1280, 720)
    private var maxZoom = 1f
    private var zoom = 1f
    private var flash = false
    private var front = false
    private var exposureIndex = 0
    private var exposureRange = Range(0, 0)
    private var isCapturing = false
    private var cameraOpening = false
    private var previewSurface: Surface? = null

    private val permissionLauncher = registerForActivityResultCompat()

    private fun registerForActivityResultCompat(): (Boolean) -> Unit = { granted ->
        if (granted) {
            if (preview.isAvailable) openCamera() else preview.surfaceTextureListener = surfaceListener
        } else Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        buildUi()
        cameraThread = HandlerThread("A53-Camera2").also { it.start() }
        cameraHandler = Handler(cameraThread.looper)
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            if (preview.isAvailable) openCamera() else preview.surfaceTextureListener = surfaceListener
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1001)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun makeText(s: String, size: Float = 14f) = TextView(this).apply {
        text = s; textSize = size; setTextColor(Color.WHITE); gravity = Gravity.CENTER
    }
    private fun makeButton(s: String, action: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; setTextColor(Color.WHITE); setBackgroundColor(0xFF242424.toInt())
        setOnClickListener { action() }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK)
            setPadding(dp(10), dp(6), dp(10), dp(10))
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(makeText("SAMSUNG CAMERA  •  PRO", 16f), LinearLayout.LayoutParams(0, dp(42), 1f))
        header.addView(makeButton("INFO") { showCameraInfo() }, LinearLayout.LayoutParams(dp(76), dp(42)))
        root.addView(header)

        preview = TextureView(this)
        root.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f))
        status = makeText("CAMERA STARTING", 11f).apply { setTextColor(0xFFBDBDBD.toInt()) }
        root.addView(status, LinearLayout.LayoutParams(-1, dp(28)))

        val zoomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        listOf(1f, 2f, 3f, 5f).forEach { z ->
            zoomRow.addView(makeButton("${z.toInt()}x") { setZoom(z) },
                LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        root.addView(zoomRow)
        zoomText = makeText("1.0x  •  CAMERA2 DIGITAL CROP", 11f)
        root.addView(zoomText, LinearLayout.LayoutParams(-1, dp(24)))
        val zoomSeek = SeekBar(this).apply {
            max = 400
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { if (fromUser) setZoom(1f + p / 100f) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        root.addView(zoomSeek, LinearLayout.LayoutParams(-1, dp(32)))
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        controls.addView(makeButton("Flash") { flash = !flash; updateRepeating(); Toast.makeText(this@MainActivity, if (flash) "Flash on" else "Flash off", Toast.LENGTH_SHORT).show() }, LinearLayout.LayoutParams(0, dp(58), 1f))
        controls.addView(makeButton("●") { capturePhoto() }.apply { textSize = 27f }, LinearLayout.LayoutParams(0, dp(64), 1.2f))
        controls.addView(makeButton("Flip") { front = !front; closeCamera(); if (preview.isAvailable) openCamera() }, LinearLayout.LayoutParams(0, dp(58), 1f))
        root.addView(controls)
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottom.addView(makeButton("Exposure") { showExposure() }, LinearLayout.LayoutParams(0, dp(42), 1f))
        bottom.addView(makeButton("Gallery") { openGallery() }, LinearLayout.LayoutParams(0, dp(42), 1f))
        root.addView(bottom)
        root.addView(makeText("Tap screen to focus  •  Optical telephoto not available", 10f), LinearLayout.LayoutParams(-1, dp(22)))
        setContentView(root)
        preview.setOnTouchListener { _, event ->
            if (event.action == android.view.MotionEvent.ACTION_UP) focusAt(event.x, event.y)
            true
        }
    }

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) { openCamera() }
        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) permissionLauncher(grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED)
    }

    private fun chooseCamera(): Boolean {
        try {
            val wanted = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            val id = cameraManager.cameraIdList.firstOrNull { cameraManager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == wanted }
                ?: return false
            cameraId = id
            characteristics = cameraManager.getCameraCharacteristics(id)
            val c = characteristics ?: return false
            maxZoom = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
            exposureRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
            exposureIndex = 0
            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return false
            val sizes = map.getOutputSizes(android.graphics.ImageFormat.JPEG)
            jpegSize = sizes?.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: Size(1920, 1080)
            val previews = map.getOutputSizes(SurfaceTexture::class.java)
            previewSize = previews?.minByOrNull { size ->
                abs(size.width.toFloat() / size.height - 16f / 9f) * 10000 + abs(size.width - 1920)
            } ?: Size(1280, 720)
            return true
        } catch (e: Exception) {
            runOnUiThread { Toast.makeText(this, "Camera info error: ${e.message}", Toast.LENGTH_LONG).show() }
            return false
        }
    }

    private fun openCamera() {
        if (isFinishing || !preview.isAvailable || cameraDevice != null || cameraOpening) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        if (!chooseCamera()) { status.text = "CAMERA NOT AVAILABLE"; return }
        try {
            if (!cameraLock.tryAcquire(2500, TimeUnit.MILLISECONDS)) return
            cameraOpening = true
            cameraManager.openCamera(cameraId!!, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraOpening = false
                    cameraLock.release()
                    cameraDevice = camera
                    createSession()
                }
                override fun onDisconnected(camera: CameraDevice) { cameraOpening = false; cameraLock.release(); camera.close(); cameraDevice = null }
                override fun onError(camera: CameraDevice, error: Int) {
                    cameraOpening = false
                    cameraLock.release(); camera.close(); cameraDevice = null
                    runOnUiThread { status.text = "CAMERA ERROR: $error" }
                }
            }, cameraHandler)
        } catch (e: Exception) {
            cameraOpening = false
            if (cameraLock.availablePermits() == 0) cameraLock.release()
            status.text = "OPEN FAILED: ${e.message}"
        }
    }

    private fun createSession() {
        val device = cameraDevice ?: return
        val texture = preview.surfaceTexture ?: return
        try {
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            previewSurface?.release()
            previewSurface = Surface(texture)
            imageReader?.close()
            imageReader = ImageReader.newInstance(jpegSize.width, jpegSize.height, android.graphics.ImageFormat.JPEG, 2).also { reader ->
                reader.setOnImageAvailableListener({ source ->
                    var image: Image? = null
                    try {
                        image = source.acquireNextImage()
                        val bytes = image.planes[0].buffer.let { buffer -> ByteArray(buffer.remaining()).also(buffer::get) }
                        saveJpeg(bytes)
                    } catch (e: Exception) {
                        runOnUiThread { Toast.makeText(this, "Image processing failed: ${e.message}", Toast.LENGTH_LONG).show() }
                    } finally { image?.close(); isCapturing = false }
                }, cameraHandler)
            }
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(previewSurface!!)
            applyQualityControls(builder, still = false)
            previewRequestBuilder = builder
            device.createCaptureSession(listOf(previewSurface!!, imageReader!!.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    session = s
                    updateRepeating()
                    runOnUiThread {
                        status.text = "CAMERA2 READY  •  ${jpegSize.width}×${jpegSize.height} JPEG"
                        setZoom(1f)
                    }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { runOnUiThread { status.text = "SESSION CONFIGURATION FAILED" } }
            }, cameraHandler)
        } catch (e: Exception) {
            runOnUiThread { status.text = "SESSION ERROR: ${e.message}" }
        }
    }

    private fun applyQualityControls(builder: CaptureRequest.Builder, still: Boolean) {
        val c = characteristics ?: return
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        builder.set(CaptureRequest.CONTROL_AE_MODE, if (flash) CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH else CaptureRequest.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposureIndex)
        val nr = c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: intArrayOf()
        if (nr.contains(CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)) builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        else if (nr.contains(CaptureRequest.NOISE_REDUCTION_MODE_FAST)) builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
        val edge = c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: intArrayOf()
        if (edge.contains(CaptureRequest.EDGE_MODE_HIGH_QUALITY)) builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
        else if (edge.contains(CaptureRequest.EDGE_MODE_FAST)) builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
        val hot = c.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES) ?: intArrayOf()
        if (hot.contains(CaptureRequest.HOT_PIXEL_MODE_HIGH_QUALITY)) builder.set(CaptureRequest.HOT_PIXEL_MODE, CaptureRequest.HOT_PIXEL_MODE_HIGH_QUALITY)
        val shade = c.get(CameraCharacteristics.SHADING_AVAILABLE_MODES) ?: intArrayOf()
        if (shade.contains(CaptureRequest.SHADING_MODE_HIGH_QUALITY)) builder.set(CaptureRequest.SHADING_MODE, CaptureRequest.SHADING_MODE_HIGH_QUALITY)
        val aberration = c.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES) ?: intArrayOf()
        if (aberration.contains(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)) builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)
        val tone = c.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: intArrayOf()
        if (tone.contains(CaptureRequest.TONEMAP_MODE_HIGH_QUALITY)) builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_HIGH_QUALITY)
        val crop = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        if (crop != null) {
            val ratio = zoom.coerceIn(1f, maxZoom)
            val w = (crop.width() / ratio).toInt()
            val h = (crop.height() / ratio).toInt()
            val left = crop.left + (crop.width() - w) / 2
            val top = crop.top + (crop.height() - h) / 2
            builder.set(CaptureRequest.SCALER_CROP_REGION, android.graphics.Rect(left, top, left + w, top + h))
        }
        if (still) {
            builder.set(CaptureRequest.JPEG_QUALITY, 100.toByte())
            builder.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation())
            builder.set(CaptureRequest.CONTROL_CAPTURE_INTENT, CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE)
        }
    }

    private fun updateRepeating() {
        val s = session ?: return
        val b = previewRequestBuilder ?: return
        try {
            applyQualityControls(b, false)
            s.setRepeatingRequest(b.build(), null, cameraHandler)
        } catch (_: Exception) {}
    }

    private fun setZoom(value: Float) {
        zoom = value.coerceIn(1f, maxZoom.coerceAtLeast(1f))
        zoomText.text = String.format(Locale.US, "%.1fx  •  CAMERA2 CROP  (max %.1fx)", zoom, maxZoom)
        updateRepeating()
    }

    private fun focusAt(x: Float, y: Float) {
        val device = cameraDevice ?: return
        val s = session ?: return
        val targetSurface = previewSurface ?: return
        val c = characteristics ?: return
        val rect = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val crop = previewRequestBuilder?.build()?.get(CaptureRequest.SCALER_CROP_REGION) ?: rect
        val nx = (x / max(1f, preview.width.toFloat())).coerceIn(0f, 1f)
        val ny = (y / max(1f, preview.height.toFloat())).coerceIn(0f, 1f)
        val sensorX = crop.left + (nx * crop.width()).toInt()
        val sensorY = crop.top + (ny * crop.height()).toInt()
        val half = min(100, min(crop.width(), crop.height()) / 8)
        val focusRect = android.graphics.Rect(max(crop.left, sensorX-half), max(crop.top, sensorY-half),
            min(crop.right, sensorX+half), min(crop.bottom, sensorY+half))
        try {
            val b = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(targetSurface)
            applyQualityControls(b, false)
            b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(android.hardware.camera2.params.MeteringRectangle(focusRect, 1000)))
            b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(android.hardware.camera2.params.MeteringRectangle(focusRect, 1000)))
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            s.capture(b.build(), null, cameraHandler)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            s.setRepeatingRequest(b.build(), null, cameraHandler)
        } catch (_: Exception) {}
    }

    private fun capturePhoto() {
        val device = cameraDevice ?: return
        val s = session ?: return
        val reader = imageReader ?: return
        if (isCapturing) return
        isCapturing = true
        try {
            val b = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            b.addTarget(reader.surface)
            applyQualityControls(b, true)
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            b.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
            s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    isCapturing = false
                    runOnUiThread { Toast.makeText(this@MainActivity, "Capture failed: ${failure.reason}", Toast.LENGTH_LONG).show() }
                }
            }, cameraHandler)
            runOnUiThread { Toast.makeText(this, "Capturing full-resolution photo…", Toast.LENGTH_SHORT).show() }
        } catch (e: Exception) {
            isCapturing = false
            Toast.makeText(this, "Capture error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun jpegOrientation(): Int {
        val rotation = windowManager.defaultDisplay.rotation
        val degrees = when (rotation) { Surface.ROTATION_0 -> 0; Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; else -> 270 }
        val sensor = characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val sign = if (front) 1 else -1
        return (sensor + sign * degrees + 360) % 360
    }

    private fun saveJpeg(bytes: ByteArray) {
        val name = "SamsungCamera_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Samsung Camera")
        }
        try {
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore could not create image")
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw IllegalStateException("Could not open image output")
            runOnUiThread { Toast.makeText(this, "Saved to Pictures/Samsung Camera", Toast.LENGTH_SHORT).show() }
        } catch (e: Exception) {
            runOnUiThread { Toast.makeText(this, "Save failed: ${e.message}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun showExposure() {
        if (exposureRange.lower == exposureRange.upper) {
            Toast.makeText(this, "Exposure compensation is unavailable", Toast.LENGTH_SHORT).show(); return
        }
        val seek = SeekBar(this).apply {
            max = exposureRange.upper - exposureRange.lower
            progress = exposureIndex - exposureRange.lower
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) { exposureIndex = p + exposureRange.lower; updateRepeating() }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        AlertDialog.Builder(this).setTitle("Exposure compensation").setView(seek).setPositiveButton("Done", null).show()
    }

    private fun showCameraInfo() {
        val c = characteristics
        val capabilities = c?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.joinToString { cap ->
            when (cap) {
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE -> "Backward-compatible"
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW -> "RAW"
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR -> "Manual sensor"
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE -> "Burst"
                else -> "Capability $cap"
            }
        } ?: "Unknown"
        val modes = c?.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.joinToString() ?: "Not reported"
        AlertDialog.Builder(this).setTitle("Camera2 hardware report")
            .setMessage("JPEG output: ${jpegSize.width}×${jpegSize.height}\nMax digital zoom: ${"%.1f".format(maxZoom)}x\nNoise reduction modes: $modes\nCapabilities: $capabilities\n\nThe app selects high-quality processing modes only when the camera reports support. This is not Samsung's proprietary multi-frame pipeline.")
            .setPositiveButton("OK", null).show()
    }

    private fun openGallery() {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try { startActivity(intent) } catch (_: Exception) { Toast.makeText(this, "No gallery app found", Toast.LENGTH_SHORT).show() }
    }

    private fun closeCamera() {
        try { session?.close(); session = null; cameraDevice?.close(); cameraDevice = null; imageReader?.close(); imageReader = null; previewSurface?.release(); previewSurface = null; cameraOpening = false } catch (_: Exception) {}
    }

    override fun onPause() { closeCamera(); super.onPause() }
    override fun onResume() { super.onResume(); if (::cameraHandler.isInitialized && preview.isAvailable && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera() }
    override fun onDestroy() {
        closeCamera()
        if (::cameraThread.isInitialized) { cameraThread.quitSafely(); try { cameraThread.join() } catch (_: InterruptedException) {} }
        super.onDestroy()
    }
}
