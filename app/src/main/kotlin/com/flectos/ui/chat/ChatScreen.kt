package com.flectos.ui.chat

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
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
import com.flectos.ui.calls.CallActions
import com.flectos.ui.calls.rememberCallStarter
import com.flectos.ui.theme.FlectosBrand
import com.flectos.ui.theme.LocalFlectosDark
import com.flectos.ui.theme.obsidianChatPattern
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.data.local.entities.MessageEntity
import com.flectos.ui.conversations.NicknameDialog
import com.flectos.ui.conversations.ProfileAvatar
import com.flectos.ui.conversations.SavedMessagesAvatar
import com.flectos.ui.navigation.IncomingShare
import com.flectos.ui.profile.ProfileDialog
import com.flectos.domain.chat.MultiSelectPolicy
import com.flectos.domain.crypto.NpubUtils
import java.util.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// ─── ChatScreen ───────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(onBack: () -> Unit, viewModel: ChatViewModel = hiltViewModel()) {
    val history by viewModel.history.collectAsStateWithLifecycle()
    val messages = history.messages
    val historyMissing by viewModel.historyMissing.collectAsStateWithLifecycle()
    HistoryMissingToast(historyMissing, viewModel::dismissHistoryMissing)
    val sending by viewModel.sending.collectAsStateWithLifecycle()
    val sendError by viewModel.sendError.collectAsStateWithLifecycle()
    val uploading by viewModel.uploading.collectAsStateWithLifecycle()
    val uploadProgress by viewModel.uploadProgress.collectAsStateWithLifecycle()
    val uploadError by viewModel.uploadError.collectAsStateWithLifecycle()
    val uploadOfferUpgrade by viewModel.uploadOfferUpgrade.collectAsStateWithLifecycle()
    val nickname by viewModel.contactNickname.collectAsStateWithLifecycle()
    val contactProfile by viewModel.contactProfile.collectAsStateWithLifecycle()
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsStateWithLifecycle()
    val pendingUnstrippedAttachment by viewModel.pendingUnstrippedAttachment.collectAsStateWithLifecycle()
    val compressPhotos by viewModel.compressPhotos.collectAsStateWithLifecycle()
    var pendingAttachment by remember { mutableStateOf<SelectedAttachment?>(null) }
    var pendingExternalUrl by remember { mutableStateOf<String?>(null) }
    var readingAttachment by remember { mutableStateOf(false) }
    var showBlossomPlanModal by remember { mutableStateOf(false) }
    var showMediaGallery by remember { mutableStateOf(false) }
    var showInChatSearch by remember { mutableStateOf(false) }
    var inChatSearchQuery by remember { mutableStateOf("") }
    val isContactBlocked by viewModel.isContactBlocked.collectAsStateWithLifecycle()
    val isContactVerified by viewModel.isContactVerified.collectAsStateWithLifecycle()
    val pendingIdentityChange by viewModel.pendingIdentityChange.collectAsStateWithLifecycle()
    val isContactSaved by viewModel.isContactSaved.collectAsStateWithLifecycle()
    val isMessageRequest by viewModel.isMessageRequest.collectAsStateWithLifecycle()
    val reactions by viewModel.reactions.collectAsStateWithLifecycle()
    val pinnedMessages by viewModel.pinnedMessages.collectAsStateWithLifecycle()
    val pinnedTargetIds by viewModel.pinnedTargetIds.collectAsStateWithLifecycle()
    val sendStates by viewModel.sendStates.collectAsStateWithLifecycle()
    val ephemeralSeconds by viewModel.ephemeralSeconds.collectAsStateWithLifecycle()
    val callHistory by viewModel.callHistory.collectAsStateWithLifecycle()
    val conversationsForForward by viewModel.conversationsForForward.collectAsStateWithLifecycle()
    val groupsForForward by viewModel.groupsForForward.collectAsStateWithLifecycle()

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
    var seenInitialIds by remember(viewModel.contactPubkey) { mutableStateOf<Set<String>?>(null) }
    var liveAnimatedIds by remember(viewModel.contactPubkey) { mutableStateOf<Set<String>>(emptySet()) }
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
    val replyTo by viewModel.replyTo.collectAsStateWithLifecycle()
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
    val pendingShare by IncomingShare.pendingForChat.collectAsStateWithLifecycle()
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
    AttachmentQueueProcessorEffect(
        queue = pendingShareQueue,
        pendingAttachment = pendingAttachment,
        paused = uploading || uploadError != null,
        resolver = context.contentResolver,
        onReadingChange = { readingAttachment = it },
        onAttachmentReady = { selected ->
            pendingShareIndex += 1
            pendingAttachment = selected
        },
        onQueueUpdate = { nextQueue ->
            pendingShareQueue = nextQueue
            if (nextQueue.isEmpty() && pendingAttachment == null) {
                pendingShareTotal = 0
                pendingShareIndex = 0
            }
        },
        onError = viewModel::reportAttachmentError,
    )
    LaunchedEffect(uploadError) {
        if (uploadError != null) {
            pendingShareQueue = emptyList()
            pendingShareTotal = 0
            pendingShareIndex = 0
        }
    }

    val firstUnreadTs by viewModel.firstUnreadTimestamp.collectAsStateWithLifecycle()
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
        if (messages.isNotEmpty()) {
            val currentIds = messages.mapTo(HashSet(messages.size)) { it.id }
            val known = seenInitialIds
            if (known == null) {
                seenInitialIds = currentIds
            } else {
                val newlyArrived = currentIds - known
                if (newlyArrived.isNotEmpty()) {
                    if (history.followingLatest && !history.hasNewer) {
                        liveAnimatedIds = liveAnimatedIds + newlyArrived
                    }
                    seenInitialIds = known + newlyArrived
                }
            }
        }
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
                ChatErrorBanner(
                    error = uploadError,
                    onDismiss = viewModel::clearUploadError,
                    actionLabelRes = if (uploadOfferUpgrade) R.string.settings_storage_expand else null,
                    onAction = if (uploadOfferUpgrade) {
                        { showBlossomPlanModal = true }
                    } else null,
                )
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
                        viewModel.clearUploadError()
                        val wasIdle = pendingAttachment == null && pendingShareQueue.isEmpty()
                        val items = uris.map { uri ->
                            IncomingShare.SharedFile(uri = uri, mimeType = "application/octet-stream", displayName = "upload")
                        }
                        pendingShareQueue = pendingShareQueue + items
                        pendingShareTotal = if (wasIdle) items.size else pendingShareTotal + items.size
                        if (wasIdle) pendingShareIndex = 0
                    },
                    onPhotoCaptured = { bytes ->
                        viewModel.clearUploadError()
                        pendingAttachment = SelectedAttachment(
                            bytes = bytes,
                            mime = "image/jpeg",
                            name = "photo-${System.currentTimeMillis()}.jpg",
                        )
                    },
                    onAttachmentError = viewModel::reportAttachmentError,
                    onSendLocation = { content ->
                        // La posizione è un normale messaggio DM (content = geo: URI):
                        // nessun tag "g", che su Flectos instraderebbe come msg di gruppo.
                        viewModel.sendMessage(content)
                    },
                    sending = sending,
                    uploading = uploading || readingAttachment,
                    enabled = !sending && !uploading && !readingAttachment && !selectionActive,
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
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .obsidianChatPattern(LocalFlectosDark.current),
        ) {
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
                },
                contentType = { item ->
                    when (item) {
                        is ChatHistoryListItem.DateHeader -> "date_header"
                        is ChatHistoryListItem.UnreadHeader -> "unread_header"
                        is ChatHistoryListItem.MessageItem -> "message"
                        is ChatHistoryListItem.CallItem -> "call"
                    }
                },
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
                            LiveMessageEntrance(
                                animate = msg.id in liveAnimatedIds,
                                isOwn = msg.isOwn,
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
                                        viewModel.setReplyTo(msg)
                                    },
                                    onDecryptMedia = { viewModel.decryptMediaBytes(it) },
                                    onExternalLinkClick = if (!msg.isOwn && !isContactSaved) {
                                        { url -> pendingExternalUrl = url }
                                    } else null,
                                    sendState = if (msg.isOwn) sendStates[msg.id] else null,
                                    onRetry = { viewModel.retrySend(msg.id) },
                                )
                            }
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
                    val optShape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Surface(
                            shape = optShape,
                            color = Color.Transparent,
                            modifier = Modifier
                                .widthIn(max = 280.dp)
                                .alpha(0.75f)
                                .background(FlectosBrand.gradient(), optShape)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    pendingText,
                                    color = FlectosBrand.onGradient(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                CircularProgressIndicator(
                                    modifier = Modifier.size(12.dp),
                                    strokeWidth = 1.5.dp,
                                    color = FlectosBrand.onGradient().copy(alpha = 0.75f)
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

    pendingUnstrippedAttachment?.let { pending ->
        UnstrippedMetadataConfirmDialog(
            fileName = pending.fileName,
            onConfirm = viewModel::confirmSendUnstripped,
            onDismiss = viewModel::cancelSendUnstripped,
        )
    }

    pendingExternalUrl?.let { url ->
        val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
        ExternalLinkConfirmDialog(
            url = url,
            onConfirm = {
                pendingExternalUrl = null
                if (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) {
                    runCatching { uriHandler.openUri(url) }
                }
            },
            onDismiss = { pendingExternalUrl = null },
        )
    }

    if (showBlossomPlanModal) {
        com.flectos.ui.settings.BlossomPlanModal(
            onDismiss = { showBlossomPlanModal = false },
            onActivated = {
                showBlossomPlanModal = false
                viewModel.clearUploadError()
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
        val traces by viewModel.deliveryTraces.collectAsStateWithLifecycle()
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
