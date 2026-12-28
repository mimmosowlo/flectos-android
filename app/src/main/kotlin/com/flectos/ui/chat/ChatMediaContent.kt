package com.flectos.ui.chat

import android.content.Intent
import android.media.MediaPlayer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.flectos.R
import com.flectos.data.local.entities.MessageEntity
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

@Composable
internal fun AudioPlayerBubble(url: String, textColor: Color) {
    var isPlaying by remember(url) { mutableStateOf(false) }
    var isLoading by remember(url) { mutableStateOf(false) }
    var isPrepared by remember(url) { mutableStateOf(false) }
    var speedIdx by remember(url) { mutableIntStateOf(0) }
    var durationMs by remember(url) { mutableIntStateOf(0) }
    var positionMs by remember(url) { mutableIntStateOf(0) }
    var isSeeking by remember(url) { mutableStateOf(false) }
    var seekFraction by remember(url) { mutableFloatStateOf(0f) }
    val sliderState = remember(url) { SliderState(value = 0f) }
    val speed = AUDIO_SPEEDS[speedIdx]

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
            kotlinx.coroutines.delay(150)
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
    val sliderValue = if (isSeeking) {
        seekFraction
    } else if (durationMs > 0) {
        (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }
    LaunchedEffect(sliderValue, isSeeking) {
        if (!isSeeking) sliderState.value = sliderValue
    }

    Column(
        modifier = Modifier
            .widthIn(min = 190.dp, max = 250.dp)
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (isLoading) {
                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = textColor, strokeWidth = 2.dp)
                }
            } else {
                IconButton(
                    onClick = {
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
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) stringResource(R.string.chat_pause)
                        else stringResource(R.string.chat_play),
                        tint = textColor,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Slider(
                state = sliderState,
                onValueChange = {
                    isSeeking = true
                    seekFraction = it
                    sliderState.value = it
                },
                onValueChangeFinished = {
                    if (isPrepared && durationMs > 0) {
                        val target = (seekFraction * durationMs).toInt().coerceIn(0, durationMs)
                        runCatching { player.seekTo(target) }
                        positionMs = target
                        sliderState.value = (target.toFloat() / durationMs).coerceIn(0f, 1f)
                    }
                    isSeeking = false
                },
                enabled = isPrepared && durationMs > 0,
                modifier = Modifier
                    .weight(1f)
                    .height(28.dp),
                colors = SliderDefaults.colors(
                    thumbColor = textColor,
                    activeTrackColor = textColor,
                    inactiveTrackColor = textColor.copy(alpha = 0.25f),
                    disabledThumbColor = textColor.copy(alpha = 0.45f),
                    disabledActiveTrackColor = textColor.copy(alpha = 0.45f),
                    disabledInactiveTrackColor = textColor.copy(alpha = 0.2f),
                ),
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = textColor.copy(alpha = 0.14f),
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        val nextIdx = (speedIdx + 1) % AUDIO_SPEEDS.size
                        speedIdx = nextIdx
                        if (isPrepared) {
                            val wasPlaying = isPlaying
                            runCatching {
                                player.playbackParams = player.playbackParams.setSpeed(AUDIO_SPEEDS[nextIdx])
                                if (!wasPlaying && player.isPlaying) player.pause()
                            }
                        }
                    }
            ) {
                Text(
                    text = formatSpeed(speed),
                    color = textColor,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                )
            }
        }
        Row(
            modifier = Modifier.padding(start = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Default.Mic, null, tint = textColor.copy(alpha = 0.7f), modifier = Modifier.size(13.dp))
            Text(
                text = if (durationMs > 0) {
                    "${formatAudioDuration(displayedPosMs)} / ${formatAudioDuration(durationMs)}"
                } else {
                    stringResource(R.string.chat_voice_message)
                },
                color = textColor.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

