package com.elderly.assistant.elder

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.elderly.assistant.core.ui.ElderColors
import com.elderly.assistant.core.ui.ElderDimens
import com.elderly.assistant.core.ui.ElderPrimaryButton
import com.elderly.assistant.core.ui.QrCodeHelper
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dependency-free Camera2 + ZXing live QR code scanner dialog for elder care binding (ticket 004).
 */
@Composable
fun QrScannerDialog(
    onCodeScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) {
            cameraError = "未获得相机权限，您可以直接输入 6 位绑定短码"
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = RoundedCornerShape(ElderDimens.CardCornerRadius),
            color = ElderColors.Background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = "请扫描家人端二维码",
                    style = MaterialTheme.typography.headlineMedium,
                    color = ElderColors.TextPrimary,
                )
                Text(
                    text = "把相机对准儿女手机上的绑定二维码，识别成功后会自动绑定。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ElderColors.TextSecondary,
                )

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(3.dp, ElderColors.GuideOrange),
                    colors = CardDefaults.cardColors(containerColor = ElderColors.SurfaceVariant),
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            cameraError != null -> {
                                Text(
                                    text = cameraError!!,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = ElderColors.AlertRed,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                            !hasCameraPermission -> {
                                Text(
                                    text = "正在请求相机权限…",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = ElderColors.TextSecondary,
                                )
                            }
                            else -> {
                                Camera2QrPreview(
                                    onCodeFound = { code -> onCodeScanned(code) },
                                    onError = { err -> cameraError = err },
                                )
                            }
                        }
                    }
                }

                ElderPrimaryButton(
                    text = "改用手动输入 6 位短码",
                    onClick = onDismiss,
                    containerColor = ElderColors.Primary,
                )
            }
        }
    }
}

@Composable
private fun Camera2QrPreview(
    onCodeFound: (String) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val sessionHolder = remember { Camera2QrScannerController(context, onCodeFound, onError) }

    DisposableEffect(Unit) {
        onDispose {
            sessionHolder.release()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        surface: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        sessionHolder.start(surface)
                    }

                    override fun onSurfaceTextureSizeChanged(
                        surface: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) = Unit

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        sessionHolder.release()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                }
            }
        },
    )
}

private class Camera2QrScannerController(
    context: Context,
    private val onCodeFound: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val handled = AtomicBoolean(false)
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            ),
        )
    }

    private var handlerThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var lastDecodeAtMs: Long = 0L

    @SuppressLint("MissingPermission")
    fun start(surfaceTexture: SurfaceTexture) {
        val manager = appContext.getSystemService(CameraManager::class.java)
        if (manager == null) {
            onError("当前设备无可用相机，请改用 6 位短码绑定")
            return
        }

        val cameraId = runCatching {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
        }.getOrNull()

        if (cameraId == null) {
            onError("未检测到可用摄像头，请改用 6 位短码绑定")
            return
        }

        val thread = HandlerThread("QrScannerThread").also { it.start() }
        val handler = Handler(thread.looper)
        handlerThread = thread
        backgroundHandler = handler

        surfaceTexture.setDefaultBufferSize(640, 480)
        val previewSurface = Surface(surfaceTexture)
        val readerObj = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
        imageReader = readerObj

        readerObj.setOnImageAvailableListener({ ir ->
            val image = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                if (handled.get()) return@setOnImageAvailableListener
                val now = System.currentTimeMillis()
                if (now - lastDecodeAtMs < 250L) return@setOnImageAvailableListener
                lastDecodeAtMs = now

                val yPlane = image.planes[0]
                val buffer = yPlane.buffer
                val data = ByteArray(buffer.remaining())
                buffer.get(data)
                val source = PlanarYUVLuminanceSource(
                    data,
                    yPlane.rowStride,
                    image.height,
                    0,
                    0,
                    image.width,
                    image.height,
                    false,
                )
                val bitmap = BinaryBitmap(HybridBinarizer(source))
                val result = runCatching { reader.decodeWithState(bitmap) }.getOrNull()
                reader.reset()

                val rawText = result?.text
                val code = rawText?.let { QrCodeHelper.extractBindCode(it) }
                if (code != null && handled.compareAndSet(false, true)) {
                    Handler(appContext.mainLooper).post {
                        onCodeFound(code)
                    }
                }
            } finally {
                image.close()
            }
        }, handler)

        runCatching {
            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraDevice = camera
                        val targets = listOf(previewSurface, readerObj.surface)
                        runCatching {
                            @Suppress("DEPRECATION")
                            camera.createCaptureSession(
                                targets,
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(session: CameraCaptureSession) {
                                        captureSession = session
                                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(previewSurface)
                                            addTarget(readerObj.surface)
                                        }.build()
                                        runCatching { session.setRepeatingRequest(request, null, handler) }
                                    }

                                    override fun onConfigureFailed(session: CameraCaptureSession) {
                                        postError("相机预览启动失败，请改用手动输入 6 位短码")
                                    }
                                },
                                handler,
                            )
                        }.onFailure {
                            postError("相机启动异常，请改用手动输入 6 位短码")
                        }
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        postError("相机打开失败（错误码 $error），请改用手动输入 6 位短码")
                    }
                },
                handler,
            )
        }.onFailure {
            postError("无法访问相机，请改用手动输入 6 位短码")
        }
    }

    private fun postError(msg: String) {
        Handler(appContext.mainLooper).post { onError(msg) }
    }

    fun release() {
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { handlerThread?.quitSafely() }
        handlerThread = null
        backgroundHandler = null
    }
}
