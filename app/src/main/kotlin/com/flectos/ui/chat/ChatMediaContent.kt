package com.flectos.ui.chat

import android.content.Intent
import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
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
import kotlinx.coroutines.withContext

/**
 * Rendering dei media E2EE (kind:15). Scarica il ciphertext, verifica l'hash e
 * decifra tramite [onDecryptMedia]; per i ricevuti serve il consenso dell'utente
 * (niente fetch automatico → niente leak di IP/orario al server), automatico per
 * i propri. Immagine → Coil da file; audio → file di cache + player; video/file →
 * apertura esterna via FileProvider.
 */
@Composable
internal fun DecryptedMediaContent(
    message: MessageEntity,
    isOwn: Boolean,
    textColor: Color,
    onDecryptMedia: suspend (MessageEntity) -> ByteArray
) {
    val context = LocalContext.current
    val stringResources = LocalResources.current
    var consented by remember(message.id) { mutableStateOf(isOwn) }
    var bytes by remember(message.id) { mutableStateOf<ByteArray?>(null) }
    var cachedPath by remember(message.id) { mutableStateOf<String?>(null) }
    var errore by remember(message.id) { mutableStateOf<ErroreUi?>(null) }
    var loading by remember(message.id) { mutableStateOf(false) }
    var retryTick by remember(message.id) { mutableIntStateOf(0) }

    LaunchedEffect(message.id, consented, retryTick) {
        if (!consented || cachedPath != null) return@LaunchedEffect
        loading = true; errore = null
        try {
            val decrypted = bytes ?: onDecryptMedia(message).also { bytes = it }
            val ext = when (message.mediaType) { "image" -> "img"; "audio" -> "m4a"; "video" -> "mp4"; else -> "bin" }
            // Scrittura su file di cache fuori dal Main thread (A-UX-8).
            cachedPath = withContext(Dispatchers.IO) {
                writeEncryptedMediaCache(context, message.id, decrypted, ext)
            }
        } catch (e: Throwable) {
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
                onClick = { retryTick++ },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(stringResource(R.string.common_retry), style = MaterialTheme.typography.labelMedium)
            }
        }
        !consented -> {
            val label = when (message.mediaType) {
                "image" -> stringResource(R.string.chat_load_image)
                "audio" -> stringResource(R.string.chat_play_audio)
                "video" -> stringResource(R.string.chat_load_video)
                else -> stringResource(R.string.chat_download_attachment)
            }
            TextButton(onClick = { consented = true }, modifier = Modifier.padding(bottom = 4.dp)) {
                Text(
                    "🔐 " + stringResource(R.string.chat_encrypted_label, label),
                    color = MaterialTheme.colorScheme.primary
                )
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
                message.mediaType == "image" -> AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(java.io.File(path))
                        // Non duplicare su disk cache Coil un'immagine E2EE già decifrata.
                        .diskCachePolicy(CachePolicy.DISABLED)
                        .build(),
                    contentDescription = stringResource(R.string.chat_image),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .padding(bottom = 4.dp)
                )
                message.mediaType == "audio" -> AudioPlayerBubble(url = path, textColor = textColor)
                else -> {
                    // Video/file: apri il blob decifrato con un'app esterna via FileProvider.
                    val icon = if (message.mediaType == "video") "🎬" else "📎"
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                runCatching {
                                    val uri = FileProvider.getUriForFile(
                                        context, "${context.packageName}.fileprovider", java.io.File(path)
                                    )
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        // SECURITY: `message.mediaMime` viene dal tag `file-type`
                                        // del rumor kind:15 (unsigned dentro il gift wrap
                                        // NIP-59 — input dell'attaccante). SafeMime.sanitize
                                        // riduce tutto ciò che è "attivo" (svg/html/xml/js…)
                                        // a `application/octet-stream`, inerte. Vedi SafeMime
                                        // per il razionale e gli insiemi consentiti.
                                        setDataAndType(uri, SafeMime.sanitize(message.mediaMime))
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(
                                        Intent.createChooser(
                                            intent,
                                            // `getString` e non `stringResource`: qui siamo
                                            // dentro un `clickable`, che non e' un contesto
                                            // di composizione.
                                            stringResources.getString(R.string.chat_open_with)
                                        )
                                    )
                                }
                            }
                            .padding(bottom = 4.dp)
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(icon)
                            Text(
                                if (message.mediaType == "video") stringResource(R.string.chat_open_video)
                                else stringResource(R.string.chat_open_attachment),
                                // Il testo sta sulla superficie `surfaceVariant` di
                                // questo riquadro, non sulla bolla: col colore della
                                // bolla (bianco sui messaggi propri) in tema chiaro
                                // scendeva a 1,2:1 (audit 2026-12-05, A-UX-5).
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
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
        val dir = java.io.File(context.cacheDir, "enc_media").apply { mkdirs() }
        val safeId = id.filter { it.isLetterOrDigit() }.take(40).ifEmpty { "media" }
        val f = java.io.File(dir, "$safeId.$ext")
        f.writeBytes(bytes)
        f.absolutePath
    } catch (_: Exception) { null }

private val AUDIO_SPEEDS = floatArrayOf(1.0f, 1.5f, 2.0f)

private fun formatSpeed(speed: Float): String =
    if (speed == 1.5f) "1.5×" else "${speed.toInt()}×"

@Composable
internal fun AudioPlayerBubble(url: String, textColor: Color) {
    var isPlaying by remember(url) { mutableStateOf(false) }
    var isLoading by remember(url) { mutableStateOf(false) }
    var isPrepared by remember(url) { mutableStateOf(false) }
    var speedIdx by remember(url) { mutableIntStateOf(0) }
    val speed = AUDIO_SPEEDS[speedIdx]

    val player = remember(url) { MediaPlayer() }

    DisposableEffect(url) {
        player.setOnPreparedListener {
            isPrepared = true; isLoading = false; isPlaying = true
            runCatching { it.playbackParams = it.playbackParams.setSpeed(AUDIO_SPEEDS[speedIdx]) }
            it.start()
        }
        player.setOnCompletionListener { isPlaying = false }
        player.setOnErrorListener { _, _, _ ->
            isLoading = false; isPlaying = false; isPrepared = false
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

    Row(
        modifier = Modifier.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (isLoading) {
            CircularProgressIndicator(Modifier.size(24.dp), color = textColor, strokeWidth = 2.dp)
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
        Icon(Icons.Default.Mic, null, tint = textColor.copy(alpha = 0.7f), modifier = Modifier.size(14.dp))
        Text(stringResource(R.string.chat_voice_message), color = textColor.copy(alpha = 0.85f),
            style = MaterialTheme.typography.bodySmall)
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
}

