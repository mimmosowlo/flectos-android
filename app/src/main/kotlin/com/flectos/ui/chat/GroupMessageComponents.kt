package com.flectos.ui.chat

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.flectos.R
import com.flectos.ui.theme.FlectosBrand
import com.flectos.util.ErroreUi
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flectos.data.local.entities.MessageEntity
import com.flectos.domain.chat.MentionCandidate
import com.flectos.domain.chat.MentionPolicy
import com.flectos.domain.geo.Geohash
import androidx.compose.foundation.clickable
import java.util.*

// ─── GroupMessageBubble ───────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GroupMessageBubble(
    message: MessageEntity,
    isOwn: Boolean,
    senderLabel: String,
    isSelected: Boolean,
    selectionMode: Boolean = false,
    mentionNames: List<String> = emptyList(),
    isHighlighted: Boolean = false,
    isPinned: Boolean = false,
    highlightQuery: String = "",
    replyToSenderLabel: String? = null,
    onOpenReply: () -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDoubleClick: (() -> Unit)? = null,
    onReply: () -> Unit,
    onSenderClick: (() -> Unit)? = null,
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
    val textColor = if (isOwn) FlectosBrand.onGradient()
                   else MaterialTheme.colorScheme.onSurfaceVariant
    val mentionColor = if (isOwn) textColor else MaterialTheme.colorScheme.primary
    val mentionBg = if (isOwn) Color.White.copy(alpha = 0.22f)
                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isOwn) Alignment.End else Alignment.Start
    ) {
        // Nome mittente sopra la bolla (solo per messaggi altrui)
        if (!isOwn) {
            Text(
                senderLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .then(if (onSenderClick != null) Modifier.clickable(onClick = onSenderClick) else Modifier)
                    .padding(start = 4.dp, bottom = 2.dp)
            )
        }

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
                    color = if (isOwn) Color.Transparent else bubbleColor,
                    border = if (isOwn) null else BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .widthIn(max = 280.dp)
                        .then(
                            if (isOwn) Modifier.background(FlectosBrand.gradient(), bubbleShape)
                            else Modifier
                        )
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        // Anteprima risposta
                        // La citazione si mostra anche quando il suo autore non è
                        // fra i messaggi caricati: si dice "un membro" invece di
                        // farla sparire o di dare il nome di qualcun altro (A-UX-4).
                        if (message.replyToContent != null && message.replyToIsOwn != null) {
                            ReplyQuote(
                                message.replyToContent,
                                replyToSenderLabel ?: stringResource(R.string.group_reply_unknown_author),
                                isOwn, textColor, onOpenReply.takeIf { message.replyToId != null },
                            )
                        }

                        // Media E2EE (kind:15 Tipo A / envelope 1060 Tipo B): decrypt
                        // on-demand e render dal blob locale (consenso per i ricevuti).
                        if (message.mediaKey != null && !message.mediaUrl.isNullOrBlank() && onDecryptMedia != null) {
                            DecryptedMediaContent(message, isOwn, textColor, onDecryptMedia, selectionMode = selectionMode)
                        }

                        if (message.content.isNotBlank()) {
                            if (Geohash.parseGeoUri(message.content) != null) {
                                LocationCard(message.content, isOwn, textColor)
                            } else {
                                val linkColor = if (isOwn) textColor else MaterialTheme.colorScheme.primary
                                val formatted = remember(message.content, linkColor, mentionNames, mentionColor, mentionBg, onExternalLinkClick != null) {
                                    message.content
                                        .annotateMarkdown(linkColor, onExternalLinkClick)
                                        .highlightMentions(mentionNames, mentionColor, mentionBg)
                                }
                                val highlightedText = remember(formatted, highlightQuery, isOwn) {
                                    highlightSearchQuery(formatted, highlightQuery, isOwn)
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
                            // Come nella chat 1:1: la spunta solo quando un relay ha
                            // accettato ogni evento del messaggio (vedi OutboxRepository).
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
}

// ─── GroupDateSeparator ───────────────────────────────────────────────────────

// ─── GroupMessageInputBar ─────────────────────────────────────────────────────

@Composable
internal fun GroupMessageInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    enabled: Boolean,
    busy: Boolean = false,
    mentionCandidates: List<MentionCandidate> = emptyList(),
    onSendMedia: (bytes: ByteArray, mimeType: String, fileName: String) -> Unit = { _, _, _ -> },
    onPickAttachments: (List<android.net.Uri>) -> Unit = {},
    onPhotoCaptured: (ByteArray) -> Unit = {},
    onAttachmentError: (ErroreUi) -> Unit,
    onSendLocation: (String) -> Unit = {},
    replyTo: MessageEntity? = null,
    replyToSenderLabel: String? = null,
    onCancelReply: () -> Unit = {}
) {
    var textFieldValue by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    LaunchedEffect(text) {
        if (text != textFieldValue.text) {
            textFieldValue = TextFieldValue(text, TextRange(text.length))
        }
    }
    val activeMention = remember(textFieldValue, mentionCandidates) {
        if (mentionCandidates.isEmpty()) null
        else MentionPolicy.findActiveQuery(textFieldValue.text, textFieldValue.selection.end)
    }
    val filteredMentions = remember(mentionCandidates, activeMention) {
        activeMention?.let { MentionPolicy.filterCandidates(mentionCandidates, it.query) }.orEmpty()
    }
    val mentionsDescription = stringResource(R.string.chat_mentions_title)
    ChatComposerBar(
        isTextBlank = text.isBlank(),
        enabled = enabled,
        busy = busy,
        onSend = onSend,
        onSendMedia = onSendMedia,
        onPickAttachments = onPickAttachments,
        onPhotoCaptured = onPhotoCaptured,
        onAttachmentError = onAttachmentError,
        onSendLocation = onSendLocation,
        replyTo = replyTo,
        replyToSenderLabel = replyToSenderLabel,
        onCancelReply = onCancelReply,
        aboveReplyContent = {
            if (enabled && filteredMentions.isNotEmpty() && activeMention != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 4.dp,
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = mentionsDescription },
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        filteredMentions.forEach { candidate ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val applied = MentionPolicy.applySelection(
                                            textFieldValue.text,
                                            activeMention,
                                            candidate.name,
                                        )
                                        textFieldValue = TextFieldValue(applied.text, TextRange(applied.cursor))
                                        onTextChange(applied.text)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "@",
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = candidate.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
    ) { focusRequester ->
        ChatComposerField(
            value = textFieldValue,
            onValueChange = { next ->
                textFieldValue = next
                onTextChange(next.text)
            },
            modifier = Modifier.weight(1f).focusRequester(focusRequester),
            enabled = enabled,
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

// ─── Helper ───────────────────────────────────────────────────────────────────

/**
 * Sostituisce la barra di scrittura quando siamo stati rimossi dal gruppo.
 *
 * Prende il posto dell'input invece di limitarsi a disabilitarlo: un campo grigio
 * non spiega NIENTE, ed era proprio l'ambiguita' da togliere - prima il messaggio
 * partiva, gli altri lo scartavano in silenzio e qui non compariva alcun errore.
 */
@Composable
internal fun RemovedFromGroupBar() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("\u26A0")
            Text(
                stringResource(R.string.group_not_member_anymore),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * FL-03: avviso NON bloccante per un gruppo nato dall'invito di uno SCONOSCIUTO e
 * non ancora confermato.
 *
 * Sta SOPRA l'input e non al suo posto: la chat resta usabile (i messaggi arrivano
 * lo stesso), l'avviso chiede solo se dare autorita' alla lista membri dichiarata
 * dal payload. Finche' non si conferma, nessuno degli admin dichiarati puo'
 * riscrivere il roster: e' questo che rende inutile il "secondo group_invite" con
 * cui si aggirava il vecchio fix F3. Chi non conferma non perde nulla; chi conferma
 * abilita gli admin veri.
 *
 * Niente `navigationBarsPadding` qui: sotto c'e' sempre l'input, che ha gia' la sua.
 */
@Composable
internal fun UnconfirmedGroupBar(
    onConfirm: () -> Unit,
    onLeave: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("\u26A0")
                Text(
                    stringResource(R.string.group_unconfirmed_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Text(
                stringResource(R.string.group_unconfirmed_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onConfirm) {
                    Text(stringResource(R.string.group_unconfirmed_confirm))
                }
                TextButton(onClick = onLeave) {
                    Text(stringResource(R.string.group_unconfirmed_leave))
                }
            }
        }
    }
}
