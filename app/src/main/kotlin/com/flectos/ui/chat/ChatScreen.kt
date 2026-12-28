package com.flectos.ui.chat

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.Manifest
import android.content.ClipData
import android.content.Context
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VerifiedUser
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.flectos.data.local.entities.MessageEntity
import com.flectos.ui.conversations.NicknameDialog
import com.flectos.ui.conversations.ProfileAvatar
import com.flectos.ui.conversations.SavedMessagesAvatar
import com.flectos.ui.navigation.IncomingShare
import com.flectos.util.AttachmentTooLargeException
import com.flectos.ui.profile.ProfileDialog
import com.flectos.domain.chat.MultiSelectPolicy
import com.flectos.domain.crypto.NpubUtils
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
    val pendingIdentityChange by viewModel.pendingIdentityChange.collectAsState()
    val isContactSaved by viewModel.isContactSaved.collectAsState()
    val isMessageRequest by viewModel.isMessageRequest.collectAsState()
    val reactions by viewModel.reactions.collectAsState()
    val pinnedMessages by viewModel.pinnedMessages.collectAsState()
    val pinnedTargetIds by viewModel.pinnedTargetIds.collectAsState()
    val sendStates by viewModel.sendStates.collectAsState()
    val ephemeralSeconds by viewModel.ephemeralSeconds.collectAsState()
    val callHistory by viewModel.callHistory.collectAsState()
    val conversationsForForward by viewModel.conversationsForForward.collectAsState()
    val groupsForForward by viewModel.groupsForForward.collectAsState()

    val isSelfChat = viewModel.myPublicKey != null && viewModel.contactPubkey == viewModel.myPublicKey
    val savedMessagesTitle = stringResource(R.string.saved_messages_title)
    val youLabel = stringResource(R.string.chat_you)
    // Ordine nomi UNICO (nickname → display_name → name → nip05 → npub): DisplayNameResolver.
    val title = if (isSelfChat) savedMessagesTitle
    else com.flectos.domain.DisplayNameResolver.resolve(nickname, contactProfile, viewModel.contactPubkey)

    val listState = rememberLazyListState()
    val notAtEnd by remember { derivedStateOf { listState.canScrollForward } }
    var unreadBelowCount by remember(viewModel.contactPubkey) { mutableIntStateOf(0) }
    var lastTrackedMsgId by remember(viewModel.contactPubkey) { mutableStateOf<String?>(null) }
    var inputText by remember { mutableStateOf(viewModel.initialDraft) }
    var draftLoaded by remember(viewModel.contactPubkey) { mutableStateOf(false) }
    val latestInputText by rememberUpdatedState(inputText)
    val latestDraftLoaded by rememberUpdatedState(draftLoaded)
    LaunchedEffect(viewModel.contactPubkey) {
        val saved = viewModel.loadDraft()
        if (inputText.isEmpty() && saved.isNotEmpty()) {
            inputText = saved
        }
        draftLoaded = true
    }
    DisposableEffect(viewModel.contactPubkey) {
        onDispose {
            if (latestDraftLoaded) viewModel.saveDraft(latestInputText)
        }
    }
    var optimisticText by remember { mutableStateOf<String?>(null) }
    val replyTo by viewModel.replyTo.collectAsState()
    var selectedMessageIds by remember(viewModel.contactPubkey) { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    val selectedMessages = remember(messages, selectedMessageIds) {
        MultiSelectPolicy.selectedInOrder(messages, selectedMessageIds) { it.id }
    }
    val singleSelected = selectedMessages.singleOrNull()
    val selectionActive = selectedMessages.isNotEmpty()
    var deliveryFor by remember { mutableStateOf<MessageEntity?>(null) }
    var forwardMessages by remember { mutableStateOf<List<MessageEntity>>(emptyList()) }
    var showNicknameDialog by remember { mutableStateOf(false) }
    var showProfile by remember { mutableStateOf(false) }
    var reactingTo by remember { mutableStateOf<MessageEntity?>(null) }
    var deleteDialogFor by remember { mutableStateOf<MessageEntity?>(null) }
    var deleteLocalDialogFor by remember { mutableStateOf<MessageEntity?>(null) }
    var showBlockDeleteConfirm by remember { mutableStateOf(false) }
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
    // così l'utente lo rilegge prima di inviare; eventuali file vengono accodati e
    // letti uno alla volta con tetto rigido appena la chat non è in upload.
    var pendingShareQueue by remember { mutableStateOf<List<IncomingShare.SharedFile>>(emptyList()) }
    var pendingShareTotal by remember { mutableIntStateOf(0) }
    var pendingShareIndex by remember { mutableIntStateOf(0) }
    val pendingShare by IncomingShare.pendingForChat.collectAsState()
    LaunchedEffect(pendingShare, viewModel.contactPubkey) {
        val payload = IncomingShare.consumeForChat(viewModel.contactPubkey) ?: return@LaunchedEffect
        when (payload) {
            is IncomingShare.SharedPayload.Text -> {
                inputText = if (inputText.isBlank()) payload.text else "$inputText\n${payload.text}"
            }
            is IncomingShare.SharedPayload.Files -> {
                val caption = payload.caption
                if (!caption.isNullOrBlank()) {
                    inputText = if (inputText.isBlank()) caption else "$inputText\n$caption"
                }
                pendingShareQueue = payload.items
                pendingShareTotal = payload.items.size
                pendingShareIndex = 0
            }
        }
    }
    LaunchedEffect(pendingShareQueue, pendingAttachment, uploading) {
        if (pendingAttachment != null || uploading || pendingShareQueue.isEmpty()) return@LaunchedEffect
        val next = pendingShareQueue.first()
        pendingShareQueue = pendingShareQueue.drop(1)
        pendingShareIndex += 1
        try {
            val selected = readAttachmentFromUri(
                resolver = context.contentResolver,
                uri = next.uri,
                fallbackMime = next.mimeType,
                fallbackName = next.displayName,
            )
            pendingAttachment = selected
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: AttachmentTooLargeException) {
            viewModel.reportAttachmentError(ErroreUi(R.string.chat_attachment_too_large))
            if (pendingShareQueue.isEmpty()) {
                pendingShareTotal = 0
                pendingShareIndex = 0
            }
        } catch (_: Exception) {
            viewModel.reportAttachmentError(ErroreUi(R.string.chat_attachment_read_failed))
            if (pendingShareQueue.isEmpty()) {
                pendingShareTotal = 0
                pendingShareIndex = 0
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

    LaunchedEffect(messages.lastOrNull()?.id, history.generation) {
        val lastId = messages.lastOrNull()?.id
        if (lastId == null) {
            lastTrackedMsgId = null
            return@LaunchedEffect
        }
        val prevId = lastTrackedMsgId
        if (prevId == null) {
            lastTrackedMsgId = lastId
            return@LaunchedEffect
        }
        if (prevId == lastId) return@LaunchedEffect
        val prevIdx = messages.indexOfFirst { it.id == prevId }
        if (prevIdx >= 0 && prevIdx < messages.lastIndex && (notAtEnd || history.hasNewer || !history.followingLatest)) {
            val incoming = messages.subList(prevIdx + 1, messages.size).count { !it.isOwn }
            if (incoming > 0) unreadBelowCount += incoming
        }
        lastTrackedMsgId = lastId
    }

    LaunchedEffect(notAtEnd, history.hasNewer) {
        if (!notAtEnd && !history.hasNewer) unreadBelowCount = 0
    }

    // Debounce 300ms: evita una scrittura ad ogni carattere (SavedStateHandle + DB cifrato).
    LaunchedEffect(inputText, draftLoaded) {
        if (!draftLoaded) return@LaunchedEffect
        delay(300)
        viewModel.saveDraft(inputText)
    }

    BackHandler(enabled = selectionActive || replyTo != null || showInChatSearch) {
        when {
            selectionActive -> selectedMessageIds = emptySet()
            showInChatSearch -> showInChatSearch = false
            else -> viewModel.setReplyTo(null)
        }
    }

    Scaffold(
        topBar = {
            Column {
            if (selectionActive) {
                // Barra di selezione (singola o multipla)
                TopAppBar(
                    title = {
                        Text(
                            pluralStringResource(
                                R.plurals.chat_selected_count,
                                selectedMessages.size,
                                selectedMessages.size,
                            )
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = { selectedMessageIds = emptySet() }) {
                            Icon(Icons.Default.Close, stringResource(R.string.chat_clear_selection))
                        }
                    },
                    actions = {
                        if (singleSelected != null) {
                            val selRumorId = singleSelected.rumorId
                            if (selRumorId != null) {
                                val reactLabel = stringResource(R.string.chat_react)
                                IconButton(
                                    onClick = {
                                        reactingTo = singleSelected
                                        selectedMessageIds = emptySet()
                                    },
                                    modifier = Modifier.semantics { contentDescription = reactLabel },
                                ) { Text("😊", modifier = Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleMedium) }
                            }
                            IconButton(onClick = {
                                val textToCopy = singleSelected.content.ifBlank {
                                    singleSelected.mediaUrl ?: ""
                                }
                                copySensitiveText(context, textToCopy)
                                selectedMessageIds = emptySet()
                            }) { Icon(Icons.Default.ContentCopy, stringResource(R.string.common_copy)) }

                            IconButton(onClick = {
                                viewModel.setReplyTo(singleSelected)
                                selectedMessageIds = emptySet()
                            }) { Icon(Icons.AutoMirrored.Filled.Reply, stringResource(R.string.common_reply)) }

                            IconButton(onClick = {
                                if (singleSelected.isOwn && singleSelected.rumorId != null) {
                                    deleteDialogFor = singleSelected
                                } else {
                                    deleteLocalDialogFor = singleSelected
                                }
                                selectedMessageIds = emptySet()
                            }) {
                                Icon(Icons.Default.Delete, stringResource(R.string.common_delete),
                                    tint = MaterialTheme.colorScheme.error)
                            }

                            var showSelectionOverflow by remember(singleSelected.id) { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { showSelectionOverflow = true }) {
                                    Icon(Icons.Default.MoreVert, stringResource(R.string.chat_more_actions))
                                }
                                DropdownMenu(
                                    expanded = showSelectionOverflow,
                                    onDismissRequest = { showSelectionOverflow = false },
                                ) {
                                    if (selRumorId != null) {
                                        val selPinned = selRumorId in pinnedTargetIds
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(
                                                        if (selPinned) R.string.chat_unpin_message
                                                        else R.string.chat_pin_message
                                                    )
                                                )
                                            },
                                            leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null) },
                                            onClick = {
                                                showSelectionOverflow = false
                                                viewModel.togglePin(selRumorId, desiredPinned = !selPinned)
                                                selectedMessageIds = emptySet()
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.common_forward)) },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.Forward, contentDescription = null) },
                                        onClick = {
                                            showSelectionOverflow = false
                                            forwardMessages = listOf(singleSelected)
                                            selectedMessageIds = emptySet()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.chat_delivery_details)) },
                                        leadingIcon = { Icon(Icons.Default.Hub, contentDescription = null) },
                                        onClick = {
                                            showSelectionOverflow = false
                                            deliveryFor = singleSelected
                                            selectedMessageIds = emptySet()
                                        },
                                    )
                                }
                            }
                        } else {
                            IconButton(onClick = {
                                val textToCopy = MultiSelectPolicy.formatForCopy(
                                    selectedMessages.map { it.content to it.mediaUrl },
                                )
                                if (textToCopy.isNotEmpty()) {
                                    copySensitiveText(context, textToCopy)
                                }
                                selectedMessageIds = emptySet()
                            }) { Icon(Icons.Default.ContentCopy, stringResource(R.string.common_copy)) }

                            val forwardable = selectedMessages.filter {
                                it.content.isNotBlank() || !it.mediaUrl.isNullOrBlank()
                            }
                            if (forwardable.isNotEmpty()) {
                                IconButton(onClick = {
                                    forwardMessages = forwardable
                                    selectedMessageIds = emptySet()
                                }) { Icon(Icons.AutoMirrored.Filled.Forward, stringResource(R.string.common_forward)) }
                            }

                            IconButton(onClick = { showBatchDeleteConfirm = true }) {
                                Icon(Icons.Default.Delete, stringResource(R.string.common_delete),
                                    tint = MaterialTheme.colorScheme.error)
                            }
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
                                    if (!isSelfChat && pendingIdentityChange != null) {
                                        Surface(
                                            shape = CircleShape,
                                            color = Color(0xFFF59E0B),
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clickable { showProfile = true },
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    Icons.Default.PriorityHigh,
                                                    contentDescription = stringResource(R.string.profile_identity_changed_badge),
                                                    tint = Color(0xFF1F1600),
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                        }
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
            if (pinnedMessages.isNotEmpty() && !selectionActive) {
                PinnedMessagesBar(
                    messages = pinnedMessages,
                    senderLabelFor = { row -> if (row.isOwn) youLabel else title },
                    onJump = viewModel::jumpToMessage,
                    onUnpin = { targetId -> viewModel.togglePin(targetId, desiredPinned = false) },
                )
            }
            if (showInChatSearch && !selectionActive) {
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
                if (selectionActive) {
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
                if (isMessageRequest && !selectionActive) {
                    MessageRequestBanner(
                        onAccept = viewModel::acceptMessageRequest,
                        onBlockAndDelete = { showBlockDeleteConfirm = true },
                    )
                }
                MessageInputBar(
                    text = inputText,
                    onTextChange = { inputText = it },
                    onSend = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        optimisticText = inputText
                        viewModel.sendMessage(inputText, replyToMessage = replyTo)
                        inputText = ""
                        viewModel.saveDraft("")
                    },
                    onSendMedia = { bytes, mimeType, fileName ->
                        viewModel.sendMedia(bytes, mimeType, fileName)
                    },
                    onPickAttachments = { uris ->
                        val wasIdle = pendingAttachment == null && pendingShareQueue.isEmpty()
                        val items = uris.map { uri ->
                            IncomingShare.SharedFile(uri = uri, mimeType = "application/octet-stream", displayName = "upload")
                        }
                        pendingShareQueue = pendingShareQueue + items
                        pendingShareTotal = if (wasIdle) items.size else pendingShareTotal + items.size
                        if (wasIdle) pendingShareIndex = 0
                    },
                    onAttachmentError = viewModel::reportAttachmentError,
                    onSendLocation = { content ->
                        // La posizione è un normale messaggio DM (content = geo: URI):
                        // nessun tag "g", che su Flectos instraderebbe come msg di gruppo.
                        viewModel.sendMessage(content)
                    },
                    sending = sending,
                    uploading = uploading,
                    enabled = !sending && !uploading && !selectionActive,
                    // Si continua a poter scrivere mentre il messaggio precedente
                    // parte: si blocca solo in modalità selezione, dove la barra
                    // d'input non è il soggetto dell'interazione.
                    typingEnabled = !selectionActive,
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
                                isSelected = msg.id in selectedMessageIds,
                                selectionMode = selectionActive,
                                isHighlighted = highlightedMessageId == msg.id,
                                isPinned = msg.rumorId != null && msg.rumorId in pinnedTargetIds,
                                highlightQuery = if (showInChatSearch) inChatSearchQuery else "",
                                onOpenReply = { msg.replyToId?.let(viewModel::jumpToMessage) },
                                replyToSenderLabel = when (msg.replyToIsOwn) {
                                    true -> stringResource(R.string.chat_you)
                                    false -> title
                                    null -> null
                                },
                                onClick = {
                                    if (selectionActive) {
                                        selectedMessageIds = MultiSelectPolicy.toggle(selectedMessageIds, msg.id)
                                    }
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedMessageIds = MultiSelectPolicy.toggle(selectedMessageIds, msg.id)
                                },
                                onDoubleClick = if (!selectionActive && msg.rumorId != null) {
                                    {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        viewModel.sendReaction(msg.rumorId, "❤️")
                                    }
                                } else null,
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
        JumpToLatestButton(
            visible = (notAtEnd || history.hasNewer) && history.messages.isNotEmpty(),
            unreadCount = unreadBelowCount,
            onClick = {
                unreadBelowCount = 0
                if (history.hasNewer || !history.followingLatest) viewModel.latestMessages()
                else scope.launch { listState.animateScrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
            },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
        }
    }

    // Dialog inoltro messaggio (include sempre "Messaggi salvati" in cima fuori da self-chat)
    if (forwardMessages.isNotEmpty()) {
        val myPk = viewModel.myPublicKey
        val forwardTargets = remember(conversationsForForward, myPk, isSelfChat, savedMessagesTitle) {
            val base = conversationsForForward.filter { it.first != myPk }
            if (!isSelfChat && myPk != null) listOf(myPk to savedMessagesTitle) + base else base
        }
        ForwardDialog(
            conversations = forwardTargets,
            groups = groupsForForward,
            onDismiss = { forwardMessages = emptyList() },
            onConfirmContact = { targetPubkey ->
                forwardMessages.forEach { viewModel.forwardMessage(it, targetPubkey) }
                forwardMessages = emptyList()
            },
            onConfirmGroup = { targetGroupId ->
                forwardMessages.forEach { viewModel.forwardMessageToGroup(it, targetGroupId) }
                forwardMessages = emptyList()
            },
        )
    }

    if (showBatchDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = {
                Text(
                    pluralStringResource(
                        R.plurals.chat_delete_selected_title,
                        selectedMessages.size,
                        selectedMessages.size,
                    )
                )
            },
            text = { Text(stringResource(R.string.chat_delete_selected_body)) },
            confirmButton = {
                TextButton(onClick = {
                    selectedMessages.forEach { viewModel.deleteMessage(it.id) }
                    selectedMessageIds = emptySet()
                    showBatchDeleteConfirm = false
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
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
            queuePosition = pendingShareIndex.takeIf { pendingShareTotal > 1 },
            queueTotal = pendingShareTotal.takeIf { it > 1 },
            onDismiss = {
                pendingAttachment = null
                pendingShareQueue = emptyList()
                pendingShareTotal = 0
                pendingShareIndex = 0
            },
            onSend = { compress, stripMetadata ->
                pendingAttachment = null
                if (pendingShareQueue.isEmpty()) {
                    pendingShareTotal = 0
                    pendingShareIndex = 0
                }
                viewModel.sendMedia(att.bytes, att.mime, att.name, compressOverride = compress, stripMetadata = stripMetadata)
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
            pendingIdentityChange = if (!isSelfChat) pendingIdentityChange else null,
            onAcknowledgeIdentityChange = if (!isSelfChat) { { viewModel.acknowledgeIdentityChange() } } else null,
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
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.chat_delete_for_everyone_body))
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = {
                            viewModel.deleteForEveryone(target)
                            deleteDialogFor = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.chat_delete_for_everyone), color = MaterialTheme.colorScheme.error) }
                    TextButton(
                        onClick = {
                            viewModel.deleteMessage(target.id)
                            deleteDialogFor = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.chat_delete_for_me)) }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { deleteDialogFor = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    deleteLocalDialogFor?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteLocalDialogFor = null },
            title = { Text(stringResource(R.string.chat_delete_message)) },
            text = { Text(stringResource(R.string.confirm_delete_message_body)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteMessage(target.id)
                    deleteLocalDialogFor = null
                }) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteLocalDialogFor = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (showBlockDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showBlockDeleteConfirm = false },
            title = { Text(stringResource(R.string.confirm_block_delete_title)) },
            text = { Text(stringResource(R.string.confirm_block_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showBlockDeleteConfirm = false
                    viewModel.blockAndDeleteRequest(onBack)
                }) {
                    Text(stringResource(R.string.chat_request_block_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBlockDeleteConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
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
                    val annotated = remember(message.content, linkColor) {
                        message.content.annotateMarkdown(linkColor)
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
                                    if (url.startsWith("https://")) {
                                        runCatching { uriHandler.openUri(url) }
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

// ─── MessageInputBar ──────────────────────────────────────────────────────────

@Composable
private fun MessageInputBar(
    text: String, onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onSendMedia: (bytes: ByteArray, mimeType: String, fileName: String) -> Unit,
    onPickAttachments: (List<Uri>) -> Unit,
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

    val openAttachmentPicker = rememberMultiAttachmentPicker(onPickAttachments)

    var isRecording by remember { mutableStateOf(false) }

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
                previewText = replyTo.content.ifBlank { replyTo.mediaName ?: replyTo.mediaUrl ?: "" },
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
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = if (isRecording) Arrangement.End else Arrangement.Start,
        ) {
            if (!isRecording) {
            IconButton(
                onClick = openAttachmentPicker,
                enabled = enabled,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(Icons.Default.AttachFile, stringResource(R.string.chat_attach_file),
                    tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                           else MaterialTheme.colorScheme.outline)
            }
            val locationLabel = stringResource(R.string.location_share)
            IconButton(
                onClick = {
                    if (LocationProvider.hasPermission(context)) showLocationSheet = true
                    else locationPermLauncher.launch(arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ))
                },
                enabled = enabled,
                modifier = Modifier
                    .size(40.dp)
                    .semantics { contentDescription = locationLabel }
            ) {
                Text("📍", modifier = Modifier.clearAndSetSemantics {})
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
            }
            VoiceRecorderButton(
                enabled = enabled,
                onFailure = onAttachmentError,
                onRecordingChange = { isRecording = it },
                onRecordingComplete = { bytes, mimeType, fileName ->
                    onSendMedia(bytes, mimeType, fileName)
                }
            )
            if (!isRecording) {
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
                Text("…", style = MaterialTheme.typography.labelSmall, color = color.copy(alpha = nip05Alpha))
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
private fun MessageRequestBanner(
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
