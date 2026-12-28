package io.github.wicolian.pingthrough

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.google.zxing.PlanarYUVLuminanceSource
import kotlin.math.abs
import kotlin.math.max

/**
 * Points the camera at a QR code: the one of the server, or those of an authenticator export. Pictures of the camera
 * stay in memory for the moment of reading. What was read waits in memory for [take].
 */
class ScanActivity : Activity(), TextureView.SurfaceTextureListener {
    private var accounts = false
    private val read = LinkedHashSet<String>()
    private var lastWrong = ""

    private lateinit var view: TextureView
    private var worker: HandlerThread? = null
    private var camera: CameraDevice? = null
    private var reader: ImageReader? = null
    private var size = Size(1280, 960)
    private var asked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        accounts = intent.getBooleanExtra(ACCOUNTS, false)
        // The picture of this screen in the list of recent apps would show the code.
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setEdgeToEdge(R.layout.scan) { left, top, right, bottom, _ ->
            findViewById<View>(R.id.screen).setPadding(left, 0, right, bottom + dp(18))
            findViewById<View>(R.id.back).run { (layoutParams as android.view.ViewGroup.MarginLayoutParams).topMargin = top; requestLayout() }
        }
        view = findViewById(R.id.camera)
        (view.parent as View).clipToOutline = true
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        draw()
    }

    private fun allowed() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun say(title: Int, text: Int, main: Act?) = say(getString(title), getString(text), main)

    private fun say(title: String, text: String, main: Act?) {
        findViewById<TextView>(R.id.title).run { if (this.text.toString() != title) this.text = title }
        findViewById<TextView>(R.id.text).run { if (this.text.toString() != text) this.text = text }
        findViewById<TextView>(R.id.main).run {
            show(main != null)
            this.text = main?.label
            setOnClickListener { main?.run?.invoke() }
        }
    }

    private fun draw() {
        val batches = read.mapNotNull { Authenticator.read(it) }.groupBy { it.batch }.values
        val total = batches.sumOf { it.first().size }
        when {
            !allowed() -> say(R.string.scan_no_camera, R.string.scan_no_camera_text, Act(getString(R.string.scan_allow)) { ask() })
            read.isNotEmpty() -> say(
                getString(R.string.import_part, batches.sumOf { codes -> codes.distinctBy { it.index }.size }, total),
                getString(R.string.scan_next), Act(getString(R.string.scan_send)) { done() },
            )
            accounts -> say(R.string.scan_accounts, R.string.scan_accounts_text, null)
            else -> say(R.string.scan_server, R.string.scan_server_text, null)
        }
    }

    private fun ask() {
        // After two refusals Android does not ask again.
        if (asked && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) return Needs.openAppInfo(this)
        asked = true
        requestPermissions(arrayOf(Manifest.permission.CAMERA), 0)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) = draw()

    override fun onResume() {
        super.onResume()
        draw()
        if (!allowed()) {
            if (!asked) ask()
            return
        }
        worker = HandlerThread("camera").apply { start() }
        view.surfaceTextureListener = this
        if (view.isAvailable) open()
    }

    override fun onPause() {
        view.surfaceTextureListener = null
        camera?.close()
        camera = null
        reader?.close()
        reader = null
        worker?.quitSafely()
        worker = null
        super.onPause()
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = open()
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = fit()
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture) = true
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    private fun broken() = runOnUiThread {
        if (!isDestroyed && worker != null) say(R.string.scan_broken, if (accounts) R.string.scan_accounts_text else R.string.scan_server_text, Act(getString(R.string.try_again)) { recreate() })
    }

    @SuppressLint("MissingPermission") // onResume checks it
    private fun open() {
        val worker = Handler((worker ?: return).looper)
        val manager = getSystemService(CameraManager::class.java)
        try {
            val id = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull() ?: return broken()
            val features = manager.getCameraCharacteristics(id)
            val sizes = features[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            // An export with ten accounts is a dense code, so not too small. Larger than this only takes longer.
            size = sizes.minByOrNull { abs(it.width - 1440) + abs(it.height - 1080) } ?: return broken()
            fit()
            reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener({ look(it) }, worker)
            }
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    runCatching { start(device, features, worker) }.onFailure { broken() }
                }
                override fun onDisconnected(device: CameraDevice) = device.close()
                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    broken()
                }
            }, worker)
        } catch (e: CameraAccessException) {
            broken()
        } catch (e: IllegalArgumentException) {
            broken()
        }
    }

    private fun start(device: CameraDevice, features: CameraCharacteristics, worker: Handler) {
        val texture = view.surfaceTexture ?: return
        val pictures = reader?.surface ?: return
        texture.setDefaultBufferSize(size.width, size.height)
        val preview = Surface(texture)
        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        request.addTarget(preview)
        request.addTarget(pictures)
        val focus = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        if (features[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES]?.contains(focus) == true) request.set(CaptureRequest.CONTROL_AF_MODE, focus)
        @Suppress("DEPRECATION") // the new way needs Android 9
        device.createCaptureSession(listOf(preview, pictures), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                runCatching { session.setRepeatingRequest(request.build(), null, worker) }.onFailure { broken() }
            }
            override fun onConfigureFailed(session: CameraCaptureSession) = broken()
        }, worker)
    }

    /** Fills the view without stretching. The camera of a phone lies on its side. */
    private fun fit() {
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        if (width == 0f || height == 0f) return
        @Suppress("DEPRECATION")
        val turn = windowManager.defaultDisplay.rotation
        val matrix = Matrix()
        val whole = RectF(0f, 0f, width, height)
        val picture = RectF(0f, 0f, size.height.toFloat(), size.width.toFloat())
        picture.offset(whole.centerX() - picture.centerX(), whole.centerY() - picture.centerY())
        matrix.setRectToRect(whole, picture, Matrix.ScaleToFit.FILL)
        val sideways = turn == Surface.ROTATION_90 || turn == Surface.ROTATION_270
        val scale = if (sideways) max(width / size.width, height / size.height) else max(width / size.height, height / size.width)
        matrix.postScale(scale, scale, whole.centerX(), whole.centerY())
        if (sideways) matrix.postRotate(90f * (turn - 2), whole.centerX(), whole.centerY())
        else if (turn == Surface.ROTATION_180) matrix.postRotate(180f, whole.centerX(), whole.centerY())
        view.setTransform(matrix)
    }

    /** Runs beside the screen. While it reads one picture, the next ones are dropped. */
    private fun look(reader: ImageReader) {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        val text = image.use {
            val plane = it.planes[0]
            val light = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
            // The last line can be shorter than the others.
            val lines = if (light.size >= plane.rowStride * it.height) it.height else light.size / plane.rowStride
            Qr.read(PlanarYUVLuminanceSource(light, plane.rowStride, lines, 0, 0, it.width, lines, false))
        } ?: return
        runOnUiThread { found(text) }
    }

    private fun found(text: String) {
        if (isFinishing || isDestroyed || text in read) return
        val code = if (accounts) Authenticator.read(text) else null
        if (if (accounts) code == null else Link.parse(text, BuildConfig.DEBUG) == null) {
            if (text == lastWrong) return
            lastWrong = text
            return findViewById<TextView>(R.id.text).setText(if (accounts) R.string.scan_other_accounts else R.string.scan_other_server)
        }
        read += text
        view.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
        // An export can be several codes. Wait for the others.
        val codes = read.mapNotNull { Authenticator.read(it) }.groupBy { it.batch }.values
        if (!accounts || codes.all { batch -> batch.distinctBy { it.index }.size >= batch.first().size }) done() else draw()
    }

    private fun done() {
        waiting = read.toList()
        setResult(RESULT_OK)
        finish()
    }

    companion object {
        private const val ACCOUNTS = "accounts"

        /** In memory only: an authenticator code is a secret, and the system may write an Intent down. */
        private var waiting = emptyList<String>()

        fun take(): List<String> = waiting.also { waiting = emptyList() }

        fun intent(context: Context, accounts: Boolean): Intent = Intent(context, ScanActivity::class.java).putExtra(ACCOUNTS, accounts)
    }
}
