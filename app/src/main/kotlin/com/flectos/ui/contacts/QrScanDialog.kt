package com.flectos.ui.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.NoPhotography
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.flectos.R
import com.flectos.domain.contact.ContactInputParser
import com.flectos.domain.contact.QrDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private enum class CameraState { STARTING, ACTIVE, DENIED, UNAVAILABLE }

/** Lato massimo della foto decodificata: oltre rallenta senza leggere meglio. */
private const val PHOTO_MAX_SIDE = 1600

/**
 * Scansione del QR di un contatto, dalla fotocamera o da una foto.
 *
 * [onResult] riceve il testo gia' nella forma da mostrare nel campo "Nuova
 * chat" (npub, NIP-05 o URL d'invito ricostruito): il QR NON avvia niente,
 * l'utente vede cosa e' stato letto e conferma.
 *
 * La fotocamera e' legata al ciclo di vita dello schermo: si ferma da sola
 * quando l'app va in background, e viene rilasciata alla chiusura del dialog e
 * appena un QR valido e' stato letto. Nessun fotogramma lascia il telefono.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrScanDialog(
    onDismiss: () -> Unit,
    onResult: (String) -> Unit,
    titleRes: Int = R.string.qr_scan_title,
    aimRes: Int = R.string.qr_scan_aim,
    validator: ((String) -> Int?)? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var state by remember {
        mutableStateOf(if (hasCameraPermission(context)) CameraState.STARTING else CameraState.DENIED)
    }
    var askedPermission by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var readingPhoto by remember { mutableStateOf(false) }
    val done = remember { AtomicBoolean(false) }

    /** true se il testo e' valido per il chiamante: in quel caso il dialog ha finito. */
    fun evaluate(text: String?): Boolean {
        if (text == null || done.get()) return false
        val trimmed = text.trim()
        if (validator != null) {
            val errorRes = validator(trimmed)
            if (errorRes != null) {
                notice = errorRes
                return false
            }
            if (!done.compareAndSet(false, true)) return false
            onResult(trimmed)
            return true
        }
        val parsed = ContactInputParser.parse(trimmed)
        if (parsed == null) {
            notice = R.string.qr_scan_not_contact
            return false
        }
        if (!done.compareAndSet(false, true)) return false
        onResult(ContactInputParser.displayForm(parsed))
        return true
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> state = if (granted) CameraState.STARTING else CameraState.DENIED }

    // Il permesso si chiede qui, al tocco su "Scansiona", mai all'avvio dell'app.
    LaunchedEffect(Unit) {
        if (!hasCameraPermission(context) && !askedPermission) {
            askedPermission = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        readingPhoto = true
        notice = null
        scope.launch {
            val text = withContext(Dispatchers.Default) { decodePhoto(context, uri) }
            readingPhoto = false
            if (text == null) notice = R.string.qr_scan_no_qr_in_photo else evaluate(text)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(titleRes)) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                        }
                    },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    when (state) {
                        CameraState.STARTING, CameraState.ACTIVE -> {
                            CameraPreview(
                                lifecycleOwner = lifecycleOwner,
                                onStarted = { state = CameraState.ACTIVE },
                                onUnavailable = { state = CameraState.UNAVAILABLE },
                                onFrame = { text -> evaluate(text) },
                            )
                            if (state == CameraState.ACTIVE) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(0.7f)
                                        .aspectRatio(1f)
                                        .border(2.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(16.dp))
                                )
                            } else {
                                CircularProgressIndicator(color = Color.White)
                            }
                        }
                        CameraState.DENIED, CameraState.UNAVAILABLE -> Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp),
                        ) {
                            Icon(Icons.Default.NoPhotography, contentDescription = null, tint = Color.White, modifier = Modifier.size(36.dp))
                            Spacer(Modifier.size(12.dp))
                            Text(
                                stringResource(if (state == CameraState.DENIED) R.string.qr_scan_denied else R.string.qr_scan_no_camera),
                                color = Color.White,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                Text(
                    text = notice?.let { stringResource(it) } ?: when (state) {
                        CameraState.ACTIVE -> stringResource(aimRes)
                        CameraState.STARTING -> stringResource(R.string.qr_scan_starting)
                        else -> ""
                    },
                    color = if (notice != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 20.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )

                OutlinedButton(
                    onClick = {
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    enabled = !readingPhoto,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (readingPhoto) R.string.qr_scan_reading_photo else R.string.qr_scan_from_photo))
                }

                Text(
                    stringResource(R.string.qr_scan_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun CameraPreview(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onStarted: () -> Unit,
    onUnavailable: () -> Unit,
    onFrame: (String?) -> Boolean,
) {
    val context = LocalContext.current
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val executor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        val stopped = AtomicBoolean(false)
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    )
                    .build()
            )
            .build()
        analysis.setAnalyzer(executor) { image ->
            try {
                if (stopped.get()) return@setAnalyzer
                val plane = image.planes[0]
                val buffer = plane.buffer
                val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
                val text = QrDecoder.decodeLuminance(bytes, plane.rowStride, image.width, image.height)
                if (text != null) {
                    ContextCompat.getMainExecutor(context).execute {
                        // Letto un contatto valido: la fotocamera si spegne subito.
                        if (!stopped.get() && onFrame(text)) {
                            stopped.set(true)
                            provider?.unbindAll()
                        }
                    }
                }
            } finally {
                image.close()
            }
        }
        providerFuture.addListener({
            if (stopped.get()) return@addListener
            try {
                val p = providerFuture.get()
                provider = p
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                p.unbindAll()
                p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                onStarted()
            } catch (_: Exception) {
                // Nessuna fotocamera posteriore, o in uso da un'altra app (una chiamata).
                onUnavailable()
            }
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            stopped.set(true)
            analysis.clearAnalyzer()
            provider?.unbindAll()
            executor.shutdown()
        }
    }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}

private fun hasCameraPermission(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** Decodifica il QR di una foto scelta dall'utente: ridotta a [PHOTO_MAX_SIDE], poi a scale minori se serve. */
private fun decodePhoto(context: Context, uri: Uri): String? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PHOTO_MAX_SIDE) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
    val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        ?: return@runCatching null
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    val w = bitmap.width
    val h = bitmap.height
    bitmap.recycle()
    QrDecoder.decodeArgbMultiScale(pixels, w, h)
}.getOrNull()
