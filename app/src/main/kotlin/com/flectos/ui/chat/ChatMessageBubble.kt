package com.flectos.ui.chat

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.net.Uri
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Schedule
import com.flectos.domain.geo.Geohash
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.flectos.R
import com.flectos.util.ErroreUi
import com.flectos.ui.theme.FlectosBrand
import com.flectos.ui.theme.FlectosSemanticColors
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.flectos.data.local.entities.MessageEntity
import java.util.*

// ─── MessageBubble ────────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageBubble(
    message: MessageEntity,
    isOwn: Boolean,
    isSelected: Boolean,
    selectionMode: Boolean = false,
    isHighlighted: Boolean = false,
    isPinned: Boolean = false,
    highlightQuery: String = "",
    replyToSenderLabel: String? = null,
    onOpenReply: () -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDoubleClick: (() -> Unit)? = null,
    onReply: () -> Unit,
    onDecryptMedia: (suspend (MessageEntity) -> ByteArray)? = null,
    onExternalLinkClick: ((String) -> Unit)? = null,
    /** Solo per i propri messaggi ancora senza OK da un relay. */
    sendState: com.flectos.data.repository.SendState? = null,
    onRetry: () -> Unit = {},
) {
    val sentDescription = stringResource(R.string.chat_sent)
    val sendingDescription = stringResource(R.string.chat_sending)
    val bubbleColor = if (isOwn) MaterialTheme.colorScheme.primary
                     else MaterialTheme.colorScheme.surfaceVariant
    val textColor = if (isOwn) MaterialTheme.colorScheme.onPrimary
                   else MaterialTheme.colorScheme.onSurfaceVariant

    ChatBubbleGestureRow(
        isOwn = isOwn,
        isSelected = isSelected,
        isHighlighted = isHighlighted,
        onClick = onClick,
        onLongClick = onLongClick,
        onReply = onReply,
        swipeEnabled = !selectionMode,
        onDoubleClick = onDoubleClick,
    ) {
            val bubbleShape = RoundedCornerShape(
                topStart = 16.dp, topEnd = 16.dp,
                bottomStart = if (isOwn) 16.dp else 4.dp,
                bottomEnd = if (isOwn) 4.dp else 16.dp
            )
            Surface(
                shape = bubbleShape,
                // Bolle proprie: gradiente di brand (Surface non accetta un Brush,
                // quindi colore trasparente + background brush con la stessa shape).
                // Bolle ricevute: colore piatto surfaceVariant.
                color = if (isOwn) Color.Transparent else bubbleColor,
                modifier = Modifier
                    .widthIn(max = 280.dp)
                    .then(
                        if (isOwn) Modifier.background(FlectosBrand.gradient(), bubbleShape)
                        else Modifier
                    )
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    // Anteprima del messaggio a cui si risponde
                    if (message.replyToContent != null && replyToSenderLabel != null) {
                        ReplyQuote(message.replyToContent, replyToSenderLabel, isOwn, textColor, onOpenReply.takeIf { message.replyToId != null })
                    }

                    val linkColor = if (isOwn) textColor else MaterialTheme.colorScheme.primary
                    val annotated = remember(message.content, linkColor, onExternalLinkClick != null) {
                        message.content.annotateMarkdown(linkColor, onExternalLinkClick)
                    }
                    // Media E2EE (kind:15): scarica il ciphertext, verifica l'hash, decifra
                    // e renderizza dal blob locale. Consenso per i ricevuti, auto per i propri.
                    if (message.mediaKey != null && !message.mediaUrl.isNullOrBlank() && onDecryptMedia != null) {
                        DecryptedMediaContent(message, isOwn, textColor, onDecryptMedia, selectionMode = selectionMode)
                    }
                    // Media legacy in chiaro (mediaKey == null)
                    // Media: immagine
                    if (message.mediaType == "image" && !message.mediaUrl.isNullOrBlank() && message.mediaKey == null) {
                        val url = message.mediaUrl
                        val imageTitle = message.mediaName ?: stringResource(R.string.chat_image)
                        var showFullscreenLegacy by remember(message.id) { mutableStateOf(false) }
                        if (isOwn) {
                            AsyncImage(
                                model = url,
                                contentDescription = imageTitle,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = !selectionMode) { showFullscreenLegacy = true }
                                    .padding(bottom = 4.dp)
                            )
                        } else {
                            var showImage by remember(message.id) { mutableStateOf(false) }
                            if (showImage) {
                                AsyncImage(
                                    model = url,
                                    contentDescription = imageTitle,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable(enabled = !selectionMode) { showFullscreenLegacy = true }
                                        .padding(bottom = 4.dp)
                                )
                            } else {
                                TextButton(
                                    onClick = { showImage = true },
                                    modifier = Modifier.padding(bottom = 4.dp)
                                ) {
                                    Text(stringResource(R.string.chat_show_image), color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                        if (showFullscreenLegacy) {
                            FullscreenImageDialog(
                                model = url,
                                disableDiskCache = false,
                                title = imageTitle,
                                onSave = null,
                                onDismiss = { showFullscreenLegacy = false },
                            )
                        }
                    }
                    // Media: audio
                    if (message.mediaType == "audio" && !message.mediaUrl.isNullOrBlank() && message.mediaKey == null) {
                        val url = message.mediaUrl
                        if (isOwn) {
                            AudioPlayerBubble(url = url, textColor = textColor)
                        } else {
                            var showAudio by remember(message.id) { mutableStateOf(false) }
                            if (showAudio) {
                                AudioPlayerBubble(url = url, textColor = textColor)
                            } else {
                                TextButton(
                                    onClick = { showAudio = true },
                                    modifier = Modifier.padding(bottom = 4.dp)
                                ) {
                                    Text(stringResource(R.string.chat_play_audio), color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                    // Media: video o file generico
                    if ((message.mediaType == "video" || message.mediaType == "file") && !message.mediaUrl.isNullOrBlank() && message.mediaKey == null) {
                        val url = message.mediaUrl
                        val uriHandler = LocalUriHandler.current
                        val icon = if (message.mediaType == "video") "🎬" else "📎"
                        val label = if (message.mediaType == "video") stringResource(R.string.chat_video) else fileNameFromUrl(url)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isOwn) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                                    else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (url.startsWith("https://", ignoreCase = true)) {
                                        if (onExternalLinkClick != null) onExternalLinkClick(url)
                                        else runCatching { uriHandler.openUri(url) }
                                    }
                                }
                                .padding(bottom = 4.dp)
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(icon, style = MaterialTheme.typography.bodyMedium)
                                Text(label, color = textColor, style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f), maxLines = 1)
                                Text("↓", color = textColor.copy(alpha = 0.6f),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (message.content.isNotBlank()) {
                        // Posizione (geo: URI nel content) → card dedicata; altrimenti testo.
                        // Rileva anche i geo: URI in arrivo da client Nostr esterni.
                        if (Geohash.parseGeoUri(message.content) != null) {
                            LocationCard(message.content, isOwn, textColor)
                        } else {
                            val highlightedText = remember(annotated, highlightQuery, isOwn) {
                                highlightSearchQuery(annotated, highlightQuery, isOwn)
                            }
                            // Solo il testo è selezionabile fuori dalla modalità selezione:
                            // media, controlli e la bolla stessa restano fuori, per non
                            // degradare scroll, long-press e multi-selezione.
                            if (selectionMode) {
                                Text(
                                    text = highlightedText,
                                    color = textColor,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            } else {
                                SelectionContainer {
                                    Text(
                                        text = highlightedText,
                                        color = textColor,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.align(Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (isPinned) {
                            Icon(
                                Icons.Default.PushPin,
                                contentDescription = stringResource(R.string.chat_pin_banner_title),
                                tint = textColor.copy(alpha = 0.75f),
                                modifier = Modifier.size(12.dp),
                            )
                        }
                        Text(
                            formatMessageTime(message.createdAt),
                            color = textColor.copy(alpha = 0.75f),
                            style = MaterialTheme.typography.labelSmall
                        )
                        // Spunta "inviato": almeno un relay ha accettato il gift wrap per
                        // il destinatario (il messaggio non e' piu' nella coda di uscita).
                        // Prima compariva sempre, anche a relay irraggiungibili. Diverso
                        // dal ✓ verde di Nip05Line, che indica la verifica NIP-05.
                        if (isOwn) {
                            when (sendState) {
                                null -> Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = sentDescription,
                                    tint = textColor.copy(alpha = 0.75f),
                                    modifier = Modifier.size(13.dp),
                                )
                                com.flectos.data.repository.SendState.SENDING -> Icon(
                                    imageVector = Icons.Default.Schedule,
                                    contentDescription = sendingDescription,
                                    tint = textColor.copy(alpha = 0.75f),
                                    modifier = Modifier.size(13.dp),
                                )
                                com.flectos.data.repository.SendState.FAILED -> Text(
                                    stringResource(R.string.chat_send_failed_retry),
                                    color = textColor,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable(role = Role.Button, onClick = onRetry)
                                        .padding(horizontal = 2.dp)
                                )
                            }
                        }
                    }
                }
            }

        }
}

// ─── DateSeparator ────────────────────────────────────────────────────────────

// ─── UnreadSeparator ("N non letti") ────────────────────────────────────────────

@Composable
internal fun UnreadSeparator(count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
        )
        Text(
            text = stringResource(R.string.chat_unread_count, count),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
        )
    }
}

// ─── ForwardDialog ────────────────────────────────────────────────────────────

// ─── MessageInputBar ──────────────────────────────────────────────────────────

@Composable
internal fun MessageInputBar(
    text: String, onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onSendMedia: (bytes: ByteArray, mimeType: String, fileName: String) -> Unit,
    onPickAttachments: (List<Uri>) -> Unit,
    onPhotoCaptured: (ByteArray) -> Unit,
    onAttachmentError: (ErroreUi) -> Unit,
    onSendLocation: (String) -> Unit = {},
    sending: Boolean,
    uploading: Boolean,
    /** Si può INVIARE: falso durante invio/upload o in modalità selezione. */
    enabled: Boolean,
    /**
     * Si può DIGITARE. Separato da [enabled] di proposito: disabilitare il campo di
     * testo durante l'invio gli fa perdere il focus, e un campo disabilitato non lo
     * riprende — la tastiera si chiudeva a ogni messaggio, mentre nei gruppi (dove il
     * campo non viene mai disabilitato) restava aperta. Impedire di scrivere il
     * messaggio successivo mentre parte il precedente non serve a nulla.
     */
    typingEnabled: Boolean = true,
    replyTo: MessageEntity? = null,
    replyToSenderLabel: String? = null,
    onCancelReply: () -> Unit = {}
) {
    ChatComposerBar(
        isTextBlank = text.isBlank(),
        enabled = enabled,
        busy = sending || uploading,
        onSend = onSend,
        onSendMedia = onSendMedia,
        onPickAttachments = onPickAttachments,
        onPhotoCaptured = onPhotoCaptured,
        onAttachmentError = onAttachmentError,
        onSendLocation = onSendLocation,
        replyTo = replyTo,
        replyToSenderLabel = replyToSenderLabel,
        onCancelReply = onCancelReply,
    ) { focusRequester ->
        ChatComposerField(
            value = text,
            // Nessun cap di lunghezza (parità col web): un paste lungo non va
            // scartato. Il limite reale è NIP-44 (65535 byte) lato invio, non
            // qui sull'input.
            onValueChange = { onTextChange(it) },
            modifier = Modifier.weight(1f).focusRequester(focusRequester),
            enabled = typingEnabled,
            // Pill "filled" senza bordo: sfondo surfaceVariant, look di brand.
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                disabledBorderColor = Color.Transparent,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        )
    }
}

// ─── NIP-05 line ─────────────────────────────────────────────────────────────

/**
 * Mostra il nip05 sotto al nome con un indicatore visivo della verifica:
 *  - true  → verde + ✓ (mappatura .well-known confermata)
 *  - false → grigio + ✕ (server irraggiungibile o pubkey diversa)
 *  - null  → grigio chiaro (verifica in corso)
 *
 * Lo `_@` prefix è una convenzione NIP-05 per "il root del dominio": viene
 * nascosto al display per leggibilità, mostrando solo il dominio.
 */
@Composable
internal fun Nip05Line(nip05: String, verified: Boolean?) {
    val display = if (nip05.startsWith("_@")) nip05.removePrefix("_@") else nip05
    val color = when (verified) {
        true -> FlectosSemanticColors.successText()
        false, null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val statusCd = when (verified) {
        true -> stringResource(R.string.nip05_status_verified_cd, display)
        false -> stringResource(R.string.nip05_status_unverified_cd, display)
        null -> stringResource(R.string.nip05_status_verifying_cd, display)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = statusCd },
    ) {
        Text(
            display,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1
        )
        Spacer(Modifier.width(4.dp))
        when (verified) {
            true -> Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(13.dp).clearAndSetSemantics {},
            )
            false -> Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(13.dp).clearAndSetSemantics {},
            )
            null -> {
                val context = LocalContext.current
                val reducedMotion = remember(context) {
                    android.provider.Settings.Global.getFloat(
                        context.contentResolver,
                        android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                        1f,
                    ) == 0f
                }
                val nip05Alpha = if (reducedMotion) {
                    0.7f
                } else {
                    val nip05Pulse = rememberInfiniteTransition(label = "nip05_pulse")
                    nip05Pulse.animateFloat(
                        initialValue = 0.3f, targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            animation = tween(600, easing = FastOutSlowInEasing),
                            repeatMode = RepeatMode.Reverse
                        ),
                        label = "nip05_alpha"
                    ).value
                }
                Text(
                    "…",
                    style = MaterialTheme.typography.labelSmall,
                    color = color.copy(alpha = nip05Alpha),
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
    }
}

// ─── AudioPlayerBubble ────────────────────────────────────────────────────────

private fun fileNameFromUrl(url: String): String =
    try { url.substringAfterLast('/').substringBefore('?').ifBlank { "file" } }
    catch (_: Exception) { "file" }

// ─── Helpers ──────────────────────────────────────────────────────────────────

@Composable
internal fun MessageRequestBanner(
    onAccept: () -> Unit,
    onBlockAndDelete: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_request_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                text = stringResource(R.string.chat_request_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                OutlinedButton(onClick = onBlockAndDelete) {
                    Text(
                        stringResource(R.string.chat_request_block_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(onClick = onAccept) {
                    Text(stringResource(R.string.chat_request_accept))
                }
            }
        }
    }
}
