package com.flectos.ui.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Size
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.NoPhotography
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.flectos.R
import com.flectos.util.ImageCompressor
import com.flectos.util.MAX_ATTACHMENT_BYTES
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private enum class CaptureCameraState { STARTING, ACTIVE, DENIED, UNAVAILABLE }

/**
 * Full-screen in-app CameraX photo capture. Captures JPEG bytes purely in RAM
 * via [ImageCapture.OnImageCapturedCallback] so no temporary image files touch
 * disk or linger in cache.
 */
@Composable
internal fun CameraCaptureDialog(
    onDismiss: () -> Unit,
    onCaptured: (ByteArray) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val currentOnCaptured by rememberUpdatedState(onCaptured)

    var state by remember {
        mutableStateOf(
            if (hasCameraPermission(context)) CaptureCameraState.STARTING
            else CaptureCameraState.DENIED,
        )
    }
    var askedPermission by remember { mutableStateOf(false) }
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var canSwitchCamera by remember { mutableStateOf(false) }
    var hasFlash by remember { mutableStateOf(false) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var capturing by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }

    val imageCaptureRef = remember { mutableStateOf<ImageCapture?>(null) }
    val previewView = remember {
        PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }
    val captureExecutor = remember { Executors.newSingleThreadExecutor() }
    val disposed = remember { AtomicBoolean(false) }

    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            captureExecutor.shutdown()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        state = if (granted) CaptureCameraState.STARTING else CaptureCameraState.DENIED
    }

    // Request CAMERA permission strictly when the user taps the camera icon.
    LaunchedEffect(Unit) {
        if (!hasCameraPermission(context) && !askedPermission) {
            askedPermission = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(flashMode) {
        imageCaptureRef.value?.flashMode = flashMode
    }

    fun takePhoto() {
        val capture = imageCaptureRef.value ?: return
        if (capturing || state != CaptureCameraState.ACTIVE) return
        capturing = true
        errorRes = null
        capture.targetRotation = previewView.display?.rotation ?: Surface.ROTATION_0
        capture.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val rotationDegrees = image.imageInfo.rotationDegrees
                    val rawBytes = try {
                        val plane = image.planes.firstOrNull()
                        if (plane == null) {
                            null
                        } else {
                            val buffer = plane.buffer
                            buffer.rewind()
                            val remaining = buffer.remaining()
                            if (remaining <= 0 || remaining.toLong() > MAX_ATTACHMENT_BYTES) {
                                null
                            } else {
                                ByteArray(remaining).also { buffer.get(it) }
                            }
                        }
                    } finally {
                        image.close()
                    }
                    if (rawBytes == null) {
                        ContextCompat.getMainExecutor(context).execute {
                            if (!disposed.get()) {
                                capturing = false
                                errorRes = R.string.camera_capture_failed
                            }
                        }
                        return
                    }
                    scope.launch {
                        val upright = withContext(Dispatchers.Default) {
                            ImageCompressor.normalizeCameraJpegOrientation(rawBytes, rotationDegrees)
                        }
                        if (!disposed.get()) {
                            capturing = false
                            currentOnCaptured(upright)
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    ContextCompat.getMainExecutor(context).execute {
                        if (!disposed.get()) {
                            capturing = false
                            errorRes = R.string.camera_capture_failed
                        }
                    }
                }
            },
        )
    }

    if (state == CaptureCameraState.STARTING || state == CaptureCameraState.ACTIVE) {
        DisposableEffect(lifecycleOwner, lensFacing) {
            val providerFuture = ProcessCameraProvider.getInstance(context)
            var provider: ProcessCameraProvider? = null
            val stopped = AtomicBoolean(false)
            providerFuture.addListener(
                {
                    if (stopped.get() || disposed.get()) return@addListener
                    try {
                        val p = providerFuture.get()
                        provider = p
                        val hasBack = p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                        val hasFront = p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                        canSwitchCamera = hasBack && hasFront
                        val resolvedFacing = when {
                            lensFacing == CameraSelector.LENS_FACING_BACK && hasBack -> CameraSelector.LENS_FACING_BACK
                            lensFacing == CameraSelector.LENS_FACING_FRONT && hasFront -> CameraSelector.LENS_FACING_FRONT
                            hasBack -> CameraSelector.LENS_FACING_BACK
                            hasFront -> CameraSelector.LENS_FACING_FRONT
                            else -> {
                                state = CaptureCameraState.UNAVAILABLE
                                return@addListener
                            }
                        }
                        val selector = CameraSelector.Builder()
                            .requireLensFacing(resolvedFacing)
                            .build()
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                        val imageCapture = ImageCapture.Builder()
                            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                            .setJpegQuality(90)
                            .setFlashMode(flashMode)
                            .setTargetRotation(previewView.display?.rotation ?: Surface.ROTATION_0)
                            .setResolutionSelector(
                                ResolutionSelector.Builder()
                                    .setResolutionStrategy(
                                        ResolutionStrategy(
                                            Size(2048, 2048),
                                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                                        ),
                                    )
                                    .build(),
                            )
                            .build()
                        p.unbindAll()
                        val camera = p.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture)
                        imageCaptureRef.value = imageCapture
                        hasFlash = camera.cameraInfo.hasFlashUnit()
                        state = CaptureCameraState.ACTIVE
                    } catch (_: Exception) {
                        state = CaptureCameraState.UNAVAILABLE
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
            onDispose {
                stopped.set(true)
                imageCaptureRef.value = null
                provider?.unbindAll()
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
            Box(modifier = Modifier.fillMaxSize()) {
                when (state) {
                    CaptureCameraState.STARTING, CaptureCameraState.ACTIVE -> {
                        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                        if (state == CaptureCameraState.STARTING) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                    }
                    CaptureCameraState.DENIED, CaptureCameraState.UNAVAILABLE -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                Icons.Default.NoPhotography,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(48.dp),
                            )
                            Text(
                                text = stringResource(
                                    if (state == CaptureCameraState.DENIED) R.string.camera_capture_denied
                                    else R.string.camera_capture_no_camera,
                                ),
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            if (state == CaptureCameraState.DENIED) {
                                Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                                    Text(stringResource(R.string.camera_capture_retry))
                                }
                            }
                            TextButton(onClick = onDismiss) {
                                Text(stringResource(R.string.common_cancel), color = Color.White)
                            }
                        }
                    }
                }

                // Top bar overlay
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(Color.Black.copy(alpha = 0.35f))
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.common_back),
                            tint = Color.White,
                        )
                    }
                    Text(
                        text = stringResource(R.string.camera_capture_title),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (hasFlash && state == CaptureCameraState.ACTIVE) {
                            val (flashIcon, flashDesc) = when (flashMode) {
                                ImageCapture.FLASH_MODE_ON ->
                                    Icons.Default.FlashOn to R.string.camera_capture_flash_on
                                ImageCapture.FLASH_MODE_OFF ->
                                    Icons.Default.FlashOff to R.string.camera_capture_flash_off
                                else ->
                                    Icons.Default.FlashAuto to R.string.camera_capture_flash_auto
                            }
                            IconButton(
                                onClick = {
                                    flashMode = when (flashMode) {
                                        ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                        ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                                        else -> ImageCapture.FLASH_MODE_AUTO
                                    }
                                },
                            ) {
                                Icon(
                                    flashIcon,
                                    contentDescription = stringResource(flashDesc),
                                    tint = Color.White,
                                )
                            }
                        }
                        if (canSwitchCamera && state == CaptureCameraState.ACTIVE) {
                            IconButton(
                                onClick = {
                                    lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                                        CameraSelector.LENS_FACING_FRONT
                                    } else {
                                        CameraSelector.LENS_FACING_BACK
                                    }
                                },
                            ) {
                                Icon(
                                    Icons.Default.Cameraswitch,
                                    contentDescription = stringResource(R.string.camera_capture_flip),
                                    tint = Color.White,
                                )
                            }
                        }
                    }
                }

                // Bottom shutter bar
                if (state == CaptureCameraState.ACTIVE) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .background(Color.Black.copy(alpha = 0.35f))
                            .navigationBarsPadding()
                            .padding(vertical = 20.dp, horizontal = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        errorRes?.let { res ->
                            Text(
                                text = stringResource(res),
                                color = MaterialTheme.colorScheme.errorContainer,
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(10.dp))
                        }
                        val shutterLabel = stringResource(R.string.camera_capture_shutter)
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(CircleShape)
                                .border(4.dp, Color.White, CircleShape)
                                .padding(6.dp)
                                .clip(CircleShape)
                                .background(if (capturing) Color.White.copy(alpha = 0.5f) else Color.White)
                                .semantics { contentDescription = shutterLabel }
                                .clickable(enabled = !capturing, role = Role.Button) { takePhoto() },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (capturing) {
                                CircularProgressIndicator(
                                    color = Color.Black,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun hasCameraPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
