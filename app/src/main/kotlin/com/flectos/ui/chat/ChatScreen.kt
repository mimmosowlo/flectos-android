package com.flectos.ui.chat

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Bookmark
import com.flectos.data.location.LocationProvider
import com.flectos.domain.geo.Geohash
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.flectos.R
import com.flectos.util.ErroreUi
import com.flectos.ui.calls.CallActions
import com.flectos.ui.calls.rememberCallStarter
import com.flectos.ui.theme.FlectosBrand
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.flectos.data.local.entities.MessageEntity
import com.flectos.ui.conversations.NicknameDialog
import com.flectos.ui.conversations.ProfileAvatar
import com.flectos.ui.conversations.SavedMessagesAvatar
import com.flectos.ui.navigation.IncomingShare
import com.flectos.util.AttachmentTooLargeException
import com.flectos.ui.profile.ProfileDialog
import com.flectos.domain.crypto.NpubUtils
import java.io.File
import java.util.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ─── ChatScreen ───────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(onBack: () -> Unit, viewModel: ChatViewModel = hiltViewModel()) {
    val history by viewModel.history.collectAsState()
    val messages = history.messages
    val historyMissing by viewModel.historyMissing.collectAsState()
    HistoryMissingToast(historyMissing, viewModel::dismissHistoryMissing)
    val sending by viewModel.sending.collectAsState()
    val sendError by viewModel.sendError.collectAsState()
    val uploading by viewModel.uploading.collectAsState()
    val uploadProgress by viewModel.uploadProgress.collectAsState()
    val uploadError by viewModel.uploadError.collectAsState()
    val nickname by viewModel.contactNickname.collectAsState()
    val contactProfile by viewModel.contactProfile.collectAsState()
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsState()
    val compressPhotos by viewModel.compressPhotos.collectAsState()
    var pendingAttachment by remember { mutableStateOf<SelectedAttachment?>(null) }
    var showMediaGallery by remember { mutableStateOf(false) }
    var showInChatSearch by remember { mutableStateOf(false) }
    var inChatSearchQuery by remember { mutableStateOf("") }
    val isContactBlocked by viewModel.isContactBlocked.collectAsState()
    val isContactVerified by viewModel.isContactVerified.collectAsState()
    val isContactSaved by viewModel.isContactSaved.collectAsState()
    val reactions by viewModel.reactions.collectAsState()
    val sendStates by viewModel.sendStates.collectAsState()
    val ephemeralSeconds by viewModel.ephemeralSeconds.collectAsState()
    val callHistory by viewModel.callHistory.collectAsState()
    val conversationsForForward by viewModel.conversationsForForward.collectAsState()

    val isSelfChat = viewModel.myPublicKey != null && viewModel.contactPubkey == viewModel.myPublicKey
    val savedMessagesTitle = stringResource(R.string.saved_messages_title)
    // Ordine nomi UNICO (nickname → display_name → name → nip05 → npub): DisplayNameResolver.
    val title = if (isSelfChat) savedMessagesTitle
    else com.flectos.domain.DisplayNameResolver.resolve(nickname, contactProfile, viewModel.contactPubkey)

    val listState = rememberLazyListState()
    var inputText by remember { mutableStateOf(viewModel.initialDraft) }
    var optimisticText by remember { mutableStateOf<String?>(null) }
    val replyTo by viewModel.replyTo.collectAsState()
    var selectedMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var deliveryFor by remember { mutableStateOf<MessageEntity?>(null) }
    var forwardContent by remember { mutableStateOf<MessageEntity?>(null) }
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
    val rawStartCall = rememberCallStarter(viewModel.contactPubkey)
    val startCall = if (isSelfChat) null else rawStartCall

    // Contenuto condiviso da un'altra app (Share Target): il testo compila il composer
    // così l'utente lo rilegge prima di inviare; un file già confermato nel selettore
    // viene letto con tetto rigido e cifrato/inviato subito.
    val pendingShare by IncomingShare.pendingForChat.collectAsState()
    LaunchedEffect(pendingShare, viewModel.contactPubkey) {
        val payload = IncomingShare.consumeForChat(viewModel.contactPubkey) ?: return@LaunchedEffect
        when (payload) {
            is IncomingShare.SharedPayload.Text -> {
                inputText = if (inputText.isBlank()) payload.text else "$inputText\n${payload.text}"
            }
            is IncomingShare.SharedPayload.File -> {
                try {
                    val selected = readAttachmentFromUri(
                        resolver = context.contentResolver,
                        uri = payload.uri,
                        fallbackMime = payload.mimeType,
                        fallbackName = payload.displayName,
                    )
                    pendingAttachment = selected
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: AttachmentTooLargeException) {
                    viewModel.reportAttachmentError(ErroreUi(R.string.chat_attachment_too_large))
                } catch (_: Exception) {
                    viewModel.reportAttachmentError(ErroreUi(R.string.chat_attachment_read_failed))
                }
            }
        }
    }

    val firstUnreadTs by viewModel.firstUnreadTimestamp.collectAsState()
    // Confine del separatore "non letti": il più recente tra lo snapshot all'apertura
    // (max lastRead / ultimo inviato) e l'ultimo inviato CORRENTE. Così, se rispondi
    // mentre la chat è aperta, il confine avanza oltre i ricevuti e il separatore
    // sparisce — stesso comportamento del web (che si basa sull'ultimo isOwn).
    val unreadBoundary = remember(history.lastSent, firstUnreadTs) {
        val snapshot = firstUnreadTs ?: return@remember Long.MAX_VALUE // non ancora caricato
        maxOf(snapshot, history.lastSent)
    }
    // La lingua entra fra le chiavi del `remember`: senza, cambiando lingua le
    // date gia' calcolate resterebbero nella lingua di prima.
    val locale = LocalConfiguration.current.locales[0]
    val chatItems = remember(messages, callHistory, history.hasOlder, unreadBoundary, history.unreadCount, history.firstUnreadId, locale) {
        messages.toHistoryListItems(
            unreadCount = history.unreadCount,
            firstUnreadId = history.firstUnreadId,
            locale = locale,
            unreadBoundary = unreadBoundary,
            calls = callHistory,
            hasOlderMessages = history.hasOlder,
        )
    }
    HistoryListScroll(
        history, listState, chatItems.size + if (optimisticText != null) 1 else 0,
        optimisticText != null,
        indexOfMessage = { id -> chatItems.indexOfFirst {
            it is ChatHistoryListItem.MessageItem && it.message.id == id
        }.takeIf { it >= 0 }?.plus(1) },
        onPauseFollowing = viewModel::pauseHistoryFollowing,
        onHighlight = { highlightedMessageId = it },
        onExtendOlder = viewModel::extendOlderMessages,
        onExtendNewer = viewModel::extendNewerMessages,
        onResumeFollowing = viewModel::resumeHistoryFollowing,
    )
    LaunchedEffect(highlightedMessageId) {
        if (highlightedMessageId != null) { delay(1800); highlightedMessageId = null }
    }

    LaunchedEffect(sending) { if (!sending) optimisticText = null }

    // Debounce 300ms: evita una scrittura su SavedStateHandle ad ogni carattere.
    LaunchedEffect(inputText) {
        delay(300)
        viewModel.saveDraft(inputText)
    }

    BackHandler(enabled = selectedMessage != null || replyTo != null || showInChatSearch) {
        when {
            selectedMessage != null -> selectedMessage = null
            showInChatSearch -> showInChatSearch = false
            else -> viewModel.setReplyTo(null)
        }
    }

    Scaffold(
        topBar = {
            Column {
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
                            forwardContent = selectedMessage!!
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
                            if (isSelfChat) {
                                SavedMessagesAvatar(size = 36.dp)
                            } else {
                                ProfileAvatar(
                                    pubkey = viewModel.contactPubkey,
                                    pictureUrl = contactProfile?.picture,
                                    displayName = title,
                                    size = 36.dp,
                                    showExternalAvatars = showExternalAvatars,
                                    onClick = { showProfile = true }
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        title,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (!isSelfChat && isContactVerified) {
                                        Icon(
                                            Icons.Default.VerifiedUser,
                                            contentDescription = stringResource(R.string.profile_contact_verified),
                                            tint = Color(0xFF10B981),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                if (isSelfChat) {
                                    Text(
                                        stringResource(R.string.saved_messages_subtitle),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                } else {
                                    contactProfile?.nip05?.takeIf { it.isNotBlank() }?.let { nip05 ->
                                        Nip05Line(
                                            nip05 = nip05,
                                            verified = contactProfile?.nip05Verified
                                        )
                                    }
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
                        if (!isSelfChat) {
                            CallActions(peerPubkey = viewModel.contactPubkey)
                        }
                        Box {
                            IconButton(onClick = { showTimerMenu = true }) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.chat_more_actions),
                                    tint = if (ephemeralSeconds > 0) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            DropdownMenu(expanded = showTimerMenu, onDismissRequest = { showTimerMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chat_search_title)) },
                                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                    onClick = { showTimerMenu = false; showInChatSearch = true },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chat_gallery_title)) },
                                    leadingIcon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null) },
                                    onClick = { showTimerMenu = false; showMediaGallery = true },
                                )
                                if (!isSelfChat) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.chat_edit_nickname)) },
                                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                        onClick = { showTimerMenu = false; showNicknameDialog = true },
                                    )
                                }
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                Text(
                                    text = stringResource(R.string.chat_ephemeral_title),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                )
                                EPHEMERAL_OPTIONS.forEach { (label, secs) ->
                                    DropdownMenuItem(
                                        text = { Text((if (ephemeralSeconds == secs) "✓ " else "") + stringResource(label)) },
                                        onClick = { viewModel.setEphemeralTimer(secs); showTimerMenu = false }
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            }
            if (showInChatSearch && selectedMessage == null) {
                ChatSearchBar(
                    onSearch = { viewModel.searchInConversation(it) },
                    onJumpToMessage = viewModel::jumpToMessage,
                    onQueryChange = { inChatSearchQuery = it },
                    onClose = { showInChatSearch = false; inChatSearchQuery = "" },
                )
            }
            }
        },
        bottomBar = {
            Column {
                UploadProgressBar(uploading = uploading, progress = uploadProgress)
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
                ChatErrorBanner(uploadError, viewModel::clearUploadError)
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
                    onPickAttachment = { selected -> pendingAttachment = selected },
                    onAttachmentError = viewModel::reportAttachmentError,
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
        Box(Modifier.fillMaxSize().padding(padding)) {
        if (isSelfChat && messages.isEmpty() && optimisticText == null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SavedMessagesAvatar(size = 56.dp)
                Text(
                    savedMessagesTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    stringResource(R.string.saved_messages_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            item(key = "history_start") { HistoryStartLoading(history) }
            items(
                chatItems,
                key = { item ->
                    when (item) {
                        is ChatHistoryListItem.DateHeader -> "date_${item.date}"
                        is ChatHistoryListItem.UnreadHeader -> "unread_header"
                        is ChatHistoryListItem.MessageItem -> item.message.id
                        is ChatHistoryListItem.CallItem -> "call_${item.call.callId}"
                    }
                }
            ) { item ->
                when (item) {
                    is ChatHistoryListItem.DateHeader -> DateSeparator(item.date)
                    is ChatHistoryListItem.UnreadHeader -> UnreadSeparator(item.count)
                    is ChatHistoryListItem.CallItem -> CallHistoryRow(
                        call = item.call,
                        onCallBack = startCall?.let { launchCall ->
                            { launchCall(item.call.media == com.flectos.data.local.entities.CallRecordEntity.MEDIA_VIDEO) }
                        },
                    )
                    is ChatHistoryListItem.MessageItem -> {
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
                                highlightQuery = if (showInChatSearch) inChatSearchQuery else "",
                                onOpenReply = { msg.replyToId?.let(viewModel::jumpToMessage) },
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
                                onDecryptMedia = { viewModel.decryptMediaBytes(it) },
                                sendState = if (msg.isOwn) sendStates[msg.id] else null,
                                onRetry = { viewModel.retrySend(msg.id) },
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
        // Il solo controllo della cronologia: compare quando non si e' in fondo.
        val notAtEnd by remember { derivedStateOf { listState.canScrollForward } }
        JumpToLatestButton(
            visible = (notAtEnd || history.hasNewer) && history.messages.isNotEmpty(),
            onClick = {
                if (history.hasNewer || !history.followingLatest) viewModel.latestMessages()
                else scope.launch { listState.animateScrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
            },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
        }
    }

    // Dialog inoltro messaggio (include sempre "Messaggi salvati" in cima fuori da self-chat)
    forwardContent?.let { content ->
        val myPk = viewModel.myPublicKey
        val forwardTargets = remember(conversationsForForward, myPk, isSelfChat, savedMessagesTitle) {
            val base = conversationsForForward.filter { it.first != myPk }
            if (!isSelfChat && myPk != null) listOf(myPk to savedMessagesTitle) + base else base
        }
        ForwardDialog(
            conversations = forwardTargets,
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

    if (showMediaGallery) {
        ChatMediaGallerySheet(
            loadMedia = { viewModel.loadConversationMedia() },
            decryptMedia = { msg -> viewModel.decryptMediaBytes(msg) },
            onDismiss = { showMediaGallery = false },
            onJumpToMessage = { msgId -> viewModel.jumpToMessage(msgId) },
        )
    }

    pendingAttachment?.let { att ->
        AttachmentPreviewDialog(
            attachment = att,
            defaultCompress = compressPhotos,
            onDismiss = { pendingAttachment = null },
            onSend = { compress ->
                pendingAttachment = null
                viewModel.sendMedia(att.bytes, att.mime, att.name, compressOverride = compress)
            },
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
            isVerified = isContactVerified,
            onToggleVerified = if (!isSelfChat) { { viewModel.toggleVerified() } } else null,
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

// Durate del timer messaggi effimeri (NIP-40). 0 = disattivato.
//
// L'etichetta e' una RISORSA e non una stringa: la lista e' costruita una volta
// sola, all'avvio del processo, e una frase risolta li' dentro resterebbe nella
// lingua di partenza per tutta la vita dell'app — cambiare lingua non la
// toccherebbe, perche' non c'e' nessuna ricomposizione che la rilegga.

// Riga di pill delle reazioni sotto una bolla.

// ─── MessageBubble ────────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: MessageEntity,
    isOwn: Boolean,
    isSelected: Boolean,
    isHighlighted: Boolean = false,
    highlightQuery: String = "",
    replyToSenderLabel: String? = null,
    onOpenReply: () -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onReply: () -> Unit,
    onDecryptMedia: (suspend (MessageEntity) -> ByteArray)? = null,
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

    ChatBubbleGestureRow(isOwn, isSelected, isHighlighted, onClick, onLongClick, onReply) {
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
                        val url = message.mediaUrl
                        val uriHandler = LocalUriHandler.current
                        if (isOwn) {
                            AsyncImage(
                                model = url,
                                contentDescription = stringResource(R.string.chat_image),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { runCatching { uriHandler.openUri(url) } }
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
                                        .clickable { runCatching { uriHandler.openUri(url) } }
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
                                .clickable { runCatching { uriHandler.openUri(url) } }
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
                                Text(
                                    text = highlightSearchQuery(annotated, highlightQuery, isOwn),
                                    color = textColor,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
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
                        // Spunta "inviato": almeno un relay ha accettato il gift wrap per
                        // il destinatario (il messaggio non e' piu' nella coda di uscita).
                        // Prima compariva sempre, anche a relay irraggiungibili. Diverso
                        // dal ✓ verde di Nip05Line, che indica la verifica NIP-05.
                        if (isOwn) {
                            when (sendState) {
                                null -> Text(
                                    "✓",
                                    color = textColor.copy(alpha = 0.75f),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.semantics { contentDescription = sentDescription }
                                )
                                com.flectos.data.repository.SendState.SENDING -> Text(
                                    "🕓",
                                    color = textColor.copy(alpha = 0.75f),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.semantics { contentDescription = sendingDescription }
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
private fun MessageInputBar(
    text: String, onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onSendMedia: (bytes: ByteArray, mimeType: String, fileName: String) -> Unit,
    onPickAttachment: (SelectedAttachment) -> Unit = { onSendMedia(it.bytes, it.mime, it.name) },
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    val attachmentPicker = rememberAttachmentPicker(
        { bytes, mime, name -> onPickAttachment(SelectedAttachment(bytes, mime, name)) },
        onAttachmentError,
    )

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
                onClick = attachmentPicker.open,
                enabled = enabled && !attachmentPicker.reading,
                modifier = Modifier.size(40.dp)
            ) {
                if (attachmentPicker.reading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.AttachFile, stringResource(R.string.chat_attach_file),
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
            ChatComposerField(
                value = text,
                // Nessun cap di lunghezza (parità col web): un paste lungo non va
                // scartato. Il limite reale è NIP-44 (65535 byte) lato invio, non
                // qui sull'input.
                onValueChange = { onTextChange(it) },
                modifier = Modifier.weight(1f).focusRequester(focusRequester), enabled = typingEnabled,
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
                onFailure = onAttachmentError,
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
    onRecordingComplete: (ByteArray, String, String) -> Unit,
    onFailure: (ErroreUi) -> Unit,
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
        try {
            startAudioRecording(context, recorderRef, tempFile)
            isRecording = true
        } catch (_: Exception) { onFailure(ErroreUi(R.string.chat_attachment_read_failed)) }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { recorderRef.value?.release() }
            recorderRef.value = null
            tempFile.value?.delete()
            tempFile.value = null
        }
    }

    // Cronometro e Annulla (audit 2026-12-05, A-UX-10): un tocco per sbaglio
    // avviava la registrazione e il secondo tocco la mandava per forza; e senza
    // cronometro non si capiva che il microfono era aperto.
    var secondi by remember { mutableIntStateOf(0) }
    LaunchedEffect(isRecording) {
        secondi = 0
        while (isRecording) { kotlinx.coroutines.delay(1000); secondi++ }
    }
    if (isRecording) {
        IconButton(
            onClick = {
                runCatching { recorderRef.value?.stop() }
                runCatching { recorderRef.value?.release() }
                recorderRef.value = null
                isRecording = false
                tempFile.value?.delete()
                tempFile.value = null
            },
            modifier = Modifier.size(40.dp),
        ) {
            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.chat_cancel_recording))
        }
        Text(
            "%d:%02d".format(secondi / 60, secondi % 60),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelLarge,
        )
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
                    tempFile.value = null // the read coroutine now owns cleanup
                    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        try {
                            val bytes = withContext(Dispatchers.IO) {
                                val task = kotlinx.coroutines.currentCoroutineContext()
                                com.flectos.util.readTemporaryAttachmentFile(file) { task.ensureActive() }
                            }
                            onRecordingComplete(bytes, mimeType, "voice-${System.currentTimeMillis()}.$ext")
                        } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                        catch (_: com.flectos.util.AttachmentTooLargeException) {
                            onFailure(ErroreUi(R.string.chat_attachment_too_large))
                        } catch (_: Exception) {
                            onFailure(ErroreUi(R.string.chat_attachment_read_failed))
                        } finally { file.delete() }
                    }
                } else {
                    file?.delete()
                    tempFile.value = null
                }
            } else {
                if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    try {
                        startAudioRecording(context, recorderRef, tempFile)
                        isRecording = true
                    } catch (_: Exception) { onFailure(ErroreUi(R.string.chat_attachment_read_failed)) }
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

    tempFileRef.value?.delete()
    val file = File.createTempFile("voice_", ".tmp", context.cacheDir)
    tempFileRef.value = file
    val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        MediaRecorder(context)
    } else {
        @Suppress("DEPRECATION")
        MediaRecorder()
    }
    try {
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
    recorder.setOutputFormat(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaRecorder.OutputFormat.MPEG_4 else MediaRecorder.OutputFormat.THREE_GPP)
    recorder.setAudioEncoder(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaRecorder.AudioEncoder.AAC else MediaRecorder.AudioEncoder.AMR_NB)
        recorder.setOutputFile(file.absolutePath)
        recorder.setMaxFileSize(com.flectos.util.MAX_ATTACHMENT_BYTES)
        recorder.prepare()
        recorder.start()
        recorderRef.value = recorder
    } catch (error: Exception) {
        runCatching { recorder.release() }
        file.delete()
        tempFileRef.value = null
        throw error
    }
}

// ─── AudioPlayerBubble ────────────────────────────────────────────────────────

private fun fileNameFromUrl(url: String): String =
    try { url.substringAfterLast('/').substringBefore('?').ifBlank { "file" } }
    catch (_: Exception) { "file" }

// ─── Helpers ──────────────────────────────────────────────────────────────────
