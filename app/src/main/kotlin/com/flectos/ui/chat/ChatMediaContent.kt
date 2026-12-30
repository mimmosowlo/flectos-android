package com.flectos.ui.chat

import android.content.Intent
import android.media.MediaPlayer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.flectos.R
import com.flectos.data.local.entities.MessageEntity
import com.flectos.ui.theme.FlectosMotion
import com.flectos.ui.theme.LocalReducedMotion
import com.flectos.ui.theme.pressScale
import com.flectos.util.ErroreUi
import com.flectos.util.SafeMime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Rendering dei media E2EE (kind:15). Scarica il ciphertext, verifica l'hash e
 * decifra tramite [onDecryptMedia]; per i ricevuti (e per tutti i file generici,
 * anche propri) serve il consenso esplicito dell'utente (niente fetch automatico).
 * Immagine raster sicura → Coil da file; audio → player in-app; video → apertura
 * esterna via FileProvider + salvataggio; file generici (PDF, archivi, documenti,
 * binari, SVG/HTML declassati) → solo salvataggio diretto via CreateDocument.
 */
@Composable
internal fun DecryptedMediaContent(
    message: MessageEntity,
    isOwn: Boolean,
    textColor: Color,
    onDecryptMedia: suspend (MessageEntity) -> ByteArray,
    selectionMode: Boolean = false,
) {
    val context = LocalContext.current
    val stringResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val initialCategory = message.mediaMime?.let { SafeMime.mediaCategory(it) } ?: (message.mediaType ?: "file")
    val isFileCategory = initialCategory == "file"

    var consented by remember(message.id) { mutableStateOf(isOwn && !isFileCategory) }
    var cachedPath by remember(message.id) { mutableStateOf<String?>(null) }
    var effectiveMime by remember(message.id) { mutableStateOf(message.mediaMime ?: SafeMime.OCTET) }
    var effectiveSize by remember(message.id) { mutableStateOf(message.mediaSize) }
    var pendingSaveAfterDecrypt by remember(message.id) { mutableStateOf(false) }
    var riskyConfirmOpen by remember(message.id) { mutableStateOf(false) }
    var riskyConfirmed by remember(message.id) { mutableStateOf(false) }
    var errore by remember(message.id) { mutableStateOf<ErroreUi?>(null) }
    var loading by remember(message.id) { mutableStateOf(false) }
    var retryTick by remember(message.id) { mutableIntStateOf(0) }
    var showFullscreenImage by remember(message.id) { mutableStateOf(false) }

    val displayName = SafeMime.sanitizeFileName(message.mediaName, effectiveMime)
    val badge = SafeMime.extensionBadge(displayName, effectiveMime)
    val effectiveCategory = if (cachedPath != null) {
        SafeMime.mediaCategory(effectiveMime)
    } else {
        initialCategory
    }
    val isRiskyFile = effectiveCategory == "file" && SafeMime.isRiskyExtension(displayName, effectiveMime)
    val needsRiskyConfirm = !isOwn && isRiskyFile && !riskyConfirmed

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(SafeMime.OCTET)
    ) { uri ->
        val path = cachedPath ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        val targetName = SafeMime.sanitizeFileName(message.mediaName, effectiveMime)
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val out = context.contentResolver.openOutputStream(uri)
                        ?: error("Output stream unavailable")
                    out.use { output ->
                        java.io.File(path).inputStream().use { input ->
                            input.copyTo(output)
                        }
                    }
                }.isSuccess
            }
            Toast.makeText(
                context,
                if (saved) stringResources.getString(R.string.chat_attachment_saved, targetName)
                else stringResources.getString(R.string.chat_attachment_save_failed),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    LaunchedEffect(message.id, consented, retryTick) {
        if (!consented || cachedPath != null) return@LaunchedEffect
        loading = true
        errore = null
        try {
            val decrypted = onDecryptMedia(message)
            val resolvedMime = SafeMime.effectiveMime(message.mediaMime, decrypted)
            val resolvedCategory = SafeMime.mediaCategory(resolvedMime)
            val ext = when (resolvedCategory) {
                "image" -> "img"
                "audio" -> "m4a"
                "video" -> "mp4"
                else -> "bin"
            }
            // Scrittura su file di cache fuori dal Main thread (A-UX-8); i byte
            // non vengono trattenuti in stato Compose dopo il salvataggio in cache.
            val written = withContext(Dispatchers.IO) {
                writeEncryptedMediaCache(context, message.id, decrypted, ext)
            }
            effectiveMime = resolvedMime
            effectiveSize = decrypted.size.toLong()
            cachedPath = written
            val shouldSave = pendingSaveAfterDecrypt
            pendingSaveAfterDecrypt = false
            if (shouldSave && resolvedCategory == "file" && written != null) {
                saveLauncher.launch(SafeMime.sanitizeFileName(message.mediaName, resolvedMime))
            }
        } catch (e: Throwable) {
            pendingSaveAfterDecrypt = false
            // `Throwable` e non `Exception`: un media enorme fa OutOfMemoryError,
            // che è un Error e non veniva catturato — l'app spariva al tap su un
            // allegato dall'aria del tutto normale. Il tetto in
            // BlossomUploader.download rende il caso raro, questo lo rende non
            // fatale comunque.
            // Il dettaglio tecnico, quando c'e', si mostra cosi' com'e': e' cio'
            // che distingue un media corrotto da un file mancante. Solo se manca
            // si ripiega sulla frase tradotta.
            errore = when (e) {
                is MediaDecryptException -> ErroreUi(e.messaggio)
                else -> ErroreUi(R.string.chat_media_decrypt_failed, e.message)
            }
        } finally {
            loading = false
        }
    }

    val erroreCorrente = errore
    when {
        erroreCorrente != null -> Column(modifier = Modifier.padding(bottom = 4.dp)) {
            Text(
                "⚠️ " + (erroreCorrente.dettaglio ?: stringResource(erroreCorrente.messaggio)),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(
                onClick = {
                    if (isFileCategory) pendingSaveAfterDecrypt = true
                    retryTick++
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(stringResource(R.string.common_retry), style = MaterialTheme.typography.labelMedium)
            }
        }
        !consented -> {
            if (isFileCategory) {
                FileAttachmentCard(
                    badge = badge,
                    fileName = displayName,
                    subtitle = buildString {
                        effectiveSize?.let {
                            append(SafeMime.formatSize(it))
                            append(" · ")
                        }
                        append(stringResource(R.string.chat_download_attachment))
                    },
                    encrypted = true,
                    risky = isRiskyFile,
                    confirmOpen = needsRiskyConfirm && riskyConfirmOpen,
                    onCancelConfirm = { riskyConfirmOpen = false },
                    onConfirmRisky = {
                        riskyConfirmed = true
                        riskyConfirmOpen = false
                        pendingSaveAfterDecrypt = true
                        consented = true
                    },
                    onClick = {
                        if (needsRiskyConfirm) {
                            riskyConfirmOpen = true
                        } else {
                            pendingSaveAfterDecrypt = true
                            consented = true
                        }
                    },
                )
            } else {
                val baseLabel = when (initialCategory) {
                    "image" -> stringResource(R.string.chat_load_image)
                    "audio" -> stringResource(R.string.chat_play_audio)
                    "video" -> stringResource(R.string.chat_load_video)
                    else -> stringResource(R.string.chat_download_attachment)
                }
                val sizeSuffix = effectiveSize?.let { " (${SafeMime.formatSize(it)})" }.orEmpty()
                TextButton(onClick = { consented = true }, modifier = Modifier.padding(bottom = 4.dp)) {
                    Text(
                        "🔐 " + stringResource(R.string.chat_encrypted_label, baseLabel) + sizeSuffix,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
        loading -> Text(
            "🔐 " + stringResource(R.string.chat_decrypting),
            color = textColor.copy(alpha = 0.7f),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        else -> {
            val path = cachedPath
            when {
                path == null -> Text(
                    "⚠️ " + stringResource(R.string.chat_media_unavailable),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
                effectiveCategory == "image" -> {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(java.io.File(path))
                            // Non duplicare su disk cache Coil un'immagine E2EE già decifrata.
                            .diskCachePolicy(CachePolicy.DISABLED)
                            .build(),
                        contentDescription = message.mediaName ?: stringResource(R.string.chat_image),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !selectionMode) { showFullscreenImage = true }
                            .padding(bottom = 4.dp)
                    )
                    if (showFullscreenImage) {
                        FullscreenImageDialog(
                            model = java.io.File(path),
                            disableDiskCache = true,
                            title = displayName,
                            onSave = { saveLauncher.launch(displayName) },
                            onDismiss = { showFullscreenImage = false },
                        )
                    }
                }
                effectiveCategory == "audio" -> AudioPlayerBubble(url = path, textColor = textColor)
                effectiveCategory == "video" -> {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .clickable {
                                    runCatching {
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            java.io.File(path),
                                        )
                                        val intent = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(uri, SafeMime.sanitize(effectiveMime))
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(
                                            Intent.createChooser(
                                                intent,
                                                stringResources.getString(R.string.chat_open_with),
                                            )
                                        )
                                    }.onFailure {
                                        Toast.makeText(
                                            context,
                                            stringResources.getString(R.string.chat_open_video_failed),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("🎬")
                            Text(
                                stringResource(R.string.chat_open_video),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { saveLauncher.launch(displayName) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    Icons.Default.Download,
                                    contentDescription = stringResource(R.string.chat_save_attachment),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
                else -> {
                    // File generico (PDF, archivi, documenti, binari, SVG/HTML declassati):
                    // sempre e solo salvataggio diretto via CreateDocument.
                    FileAttachmentCard(
                        badge = badge,
                        fileName = displayName,
                        subtitle = buildString {
                            effectiveSize?.let {
                                append(SafeMime.formatSize(it))
                                append(" · ")
                            }
                            append(stringResource(R.string.chat_save_attachment))
                        },
                        encrypted = false,
                        risky = isRiskyFile,
                        confirmOpen = needsRiskyConfirm && riskyConfirmOpen,
                        onCancelConfirm = { riskyConfirmOpen = false },
                        onConfirmRisky = {
                            riskyConfirmed = true
                            riskyConfirmOpen = false
                            saveLauncher.launch(displayName)
                        },
                        onClick = {
                            if (needsRiskyConfirm) {
                                riskyConfirmOpen = true
                            } else {
                                saveLauncher.launch(displayName)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FileAttachmentCard(
    badge: String,
    fileName: String,
    subtitle: String,
    encrypted: Boolean,
    risky: Boolean = false,
    confirmOpen: Boolean = false,
    onCancelConfirm: () -> Unit = {},
    onConfirmRisky: () -> Unit = {},
    onClick: () -> Unit,
) {
    val badgeBg = if (risky) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val badgeFg = if (risky) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.primary
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeBg,
                    modifier = Modifier.size(40.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            Icons.Default.AttachFile,
                            contentDescription = null,
                            tint = badgeFg,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeFg,
                            maxLines = 1,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = fileName,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (encrypted) {
                            Icon(
                                Icons.Default.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                modifier = Modifier.size(12.dp),
                            )
                        }
                        Text(
                            text = subtitle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    Icons.Default.Download,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (risky) {
            Row(
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp).padding(top = 1.dp),
                )
                Text(
                    text = stringResource(R.string.chat_risky_file_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (confirmOpen) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onCancelConfirm,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(stringResource(R.string.common_cancel), style = MaterialTheme.typography.labelMedium)
                }
                TextButton(
                    onClick = onConfirmRisky,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        stringResource(R.string.chat_download_anyway),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

// Scrive il blob decifrato in un file di cache locale (per il player audio, che
// richiede un path). La cacheDir dell'app è privata; i file restano finché il
// sistema non li ripulisce.
internal fun writeEncryptedMediaCache(context: android.content.Context, id: String, bytes: ByteArray, ext: String): String? =
    try {
        val dir = java.io.File(context.cacheDir, com.flectos.util.cacheDecifrate().first()).apply { mkdirs() }
        val safeId = com.flectos.util.encryptedMediaCacheKey(id).ifEmpty { "media" }
        val f = java.io.File(dir, "$safeId.$ext")
        f.writeBytes(bytes)
        f.absolutePath
    } catch (_: Exception) { null }

private val AUDIO_SPEEDS = floatArrayOf(1.0f, 1.5f, 2.0f)

private fun formatSpeed(speed: Float): String =
    if (speed == 1.5f) "1.5×" else "${speed.toInt()}×"

internal fun formatAudioDuration(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

private fun generateDeterministicWaveform(seed: String, count: Int = 28): FloatArray {
    var h = 0x811c9dc5.toInt()
    for (ch in seed) {
        h = (h xor ch.code) * 0x01000193
    }
    if (h == 0) h = 0x6d2b79f5
    return FloatArray(count) { i ->
        h = h xor (h shl 13)
        h = h xor (h ushr 17)
        h = h xor (h shl 5)
        val unit = (h.toLong() and 0x7fffffffL) / 0x7fffffff.toFloat()
        val envelope = 0.62f + 0.38f * kotlin.math.sin((i + 1) * 0.65f).let { kotlin.math.abs(it) }
        (0.24f + unit * 0.76f * envelope).coerceIn(0.24f, 1f)
    }
}

@Composable
private fun VoiceWaveformBar(
    bars: FloatArray,
    progress: Float,
    enabled: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    onSeekStart: (Float) -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnSeekStart by rememberUpdatedState(onSeekStart)
    val currentOnSeekChange by rememberUpdatedState(onSeekChange)
    val currentOnSeekEnd by rememberUpdatedState(onSeekEnd)
    val clamped = progress.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .height(30.dp)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f) }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val startFraction = (down.position.x / w).coerceIn(0f, 1f)
                    currentOnSeekStart(startFraction)
                    down.consume()
                    val pointerId = down.id
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) {
                            change.consume()
                            break
                        }
                        val nextFraction = (change.position.x / w).coerceIn(0f, 1f)
                        currentOnSeekChange(nextFraction)
                        change.consume()
                    }
                    currentOnSeekEnd()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(vertical = 3.dp)) {
            val count = bars.size
            if (count == 0) return@Canvas
            val gap = 2.dp.toPx()
            val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1.5.dp.toPx())
            val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
            val activeIndex = (clamped * count).toInt().coerceIn(0, count - 1)
            for (i in 0 until count) {
                val barFraction = (i + 0.5f) / count
                val isPlayed = clamped > 0f && barFraction <= clamped
                val isPlayhead = enabled && clamped > 0f && i == activeIndex
                val amp = if (isPlayhead) (bars[i] * 1.12f).coerceAtMost(1f) else bars[i]
                val barH = (size.height * amp).coerceAtLeast(barWidth)
                val x = i * (barWidth + gap)
                val y = (size.height - barH) / 2f
                drawRoundRect(
                    color = if (isPlayed || isPlayhead) activeColor else inactiveColor,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barH),
                    cornerRadius = radius,
                )
            }
        }
    }
}

@Composable
internal fun AudioPlayerBubble(url: String, textColor: Color) {
    val reducedMotion = LocalReducedMotion.current
    var isPlaying by remember(url) { mutableStateOf(false) }
    var isLoading by remember(url) { mutableStateOf(false) }
    var isPrepared by remember(url) { mutableStateOf(false) }
    var speedIdx by remember(url) { mutableIntStateOf(0) }
    var durationMs by remember(url) { mutableIntStateOf(0) }
    var positionMs by remember(url) { mutableIntStateOf(0) }
    var isSeeking by remember(url) { mutableStateOf(false) }
    var seekFraction by remember(url) { mutableFloatStateOf(0f) }
    val bars = remember(url) { generateDeterministicWaveform(url, count = 28) }
    val speed = AUDIO_SPEEDS[speedIdx]
    val speedLabel = formatSpeed(speed)
    val speedCd = stringResource(R.string.chat_audio_speed_cd, speedLabel)

    val player = remember(url) { MediaPlayer() }

    LaunchedEffect(url) {
        val localFile = java.io.File(url)
        if (!localFile.exists()) return@LaunchedEffect
        val probed = withContext(Dispatchers.IO) {
            val retriever = android.media.MediaMetadataRetriever()
            try {
                retriever.setDataSource(localFile.absolutePath)
                retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
            } catch (_: Exception) {
                0
            } finally {
                runCatching { retriever.release() }
            }
        }
        if (probed > 0 && durationMs == 0) durationMs = probed
    }

    LaunchedEffect(isPlaying, isPrepared) {
        while (isPlaying && isPrepared) {
            if (!isSeeking) {
                positionMs = runCatching { player.currentPosition.coerceAtLeast(0) }.getOrDefault(positionMs)
            }
            kotlinx.coroutines.delay(100)
        }
    }

    DisposableEffect(url) {
        player.setOnPreparedListener {
            durationMs = it.duration.coerceAtLeast(durationMs)
            positionMs = 0
            isPrepared = true; isLoading = false; isPlaying = true
            runCatching { it.playbackParams = it.playbackParams.setSpeed(AUDIO_SPEEDS[speedIdx]) }
            it.start()
        }
        player.setOnCompletionListener {
            isPlaying = false
            positionMs = 0
        }
        player.setOnErrorListener { _, _, _ ->
            isLoading = false; isPlaying = false; isPrepared = false
            positionMs = 0
            // Riporta il player allo stato Idle dopo un errore, altrimenti
            // il prossimo start() in stato Error lancia IllegalStateException.
            runCatching { player.reset() }
            true
        }
        onDispose {
            runCatching { player.stop() }
            runCatching { player.release() }
        }
    }

    val displayedPosMs = if (isSeeking && durationMs > 0) (seekFraction * durationMs).toInt() else positionMs
    val progressFraction = if (isSeeking) {
        seekFraction
    } else if (durationMs > 0) {
        (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }

    val playInteraction = remember { MutableInteractionSource() }
    val speedInteraction = remember { MutableInteractionSource() }

    Column(
        modifier = Modifier
            .widthIn(min = 212.dp, max = 260.dp)
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .pressScale(playInteraction, enabled = !isLoading)
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(textColor.copy(alpha = 0.16f))
                    .clickable(
                        interactionSource = playInteraction,
                        indication = LocalIndication.current,
                        enabled = !isLoading,
                        role = Role.Button,
                    ) {
                        when {
                            isPlaying -> { player.pause(); isPlaying = false }
                            isPrepared -> {
                                runCatching { player.playbackParams = player.playbackParams.setSpeed(speed) }
                                player.start(); isPlaying = true
                            }
                            else -> runCatching {
                                isLoading = true
                                player.setDataSource(url)
                                player.prepareAsync()
                            }.onFailure { isLoading = false }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (isLoading) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = textColor, strokeWidth = 2.dp)
                } else {
                    AnimatedContent(
                        targetState = isPlaying,
                        transitionSpec = {
                            if (reducedMotion) EnterTransition.None togetherWith ExitTransition.None
                            else (scaleIn(initialScale = 0.78f, animationSpec = tween(140)) + fadeIn(tween(140))) togetherWith
                                (scaleOut(targetScale = 0.78f, animationSpec = tween(110)) + fadeOut(tween(110)))
                        },
                        label = "audio_play_pause",
                    ) { playing ->
                        Icon(
                            if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (playing) stringResource(R.string.chat_pause)
                            else stringResource(R.string.chat_play),
                            tint = textColor,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
            VoiceWaveformBar(
                bars = bars,
                progress = progressFraction,
                enabled = isPrepared && durationMs > 0,
                activeColor = textColor,
                inactiveColor = textColor.copy(alpha = 0.28f),
                onSeekStart = { f ->
                    isSeeking = true
                    seekFraction = f
                },
                onSeekChange = { f ->
                    seekFraction = f
                },
                onSeekEnd = {
                    if (isPrepared && durationMs > 0) {
                        val target = (seekFraction * durationMs).toInt().coerceIn(0, durationMs)
                        runCatching { player.seekTo(target) }
                        positionMs = target
                    }
                    isSeeking = false
                },
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = textColor.copy(alpha = 0.14f),
                border = BorderStroke(0.5.dp, textColor.copy(alpha = 0.24f)),
                modifier = Modifier
                    .pressScale(speedInteraction)
                    .clip(RoundedCornerShape(10.dp))
                    .semantics { contentDescription = speedCd }
                    .clickable(
                        interactionSource = speedInteraction,
                        indication = LocalIndication.current,
                        role = Role.Button,
                    ) {
                        val nextIdx = (speedIdx + 1) % AUDIO_SPEEDS.size
                        speedIdx = nextIdx
                        if (isPrepared) {
                            val wasPlaying = isPlaying
                            runCatching {
                                player.playbackParams = player.playbackParams.setSpeed(AUDIO_SPEEDS[nextIdx])
                                if (!wasPlaying && player.isPlaying) player.pause()
                            }
                        }
                    },
            ) {
                AnimatedContent(
                    targetState = speedLabel,
                    transitionSpec = {
                        if (reducedMotion) EnterTransition.None togetherWith ExitTransition.None
                        else fadeIn(tween(120, easing = FlectosMotion.OutExpo)) togetherWith fadeOut(tween(100))
                    },
                    label = "audio_speed",
                ) { label ->
                    Text(
                        text = label,
                        color = textColor,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.padding(start = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Default.Mic, null, tint = textColor.copy(alpha = 0.72f), modifier = Modifier.size(13.dp))
            Text(
                text = if (durationMs > 0) {
                    "${formatAudioDuration(displayedPosMs)} / ${formatAudioDuration(durationMs)}"
                } else {
                    stringResource(R.string.chat_voice_message)
                },
                color = textColor.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}

