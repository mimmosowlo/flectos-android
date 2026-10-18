package com.flectos.ui.chat

import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import com.flectos.data.location.LocationProvider
import com.flectos.domain.geo.Geohash
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.flectos.R
import com.flectos.util.ErroreUi
import com.flectos.ui.calls.CallActions
import com.flectos.ui.theme.FlectosBrand
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.flectos.data.local.entities.MessageEntity
import com.flectos.ui.conversations.NicknameDialog
import com.flectos.ui.conversations.ProfileAvatar
import com.flectos.ui.profile.ProfileDialog
import com.flectos.domain.crypto.NpubUtils
import com.flectos.util.SafeMime
import java.io.File
import java.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ─── Modello lista chat (messaggi + separatori data) ─────────────────────────

private sealed interface ChatListItem {
    data class DateHeader(val date: String) : ChatListItem
    data class UnreadHeader(val count: Int) : ChatListItem
    data class MessageItem(val message: MessageEntity) : ChatListItem
}

// Costruisce la lista con i separatori data e — col principio "ultimo inviato" — il
// separatore "N non letti" subito prima del primo messaggio RICEVUTO dopo il confine
// (unreadBoundary = più recente tra ultima apertura e ultimo inviato). N = ricevuti
// dopo il confine, coerente col badge nella lista conversazioni.
private fun List<MessageEntity>.toChatListItems(
    unreadBoundary: Long,
    locale: Locale
): List<ChatListItem> {
    // Il formato lo decide il sistema per la lingua in uso (GLOSSARIO §4.4):
    // «5 marzo 2026» in italiano, «March 5, 2026» in inglese. Il pattern
    // `d MMMM yyyy` era italiano per costruzione, e in inglese avrebbe prodotto
    // comunque «March 5 2026» con l'ordine sbagliato.
    val formatter = java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG, locale)
    var lastDate = ""
    val unreadCount = if (unreadBoundary > 0L)
        count { !it.isOwn && it.createdAt > unreadBoundary } else 0
    var unreadHeaderAdded = false
    return buildList {
        for (msg in this@toChatListItems) {
            val date = formatter.format(Date(msg.createdAt * 1000))
            if (date != lastDate) {
                add(ChatListItem.DateHeader(date))
                lastDate = date
            }
            if (!unreadHeaderAdded && unreadCount > 0 && !msg.isOwn && msg.createdAt > unreadBoundary) {
                add(ChatListItem.UnreadHeader(unreadCount))
                unreadHeaderAdded = true
            }
            add(ChatListItem.MessageItem(msg))
        }
    }
}

// ─── ChatScreen ───────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(onBack: () -> Unit, viewModel: ChatViewModel = hiltViewModel()) {
    val messages by viewModel.messages.collectAsState()
    val sending by viewModel.sending.collectAsState()
    val sendError by viewModel.sendError.collectAsState()
    val uploading by viewModel.uploading.collectAsState()
    val uploadError by viewModel.uploadError.collectAsState()
    val nickname by viewModel.contactNickname.collectAsState()
    val contactProfile by viewModel.contactProfile.collectAsState()
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsState()
    val isContactBlocked by viewModel.isContactBlocked.collectAsState()
    val isContactSaved by viewModel.isContactSaved.collectAsState()
    val reactions by viewModel.reactions.collectAsState()
    val ephemeralSeconds by viewModel.ephemeralSeconds.collectAsState()
    val conversationsForForward by viewModel.conversationsForForward.collectAsState()

    // Ordine nomi UNICO (nickname → display_name → name → nip05 → npub): DisplayNameResolver.
    val title = com.flectos.domain.DisplayNameResolver.resolve(nickname, contactProfile, viewModel.contactPubkey)

    val listState = rememberLazyListState()
    var inputText by remember { mutableStateOf(viewModel.initialDraft) }
    var optimisticText by remember { mutableStateOf<String?>(null) }
    val replyTo by viewModel.replyTo.collectAsState()
    var selectedMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var deliveryFor by remember { mutableStateOf<MessageEntity?>(null) }
    var forwardContent by remember { mutableStateOf<String?>(null) }
    var showNicknameDialog by remember { mutableStateOf(false) }
    var showProfile by remember { mutableStateOf(false) }
    var reactingTo by remember { mutableStateOf<MessageEntity?>(null) }
    var deleteDialogFor by remember { mutableStateOf<MessageEntity?>(null) }
    var showTimerMenu by remember { mutableStateOf(false) }

    // Purge periodico dei messaggi effimeri scaduti mentre la chat è aperta.
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            viewModel.purgeExpired()
        }
    }
    var highlightedMessageId by remember { mutableStateOf<String?>(null) }

    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val firstUnreadTs by viewModel.firstUnreadTimestamp.collectAsState()
    // Confine del separatore "non letti": il più recente tra lo snapshot all'apertura
    // (max lastRead / ultimo inviato) e l'ultimo inviato CORRENTE. Così, se rispondi
    // mentre la chat è aperta, il confine avanza oltre i ricevuti e il separatore
    // sparisce — stesso comportamento del web (che si basa sull'ultimo isOwn).
    val unreadBoundary = remember(messages, firstUnreadTs) {
        val snapshot = firstUnreadTs ?: return@remember Long.MAX_VALUE // non ancora caricato
        val lastOwnTs = messages.lastOrNull { it.isOwn }?.createdAt ?: 0L
        maxOf(snapshot, lastOwnTs)
    }
    // La lingua entra fra le chiavi del `remember`: senza, cambiando lingua le
    // date gia' calcolate resterebbero nella lingua di prima.
    val locale = LocalConfiguration.current.locales[0]
    val chatItems = remember(messages, unreadBoundary, locale) {
        messages.toChatListItems(unreadBoundary, locale)
    }
    var initialScrollDone by remember { mutableStateOf(false) }

    // Primo scroll: al messaggio target dalla ricerca, o al primo non letto, o all'ultimo.
    // Settle 300ms prima di atterrare: in sessione nuova i messaggi arrivano a
    // blocchi dal DB locale + relay, e il primo run atterra su history parziale
    // con una boundary calcolata solo sui primi N messaggi. Se nel frattempo
    // arriva un altro blocco, il LaunchedEffect viene cancelato e il delay
    // ricomincia: l'utente atterra SOLO quando la history si è stabilizzata per
    // 300ms (parità concettuale col web: anche lì la prima landing aspetta che
    // `loading === false` prima di partire, e i messaggi successivi non
    // ri-ancorano perché `landedRef` blocca le run dopo la prima).
    LaunchedEffect(chatItems.size, firstUnreadTs) {
        if (initialScrollDone || chatItems.isEmpty() || firstUnreadTs == null) return@LaunchedEffect
        delay(300)
        if (initialScrollDone) return@LaunchedEffect

        val targetId = viewModel.scrollToMessageId
        val targetIdx = when {
            targetId != null -> chatItems.indexOfFirst {
                it is ChatListItem.MessageItem && it.message.id == targetId
            }.takeIf { it >= 0 }
            firstUnreadTs!! > 0L -> chatItems.indexOfFirst { item ->
                item is ChatListItem.MessageItem &&
                !item.message.isOwn &&
                item.message.createdAt > firstUnreadTs!!
            }.takeIf { it >= 0 }
            else -> null
        }
        listState.scrollToItem(targetIdx ?: (chatItems.size - 1))
        initialScrollDone = true
        if (targetId != null && targetIdx != null) {
            highlightedMessageId = targetId
            delay(1800)
            highlightedMessageId = null
        }
    }

    // Auto-scroll per nuovi messaggi: solo se l'utente è già in fondo
    // oppure ha appena inviato (optimisticText presente).
    LaunchedEffect(chatItems.size, optimisticText) {
        if (!initialScrollDone) return@LaunchedEffect
        val lastIndex = chatItems.size + (if (optimisticText != null) 1 else 0) - 1
        if (lastIndex < 0) return@LaunchedEffect
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        if (optimisticText != null || lastVisible >= lastIndex - 2) {
            listState.animateScrollToItem(lastIndex)
        }
    }

    LaunchedEffect(sending) { if (!sending) optimisticText = null }

    // Debounce 300ms: evita una scrittura su SavedStateHandle ad ogni carattere.
    LaunchedEffect(inputText) {
        delay(300)
        viewModel.saveDraft(inputText)
    }

    BackHandler(enabled = selectedMessage != null || replyTo != null) {
        when {
            selectedMessage != null -> selectedMessage = null
            else -> viewModel.setReplyTo(null)
        }
    }

    Scaffold(
        topBar = {
            if (selectedMessage != null) {
                // Barra di selezione
                TopAppBar(
                    title = { Text(stringResource(R.string.chat_selected_one)) },
                    navigationIcon = {
                        IconButton(onClick = { selectedMessage = null }) {
                            Icon(Icons.Default.Close, stringResource(R.string.chat_clear_selection))
                        }
                    },
                    actions = {
                        // Reazione: apre il picker emoji (solo se il messaggio ha un rumorId).
                        if (selectedMessage?.rumorId != null) {
                            IconButton(onClick = {
                                reactingTo = selectedMessage
                                selectedMessage = null
                            }) { Text("😊", style = MaterialTheme.typography.titleMedium) }
                        }
                        IconButton(onClick = {
                            // Per i messaggi media content è ""; usa mediaUrl come fallback
                            val textToCopy = selectedMessage!!.content.ifBlank {
                                selectedMessage!!.mediaUrl ?: ""
                            }
                            // Auto-clear clipboard dopo 30s: i listener di notifica
                            // potrebbero leggere il contenuto se restasse in memoria.
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText("flectos", textToCopy))
                                )
                                delay(30_000)
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("", "")))
                            }
                            selectedMessage = null
                        }) { Icon(Icons.Default.ContentCopy, stringResource(R.string.common_copy)) }

                        IconButton(onClick = {
                            forwardContent = selectedMessage!!.content
                            selectedMessage = null
                        }) { Icon(Icons.AutoMirrored.Filled.Forward, stringResource(R.string.common_forward)) }

                        IconButton(onClick = {
                            viewModel.setReplyTo(selectedMessage)
                            selectedMessage = null
                        }) { Icon(Icons.AutoMirrored.Filled.Reply, stringResource(R.string.common_reply)) }

                        IconButton(onClick = {
                            deliveryFor = selectedMessage
                            selectedMessage = null
                        }) { Icon(Icons.Default.Hub, stringResource(R.string.chat_delivery_details)) }

                        IconButton(onClick = {
                            val sel = selectedMessage!!
                            // Messaggio proprio con rumorId → scelta "per me" / "per tutti";
                            // altrimenti eliminazione locale diretta.
                            if (sel.isOwn && sel.rumorId != null) {
                                deleteDialogFor = sel
                            } else {
                                viewModel.deleteMessage(sel.id)
                            }
                            selectedMessage = null
                        }) {
                            Icon(Icons.Default.Delete, stringResource(R.string.common_delete),
                                tint = MaterialTheme.colorScheme.error)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                )
            } else {
                // Barra normale: avatar + nome + (eventuale) nip05 con check
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ProfileAvatar(
                                pubkey = viewModel.contactPubkey,
                                pictureUrl = contactProfile?.picture,
                                displayName = title,
                                size = 36.dp,
                                showExternalAvatars = showExternalAvatars,
                                onClick = { showProfile = true }
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(
                                    title,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                contactProfile?.nip05?.takeIf { it.isNotBlank() }?.let { nip05 ->
                                    Nip05Line(
                                        nip05 = nip05,
                                        verified = contactProfile?.nip05Verified
                                    )
                                }
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
                        }
                    },
                    actions = {
                        // Timer messaggi effimeri (NIP-40)
                        Box {
                            IconButton(onClick = { showTimerMenu = true }) {
                                Text(
                                    "⏲",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (ephemeralSeconds > 0) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            DropdownMenu(expanded = showTimerMenu, onDismissRequest = { showTimerMenu = false }) {
                                EPHEMERAL_OPTIONS.forEach { (label, secs) ->
                                    DropdownMenuItem(
                                        text = { Text((if (ephemeralSeconds == secs) "✓ " else "") + stringResource(label)) },
                                        onClick = { viewModel.setEphemeralTimer(secs); showTimerMenu = false }
                                    )
                                }
                            }
                        }
                        CallActions(peerPubkey = viewModel.contactPubkey)
                        IconButton(onClick = { showNicknameDialog = true }) {
                            Icon(Icons.Default.Edit, stringResource(R.string.chat_edit_nickname))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            }
        },
        bottomBar = {
            Column {
                if (selectedMessage != null) {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)) {
                        Box(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                stringResource(R.string.chat_selection_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                sendError?.let { error ->
                    Surface(color = MaterialTheme.colorScheme.errorContainer) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            Arrangement.SpaceBetween, Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Warning, contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(error.messaggio, error.dettaglio.orEmpty()),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = viewModel::clearError) { Text(stringResource(R.string.common_ok)) }
                        }
                    }
                }
                uploadError?.let { error ->
                    Surface(color = MaterialTheme.colorScheme.errorContainer) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            Arrangement.SpaceBetween, Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                stringResource(error.messaggio, error.dettaglio.orEmpty()),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = viewModel::clearUploadError) { Text(stringResource(R.string.common_ok)) }
                        }
                    }
                }
                MessageInputBar(
                    text = inputText,
                    onTextChange = { inputText = it },
                    onSend = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        optimisticText = inputText
                        viewModel.sendMessage(inputText, replyToMessage = replyTo)
                        inputText = ""
                    },
                    onSendMedia = { bytes, mimeType, fileName ->
                        viewModel.sendMedia(bytes, mimeType, fileName)
                    },
                    onSendLocation = { content ->
                        // La posizione è un normale messaggio DM (content = geo: URI):
                        // nessun tag "g", che su Flectos instraderebbe come msg di gruppo.
                        viewModel.sendMessage(content)
                    },
                    sending = sending,
                    uploading = uploading,
                    enabled = !sending && !uploading && selectedMessage == null,
                    // Si continua a poter scrivere mentre il messaggio precedente
                    // parte: si blocca solo in modalità selezione, dove la barra
                    // d'input non è il soggetto dell'interazione.
                    typingEnabled = selectedMessage == null,
                    replyTo = replyTo,
                    replyToSenderLabel = when {
                        replyTo?.isOwn == true -> stringResource(R.string.chat_you)
                        replyTo != null -> title
                        else -> null
                    },
                    onCancelReply = { viewModel.setReplyTo(null) }
                )
            }
        }
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(
                chatItems,
                key = { item ->
                    when (item) {
                        is ChatListItem.DateHeader -> "date_${item.date}"
                        is ChatListItem.UnreadHeader -> "unread_header"
                        is ChatListItem.MessageItem -> item.message.id
                    }
                }
            ) { item ->
                when (item) {
                    is ChatListItem.DateHeader -> DateSeparator(item.date)
                    is ChatListItem.UnreadHeader -> UnreadSeparator(item.count)
                    is ChatListItem.MessageItem -> {
                        val msg = item.message
                        val msgReactions = msg.rumorId?.let { reactions[it] }
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = if (msg.isOwn) Alignment.End else Alignment.Start
                        ) {
                            MessageBubble(
                                message = msg,
                                isOwn = msg.isOwn,
                                isSelected = selectedMessage?.id == msg.id,
                                isHighlighted = highlightedMessageId == msg.id,
                                replyToSenderLabel = when (msg.replyToIsOwn) {
                                    true -> stringResource(R.string.chat_you)
                                    false -> title
                                    null -> null
                                },
                                onClick = { if (selectedMessage != null) selectedMessage = null },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedMessage = msg
                                },
                                onReply = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    viewModel.setReplyTo(msg)
                                },
                                onDecryptMedia = { viewModel.decryptMediaBytes(it) }
                            )
                            if (!msgReactions.isNullOrEmpty()) {
                                ReactionRow(msgReactions.values.map { it.emoji })
                            }
                        }
                    }
                }
            }
            // Optimistic bubble: shown while the message is being sent
            optimisticText?.let { pendingText ->
                item(key = "optimistic") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                            modifier = Modifier.widthIn(max = 280.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    pendingText,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.5.dp,
                                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialog inoltro messaggio
    forwardContent?.let { content ->
        ForwardDialog(
            conversations = conversationsForForward,
            onDismiss = { forwardContent = null },
            onConfirm = { targetPubkey ->
                viewModel.forwardMessage(content, targetPubkey)
                forwardContent = null
            }
        )
    }

    // Dialog modifica nickname
    if (showNicknameDialog) {
        NicknameDialog(
            title = stringResource(R.string.chat_contact_nickname),
            currentNickname = nickname ?: "",
            onDismiss = { showNicknameDialog = false },
            onConfirm = { nick ->
                viewModel.setNickname(nick)
                showNicknameDialog = false
            }
        )
    }

    // Dialog profilo Nostr (click sull'avatar nell'header)
    if (showProfile) {
        ProfileDialog(
            pubkey = viewModel.contactPubkey,
            profile = contactProfile,
            nickname = nickname,
            showExternalAvatars = showExternalAvatars,
            onCopyNpub = {
                scope.launch {
                    clipboard.setClipEntry(
                        ClipEntry(ClipData.newPlainText("flectos", NpubUtils.npub(viewModel.contactPubkey)))
                    )
                }
            },
            selfPubkey = viewModel.myPublicKey,
            onCopySafetyNumber = { numero ->
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("flectos", numero)))
                }
            },
            onDismiss = { showProfile = false },
            isBlocked = isContactBlocked,
            onToggleBlock = { viewModel.toggleBlock() },
            isContact = isContactSaved,
            onToggleContact = { viewModel.toggleSaveContact() }
        )
    }

    // Picker emoji per reagire al messaggio selezionato
    reactingTo?.let { target ->
        AlertDialog(
            onDismissRequest = { reactingTo = null },
            confirmButton = {},
            title = { Text(stringResource(R.string.chat_react)) },
            text = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    QUICK_REACTIONS.forEach { emoji ->
                        Text(
                            emoji,
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    target.rumorId?.let { viewModel.sendReaction(it, emoji) }
                                    reactingTo = null
                                }
                                .padding(8.dp)
                        )
                    }
                }
            }
        )
    }

    // Dialog eliminazione di un messaggio proprio: per me (locale) o per tutti (kind:5)
    deliveryFor?.let { target ->
        // Le tracce arrivano DOPO la risposta dei relay, cioè spesso dopo l'apertura
        // del dialogo: si osserva lo StateFlow invece di leggere una volta sola.
        val traces by viewModel.deliveryTraces.collectAsState()
        DeliveryDetailsDialog(
            trace = viewModel.traceFor(target.id, traces),
            isOwn = target.isOwn,
            onDismiss = { deliveryFor = null }
        )
    }

    deleteDialogFor?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteDialogFor = null },
            title = { Text(stringResource(R.string.chat_delete_message)) },
            text = { Text(stringResource(R.string.chat_delete_for_everyone_body)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteForEveryone(target)
                    deleteDialogFor = null
                }) { Text(stringResource(R.string.chat_delete_for_everyone), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = {
                    viewModel.deleteMessage(target.id)
                    deleteDialogFor = null
                }) { Text(stringResource(R.string.chat_delete_for_me)) }
            }
        )
    }
}

// Emoji del picker rapido delle reazioni (parità web).
private val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

// Durate del timer messaggi effimeri (NIP-40). 0 = disattivato.
//
// L'etichetta e' una RISORSA e non una stringa: la lista e' costruita una volta
// sola, all'avvio del processo, e una frase risolta li' dentro resterebbe nella
// lingua di partenza per tutta la vita dell'app — cambiare lingua non la
// toccherebbe, perche' non c'e' nessuna ricomposizione che la rilegga.
private val EPHEMERAL_OPTIONS = listOf(
    R.string.chat_ephemeral_off to 0,
    R.string.chat_ephemeral_1h to 3600,
    R.string.chat_ephemeral_1d to 86400,
    R.string.chat_ephemeral_1w to 604800,
)

// Riga di pill delle reazioni sotto una bolla.
@Composable
private fun ReactionRow(emojis: List<String>) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        emojis.forEach { emoji ->
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(emoji, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// ─── MessageBubble ────────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: MessageEntity,
    isOwn: Boolean,
    isSelected: Boolean,
    isHighlighted: Boolean = false,
    replyToSenderLabel: String? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onReply: () -> Unit,
    onDecryptMedia: (suspend (MessageEntity) -> ByteArray)? = null
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val swipeThresholdPx = remember(density) { with(density) { 80.dp.toPx() } }

    // Stato per lo swipe-to-reply
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val snapAnim = remember { Animatable(0f) }
    var isSnapping by remember { mutableStateOf(false) }
    var replyFired by remember { mutableStateOf(false) }
    val visualOffset = if (isSnapping) snapAnim.value else dragOffset

    fun snapBack() {
        scope.launch {
            isSnapping = true
            snapAnim.snapTo(dragOffset)
            snapAnim.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
            dragOffset = 0f
            isSnapping = false
        }
    }

    val replyIconAlpha = (visualOffset / swipeThresholdPx).coerceIn(0f, 1f)

    val bubbleColor = if (isOwn) MaterialTheme.colorScheme.primary
                     else MaterialTheme.colorScheme.surfaceVariant
    val textColor = if (isOwn) MaterialTheme.colorScheme.onPrimary
                   else MaterialTheme.colorScheme.onSurfaceVariant

    val rowBackground by animateColorAsState(
        targetValue = when {
            isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
            isHighlighted -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = 400),
        label = "bubble_bg"
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        // Icona reply rivelata durante lo swipe (rimane fissa, la bubble scorre sopra)
        Icon(
            Icons.AutoMirrored.Filled.Reply,
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 12.dp)
                .size(24.dp)
                .alpha(replyIconAlpha),
            tint = MaterialTheme.colorScheme.primary
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(visualOffset.roundToInt(), 0) }
                .background(rowBackground)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { replyFired = false; isSnapping = false },
                        onDragEnd = { if (!replyFired) snapBack() },
                        onDragCancel = { snapBack() }
                    ) { change, delta ->
                        change.consume()
                        dragOffset = (dragOffset + delta).coerceIn(0f, swipeThresholdPx * 1.3f)
                        if (!replyFired && dragOffset >= swipeThresholdPx) {
                            replyFired = true
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onReply()
                            snapBack()
                        }
                    }
                }
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
            horizontalArrangement = if (isOwn) Arrangement.End else Arrangement.Start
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
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isOwn)
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            else
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .padding(6.dp)
                                    .height(IntrinsicSize.Min)
                            ) {
                                Box(
                                    Modifier
                                        .width(3.dp)
                                        .fillMaxHeight()
                                        .background(
                                            if (isOwn) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.6f)
                                            else MaterialTheme.colorScheme.primary,
                                            RoundedCornerShape(2.dp)
                                        )
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        replyToSenderLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isOwn) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                                                else MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        message.replyToContent.take(80),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = textColor.copy(alpha = 0.7f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    val linkColor = if (isOwn) textColor else MaterialTheme.colorScheme.primary
                    val annotated = remember(message.content, linkColor) {
                        message.content.annotateMarkdown(linkColor)
                    }
                    // Media E2EE (kind:15): scarica il ciphertext, verifica l'hash, decifra
                    // e renderizza dal blob locale. Consenso per i ricevuti, auto per i propri.
                    if (message.mediaKey != null && !message.mediaUrl.isNullOrBlank() && onDecryptMedia != null) {
                        DecryptedMediaContent(message, isOwn, textColor, onDecryptMedia)
                    }
                    // Media legacy in chiaro (mediaKey == null)
                    // Media: immagine
                    if (message.mediaType == "image" && !message.mediaUrl.isNullOrBlank() && message.mediaKey == null) {
                        val url = message.mediaUrl!!
                        val uriHandler = LocalUriHandler.current
                        if (isOwn) {
                            AsyncImage(
                                model = url,
                                contentDescription = stringResource(R.string.chat_image),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { uriHandler.openUri(url) }
                                    .padding(bottom = 4.dp)
                            )
                        } else {
                            var showImage by remember(message.id) { mutableStateOf(false) }
                            if (showImage) {
                                AsyncImage(
                                    model = url,
                                    contentDescription = stringResource(R.string.chat_image),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { uriHandler.openUri(url) }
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
                    }
                    // Media: audio
                    if (message.mediaType == "audio" && !message.mediaUrl.isNullOrBlank() && message.mediaKey == null) {
                        if (isOwn) {
                            AudioPlayerBubble(url = message.mediaUrl!!, textColor = textColor)
                        } else {
                            var showAudio by remember(message.id) { mutableStateOf(false) }
                            if (showAudio) {
                                AudioPlayerBubble(url = message.mediaUrl!!, textColor = textColor)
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
                        val url = message.mediaUrl!!
                        val uriHandler = LocalUriHandler.current
                        val icon = if (message.mediaType == "video") "🎬" else "📎"
                        val label = if (message.mediaType == "video") stringResource(R.string.chat_video) else fileNameFromUrl(url)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isOwn) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                                    else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { uriHandler.openUri(url) }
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
                            // Solo il testo è selezionabile: media, controlli e la bolla
                            // stessa restano fuori, per non degradare scroll e long-press.
                            SelectionContainer {
                                Text(annotated, color = textColor,
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.align(Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            formatMessageTime(message.createdAt),
                            color = textColor.copy(alpha = 0.75f),
                            style = MaterialTheme.typography.labelSmall
                        )
                        // Spunta "inviato": un messaggio proprio già persistito è stato
                        // accettato da almeno un relay (tornato via echo). Diverso dal ✓
                        // verde di Nip05Line, che indica la verifica NIP-05.
                        if (isOwn) {
                            Text(
                                "✓",
                                color = textColor.copy(alpha = 0.75f),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }
        }
    }
}

// ─── DateSeparator ────────────────────────────────────────────────────────────

@Composable
private fun DateSeparator(date: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)
        ) {
            Text(
                text = date,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ─── UnreadSeparator ("N non letti") ────────────────────────────────────────────

@Composable
private fun UnreadSeparator(count: Int) {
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

@Composable
private fun ForwardDialog(
    conversations: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_forward_to)) },
        text = {
            if (conversations.isEmpty()) {
                Text(
                    stringResource(R.string.chat_no_conversations),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                ) {
                    items(conversations) { (pubkey, name) ->
                        TextButton(
                            onClick = { onConfirm(pubkey) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(name, modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Start)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

// ─── MessageInputBar ──────────────────────────────────────────────────────────

@Composable
private fun ReplyPreviewBanner(senderLabel: String, previewText: String, onDismiss: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.9f)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .width(3.dp)
                    .height(36.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    senderLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    previewText.ifBlank { stringResource(R.string.chat_attachment) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(R.string.chat_cancel_reply),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f)
                )
            }
        }
    }
}

@Composable
private fun MessageInputBar(
    text: String, onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onSendMedia: (bytes: ByteArray, mimeType: String, fileName: String) -> Unit,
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            runCatching {
                val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
                val fileName = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else "upload"
                    } else "upload"
                } ?: "upload"
                val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                withContext(Dispatchers.Main) { onSendMedia(bytes, mimeType, fileName) }
            }
        }
    }

    var showLocationSheet by remember { mutableStateOf(false) }
    val locationPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants -> if (grants.values.any { it }) showLocationSheet = true }

    if (showLocationSheet) {
        LocationShareSheet(
            onDismiss = { showLocationSheet = false },
            onConfirm = onSendLocation
        )
    }

    Column {
        if (replyTo != null && replyToSenderLabel != null) {
            ReplyPreviewBanner(
                senderLabel = replyToSenderLabel,
                previewText = replyTo.content.ifBlank { replyTo.mediaUrl ?: "" },
                onDismiss = onCancelReply
            )
        }
        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            IconButton(
                onClick = { fileLauncher.launch(arrayOf("image/*", "video/*", "audio/*", "application/pdf", "text/plain", "application/zip")) },
                enabled = enabled,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(Icons.Default.AttachFile, stringResource(R.string.chat_attach_file),
                    tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                           else MaterialTheme.colorScheme.outline)
            }
            IconButton(
                onClick = {
                    if (LocationProvider.hasPermission(context)) showLocationSheet = true
                    else locationPermLauncher.launch(arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ))
                },
                enabled = enabled,
                modifier = Modifier.size(40.dp)
            ) {
                Text("📍")
            }
            OutlinedTextField(
                value = text,
                // Nessun cap di lunghezza (parità col web): un paste lungo non va
                // scartato. Il limite reale è NIP-44 (65535 byte) lato invio, non
                // qui sull'input.
                onValueChange = { onTextChange(it) },
                placeholder = { Text(stringResource(R.string.chat_input_placeholder)) },
                modifier = Modifier.weight(1f).focusRequester(focusRequester), enabled = typingEnabled,
                maxLines = 5, shape = RoundedCornerShape(24.dp),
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
            Spacer(Modifier.width(4.dp))
            VoiceRecorderButton(
                enabled = enabled,
                onRecordingComplete = { bytes, mimeType, fileName ->
                    onSendMedia(bytes, mimeType, fileName)
                }
            )
            Spacer(Modifier.width(4.dp))
            if (sending || uploading) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            } else {
                val canSend = text.isNotBlank() && enabled
                val sendShape = RoundedCornerShape(16.dp)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(sendShape)
                        .background(
                            if (canSend) FlectosBrand.gradient()
                            else androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.surfaceVariant)
                        )
                        .clickable(enabled = canSend) {
                            onSend()
                            // Il pulsante d'invio è focusable (clickable lo rende tale):
                            // toccarlo sposta il focus IME via, chiudendo la tastiera.
                            // requestFocus() da solo non sempre la riapre: serve anche
                            // show() esplicito sul controller.
                            focusRequester.requestFocus()
                            keyboardController?.show()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send, stringResource(R.string.common_send),
                        tint = if (canSend) FlectosBrand.onGradient()
                               else MaterialTheme.colorScheme.outline
                    )
                }
            }
        }
        } // Surface
    } // Column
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
private fun Nip05Line(nip05: String, verified: Boolean?) {
    val display = if (nip05.startsWith("_@")) nip05.removePrefix("_@") else nip05
    val color = when (verified) {
        true -> Color(0xFF22C55E)
        false -> MaterialTheme.colorScheme.outline
        null -> MaterialTheme.colorScheme.outline
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            display,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1
        )
        Spacer(Modifier.width(4.dp))
        when (verified) {
            true -> Text("✓", style = MaterialTheme.typography.labelSmall, color = color)
            false -> Text("✕", style = MaterialTheme.typography.labelSmall, color = color)
            null -> {
                val nip05Pulse = rememberInfiniteTransition(label = "nip05_pulse")
                val nip05Alpha by nip05Pulse.animateFloat(
                    initialValue = 0.3f, targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(600, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "nip05_alpha"
                )
                Text("…", style = MaterialTheme.typography.labelSmall, color = color.copy(alpha = nip05Alpha))
            }
        }
    }
}

// ─── Markdown parser ──────────────────────────────────────────────────────────

/**
 * Gestisce inline markdown e URL cliccabili all'interno di un AnnotatedString.Builder.
 * Ordine di priorità: URL → **grassetto** → *corsivo* → testo normale.
 * Gli asterischi dentro URL non vengono interpretati come markup.
 * I link sono annotati con LinkAnnotation.Url (Compose 1.7+) e si aprono
 * nel browser via LocalUriHandler senza bisogno di Intent espliciti.
 */
private fun AnnotatedString.Builder.appendInlineMarkdown(text: String, linkColor: Color) {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("https://", i) || text.startsWith("http://", i) -> {
                var end = i
                while (end < text.length && !text[end].isWhitespace()) end++
                val raw = text.substring(i, end)
                // Rimuovi punteggiatura finale che non fa parte dell'URL
                val url = raw.trimEnd('.', ',', '!', '?', ')', ']', ';', ':')
                val trailing = raw.substring(url.length)
                pushLink(LinkAnnotation.Url(
                    url,
                    TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
                ))
                append(url)
                pop()
                if (trailing.isNotEmpty()) append(trailing)
                i = end
            }
            i + 1 < text.length && text[i] == '*' && text[i + 1] == '*' -> {
                val end = text.indexOf("**", i + 2)
                val inner = if (end != -1) text.substring(i + 2, end) else null
                if (end != -1 && inner != null && !inner.contains("://")) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(inner) }
                    i = end + 2
                } else { append(text[i]); i++ }
            }
            text[i] == '*' -> {
                val end = text.indexOf('*', i + 1)
                val inner = if (end != -1) text.substring(i + 1, end) else null
                if (end != -1 && inner != null && !inner.contains("://") && !inner.contains(' ')) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(inner) }
                    i = end + 1
                } else { append(text[i]); i++ }
            }
            else -> { append(text[i]); i++ }
        }
    }
}

/**
 * Converte una stringa con markdown minimo in AnnotatedString per Compose.
 * Supporta: `# Titolo`, `## Titolo 2`, `### Titolo 3` (grassetto + dimensione),
 * `**grassetto**`, `*corsivo*`, URL http/https cliccabili.
 */
private fun String.annotateMarkdown(linkColor: Color): AnnotatedString = buildAnnotatedString {
    lines().forEachIndexed { idx, line ->
        if (idx > 0) append('\n')
        val hashes = line.length - line.trimStart('#').length
        if (hashes in 1..3 && hashes < line.length && line[hashes] == ' ') {
            val headingSize = (18 - (hashes - 1) * 2).sp
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = headingSize)) {
                appendInlineMarkdown(line.substring(hashes + 1), linkColor)
            }
        } else {
            appendInlineMarkdown(line, linkColor)
        }
    }
}

// ─── VoiceRecorderButton ──────────────────────────────────────────────────────

@Composable
private fun VoiceRecorderButton(
    enabled: Boolean,
    onRecordingComplete: (ByteArray, String, String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isRecording by remember { mutableStateOf(false) }
    val recorderRef = remember { mutableStateOf<MediaRecorder?>(null) }
    val tempFile = remember { mutableStateOf<File?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) return@rememberLauncherForActivityResult
        startAudioRecording(context, recorderRef, tempFile)
        isRecording = true
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { recorderRef.value?.release() }
            recorderRef.value = null
        }
    }

    IconButton(
        onClick = {
            if (isRecording) {
                runCatching { recorderRef.value?.stop() }
                runCatching { recorderRef.value?.release() }
                recorderRef.value = null
                isRecording = false
                val file = tempFile.value
                if (file != null && file.exists() && file.length() > 0) {
                    val mimeType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "audio/mp4" else "audio/3gpp"
                    val ext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "mp4" else "3gp"
                    // readBytes su IO per non bloccare il main thread con file da MB
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            val bytes = file.readBytes()
                            file.delete()
                            withContext(Dispatchers.Main) {
                                onRecordingComplete(bytes, mimeType, "voice-${System.currentTimeMillis()}.$ext")
                            }
                        }
                    }
                }
            } else {
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    startAudioRecording(context, recorderRef, tempFile)
                    isRecording = true
                } else {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        },
        enabled = enabled,
        modifier = Modifier.size(40.dp)
    ) {
        Icon(
            if (isRecording) Icons.Default.MicOff else Icons.Default.Mic,
            contentDescription = if (isRecording) stringResource(R.string.chat_stop_recording)
                else stringResource(R.string.chat_start_recording),
            tint = if (isRecording) MaterialTheme.colorScheme.error
                   else if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                   else MaterialTheme.colorScheme.outline
        )
    }
}

private fun startAudioRecording(
    context: android.content.Context,
    recorderRef: androidx.compose.runtime.MutableState<MediaRecorder?>,
    tempFileRef: androidx.compose.runtime.MutableState<File?>
) {
    // Rilascia eventuale recorder precedente per evitare leak del microfono
    runCatching { recorderRef.value?.stop() }
    runCatching { recorderRef.value?.release() }
    recorderRef.value = null

    val file = File(context.cacheDir, "voice_${System.currentTimeMillis()}.tmp")
    tempFileRef.value = file
    val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        MediaRecorder(context)
    } else {
        @Suppress("DEPRECATION")
        MediaRecorder()
    }
    recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
    recorder.setOutputFormat(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaRecorder.OutputFormat.MPEG_4 else MediaRecorder.OutputFormat.THREE_GPP)
    recorder.setAudioEncoder(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaRecorder.AudioEncoder.AAC else MediaRecorder.AudioEncoder.AMR_NB)
    recorder.setOutputFile(file.absolutePath)
    recorder.prepare()
    recorder.start()
    recorderRef.value = recorder
}

// ─── AudioPlayerBubble ────────────────────────────────────────────────────────

private fun fileNameFromUrl(url: String): String =
    try { url.substringAfterLast('/').substringBefore('?').ifBlank { "file" } }
    catch (_: Exception) { "file" }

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
    var errore by remember(message.id) { mutableStateOf<ErroreUi?>(null) }
    var loading by remember(message.id) { mutableStateOf(false) }

    LaunchedEffect(message.id, consented) {
        if (!consented || bytes != null) return@LaunchedEffect
        loading = true; errore = null
        try {
            bytes = onDecryptMedia(message)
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
        erroreCorrente != null -> Text(
            "⚠️ " + (erroreCorrente.dettaglio ?: stringResource(erroreCorrente.messaggio)),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp)
        )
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
        loading || bytes == null -> Text(
            "🔐 " + stringResource(R.string.chat_decrypting),
            color = textColor.copy(alpha = 0.7f),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        else -> {
            val data = bytes!!
            // Scriviamo il blob decifrato in un file di cache e passiamo il File ai
            // renderer: Coil supporta il model File, MediaPlayer un path locale.
            // Evita di dipendere dal supporto (incerto) di Coil per il ByteArray grezzo.
            val ext = when (message.mediaType) { "image" -> "img"; "audio" -> "m4a"; "video" -> "mp4"; else -> "bin" }
            val path = remember(message.id) { writeEncryptedMediaCache(context, message.id, data, ext) }
            when {
                path == null -> Text(
                    "⚠️ " + stringResource(R.string.chat_media_unavailable),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
                message.mediaType == "image" -> AsyncImage(
                    model = java.io.File(path),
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
                                color = textColor,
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

@Composable
private fun AudioPlayerBubble(url: String, textColor: Color) {
    var isPlaying by remember(url) { mutableStateOf(false) }
    var isLoading by remember(url) { mutableStateOf(false) }
    var isPrepared by remember(url) { mutableStateOf(false) }

    val player = remember(url) { MediaPlayer() }

    DisposableEffect(url) {
        player.setOnPreparedListener {
            isPrepared = true; isLoading = false; isPlaying = true; it.start()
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
                        isPrepared -> { player.start(); isPlaying = true }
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
    }
}

// ─── Helpers ──────────────────────────────────────────────────────────────────

@Composable
private fun formatMessageTime(epochSeconds: Long): String {
    // 24 ore in italiano, 12 con AM/PM in inglese americano: e' la differenza che
    // il GLOSSARIO §4.4 mette in tabella, e a decidere e' il sistema.
    val locale = LocalConfiguration.current.locales[0]
    return java.text.DateFormat
        .getTimeInstance(java.text.DateFormat.SHORT, locale)
        .format(Date(epochSeconds * 1000))
}
