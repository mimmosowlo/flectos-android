package com.flectos.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.flectos.R
import com.flectos.ui.navigation.IncomingShare
import com.flectos.ui.theme.FlectosBrand
import com.flectos.ui.theme.LocalFlectosDark
import com.flectos.ui.theme.obsidianChatPattern
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.data.local.entities.MessageEntity
import com.flectos.domain.chat.MentionCandidate
import com.flectos.domain.chat.MultiSelectPolicy
import com.flectos.domain.crypto.NpubUtils
import com.flectos.ui.profile.ProfileDialog
import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import java.util.*
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// ─── GroupChatScreen ──────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupChatScreen(
    groupId: String,
    onBack: () -> Unit,
    onOpenInfo: () -> Unit,
    initialMessageId: String? = null,
    groupViewModel: GroupViewModel = hiltViewModel()
) {
    val uploading by groupViewModel.uploading.collectAsStateWithLifecycle()
    val uploadProgress by groupViewModel.uploadProgress.collectAsStateWithLifecycle()
    val uploadError by groupViewModel.uploadError.collectAsStateWithLifecycle()
    val uploadOfferUpgrade by groupViewModel.uploadOfferUpgrade.collectAsStateWithLifecycle()
    val pendingUnstrippedAttachment by groupViewModel.pendingUnstrippedAttachment.collectAsStateWithLifecycle()
    val groupActionError by groupViewModel.groupActionError.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingExternalUrl by remember { mutableStateOf<String?>(null) }
    GroupActionErrorToast(groupActionError, snackbarHostState, groupViewModel::clearGroupActionError)
    val activeGroup by groupViewModel.activeGroup.collectAsStateWithLifecycle()
    val history by groupViewModel.history.collectAsStateWithLifecycle()
    val sendStates by groupViewModel.sendStates.collectAsStateWithLifecycle()
    val messages = history.messages
    val historyMissing by groupViewModel.historyMissing.collectAsStateWithLifecycle()
    HistoryMissingToast(historyMissing, groupViewModel::dismissHistoryMissing)
    val members by groupViewModel.members.collectAsStateWithLifecycle()

    val memberCount = members.size
    val groupName = activeGroup?.name?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.conv_group_fallback)
    // L'admin ci ha rimossi: storico leggibile, invio bloccato. Vedi
    // GroupRepository.handleGroupRemovedReceived.
    val removed = activeGroup?.removed == true
    // FL-03: gruppo nato dall'invito di uno SCONOSCIUTO e non ancora confermato.
    // La chat resta usabile (i messaggi arrivano lo stesso): l'avviso chiede solo
    // se dare autorita' alla lista membri dichiarata dal payload.
    val unconfirmed = activeGroup?.unconfirmed == true
    var showLeaveConfirm by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val notAtEnd by remember { derivedStateOf { listState.canScrollForward } }
    var unreadBelowCount by remember(groupId) { mutableIntStateOf(0) }
    var lastTrackedMsgId by remember(groupId) { mutableStateOf<String?>(null) }
    var seenInitialIds by remember(groupId) { mutableStateOf<Set<String>?>(null) }
    var liveAnimatedIds by remember(groupId) { mutableStateOf<Set<String>>(emptySet()) }
    var inputText by remember { mutableStateOf("") }
    var draftLoaded by remember(groupId) { mutableStateOf(false) }
    val latestInputText by rememberUpdatedState(inputText)
    val latestDraftLoaded by rememberUpdatedState(draftLoaded)
    LaunchedEffect(groupId) {
        val saved = groupViewModel.loadDraft(groupId)
        if (inputText.isEmpty() && saved.isNotEmpty()) {
            inputText = saved
        }
        draftLoaded = true
    }
    LaunchedEffect(inputText, draftLoaded) {
        if (!draftLoaded) return@LaunchedEffect
        kotlinx.coroutines.delay(300)
        groupViewModel.saveDraft(groupId, inputText)
    }
    DisposableEffect(groupId) {
        onDispose {
            if (latestDraftLoaded) groupViewModel.saveDraft(groupId, latestInputText)
        }
    }
    var deliveryFor by remember { mutableStateOf<MessageEntity?>(null) }
    var pendingAttachment by remember { mutableStateOf<SelectedAttachment?>(null) }
    var readingAttachment by remember { mutableStateOf(false) }
    var showBlossomPlanModal by remember { mutableStateOf(false) }
    var showMediaGallery by remember { mutableStateOf(false) }
    var showInChatSearch by remember { mutableStateOf(false) }
    var inChatSearchQuery by remember { mutableStateOf("") }
    val shareContext = LocalContext.current
    var pendingShareQueue by remember { mutableStateOf<List<IncomingShare.SharedFile>>(emptyList()) }
    var pendingShareTotal by remember { mutableIntStateOf(0) }
    var pendingShareIndex by remember { mutableIntStateOf(0) }
    val pendingGroupShare by IncomingShare.pendingForGroup.collectAsStateWithLifecycle()
    LaunchedEffect(pendingGroupShare, groupId) {
        val payload = IncomingShare.consumeForGroup(groupId) ?: return@LaunchedEffect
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
        resolver = shareContext.contentResolver,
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
        onError = groupViewModel::reportAttachmentError,
    )
    LaunchedEffect(uploadError) {
        if (uploadError != null) {
            pendingShareQueue = emptyList()
            pendingShareTotal = 0
            pendingShareIndex = 0
        }
    }
    var optimisticText by remember { mutableStateOf<String?>(null) }
    var replyTo by remember(groupId) { mutableStateOf<MessageEntity?>(null) }
    var selectedMessageIds by remember(groupId) { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    val selectedMessages = remember(messages, selectedMessageIds) {
        MultiSelectPolicy.selectedInOrder(messages, selectedMessageIds) { it.id }
    }
    val singleSelected = selectedMessages.singleOrNull()
    val selectionActive = selectedMessages.isNotEmpty()
    var highlightedMessageId by remember { mutableStateOf<String?>(null) }
    var profilePubkey by remember { mutableStateOf<String?>(null) }

    val memberProfiles by groupViewModel.memberProfiles.collectAsStateWithLifecycle()
    val memberNicknames by groupViewModel.memberNicknames.collectAsStateWithLifecycle()
    val showExternalAvatars by groupViewModel.showExternalAvatars.collectAsStateWithLifecycle()
    val compressPhotos by groupViewModel.compressPhotos.collectAsStateWithLifecycle()
    val blockedPubkeys by groupViewModel.blockedPubkeys.collectAsStateWithLifecycle()
    val conversationsForForward by groupViewModel.conversationsForForward.collectAsStateWithLifecycle()
    val groupsForForward by groupViewModel.groupsForForward.collectAsStateWithLifecycle()
    val savedMessagesTitle = stringResource(R.string.saved_messages_title)
    var forwardMessages by remember { mutableStateOf<List<MessageEntity>>(emptyList()) }
    val verifiedPubkeys by groupViewModel.verifiedPubkeys.collectAsStateWithLifecycle()
    val savedContactPubkeys by groupViewModel.savedContactPubkeys.collectAsStateWithLifecycle()
    val reactions by groupViewModel.reactions.collectAsStateWithLifecycle()
    val pinnedMessages by groupViewModel.pinnedMessages.collectAsStateWithLifecycle()
    val pinnedTargetIds by groupViewModel.pinnedTargetIds.collectAsStateWithLifecycle()
    val youLabel = stringResource(R.string.chat_you)
    var reactingTo by remember { mutableStateOf<MessageEntity?>(null) }
    var deleteDialogFor by remember { mutableStateOf<MessageEntity?>(null) }
    var deleteLocalDialogFor by remember { mutableStateOf<MessageEntity?>(null) }

    // Identificatore di un messaggio SUL FILO, non in locale: Tipo A → rumorId,
    // Tipo B → id del kind:1060. Usato da reazioni e risposte, che devono puntare a
    // qualcosa che anche gli ALTRI membri sappiano risolvere.
    //
    // Nel Tipo A `MessageEntity.id` non va bene: e' l'id del gift wrap ricevuto da
    // noi, e ogni destinatario ne ha uno diverso. Chi riceve risolve la citazione con
    // getMessageByRumorId (MessageRepository), quindi un'ancora basata sull'id non
    // combacia con niente e la risposta arriva senza il testo citato.
    val isSmallGroup = activeGroup?.groupType == "small"
    fun wireKey(m: MessageEntity): String? = if (isSmallGroup) m.rumorId else m.id

    // Timer messaggi effimeri di gruppo (NIP-40): locale per-gruppo.
    val ephemeralSeconds by groupViewModel.ephemeralSeconds.collectAsStateWithLifecycle()
    var showTimerMenu by remember { mutableStateOf(false) }

    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current

    // La lingua fra le chiavi del `remember`, o le date restano indietro al cambio.
    val locale = LocalConfiguration.current.locales[0]
    val chatItems = remember(messages, locale) { messages.toHistoryListItems(locale = locale) }

    // Mappa pubkey → nome visualizzato dai membri caricati
    // Nomi membri con l'ordine UNICO (nickname → display_name → name → nip05 → npub).
    val memberNames by groupViewModel.memberNames.collectAsStateWithLifecycle()
    val mentionCandidates = remember(members, memberNames, groupViewModel.myPublicKey) {
        val myPk = groupViewModel.myPublicKey
        members
            .map { it.pubkey }
            .distinct()
            .filter { it != myPk }
            .map { pk ->
                MentionCandidate(
                    pubkey = pk,
                    name = memberNames[pk] ?: NpubUtils.npubShort(pk),
                )
            }
    }
    val mentionHighlightNames = remember(members, memberNames) {
        members
            .map { memberNames[it.pubkey] ?: NpubUtils.npubShort(it.pubkey) }
            .distinct()
    }

    LaunchedEffect(groupId, initialMessageId) {
        groupViewModel.openGroup(groupId, initialMessageId)
    }

    DisposableEffect(groupId) {
        onDispose { groupViewModel.closeGroup() }
    }

    HistoryListScroll(
        history, listState, chatItems.size + if (optimisticText != null) 1 else 0,
        optimisticText != null,
        indexOfMessage = { id -> chatItems.indexOfFirst {
            it is ChatHistoryListItem.MessageItem && it.message.id == id
        }.takeIf { it >= 0 }?.plus(1) },
        onPauseFollowing = groupViewModel::pauseHistoryFollowing,
        onHighlight = { highlightedMessageId = it },
        onExtendOlder = groupViewModel::extendOlderMessages,
        onExtendNewer = groupViewModel::extendNewerMessages,
        onResumeFollowing = groupViewModel::resumeHistoryFollowing,
    )
    LaunchedEffect(highlightedMessageId) {
        if (highlightedMessageId != null) { kotlinx.coroutines.delay(1800); highlightedMessageId = null }
    }

    // Cancella la bolla ottimistica non appena il messaggio reale arriva.
    // Sull'ULTIMO id e non sul conteggio: con la finestra già piena (100
    // messaggi) il conteggio non cambia, e la bolla restava con lo spinner
    // per sempre accanto al messaggio vero (audit 2026-12-05, A-UX-4).
    LaunchedEffect(messages.size, messages.lastOrNull()?.id) { optimisticText = null }
    LaunchedEffect(groupActionError) {
        if (groupActionError != null) optimisticText = null
    }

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

    BackHandler(enabled = selectionActive || replyTo != null || showInChatSearch) {
        when {
            selectionActive -> selectedMessageIds = emptySet()
            showInChatSearch -> showInChatSearch = false
            else -> replyTo = null
        }
    }

    // Autore di ogni messaggio caricato: serve a dire CHI è citato. Per id E per
    // rumorId, perché il Tipo A cita il rumorId e il Tipo B (che non ne ha) l'id.
    val autorePerId = remember(messages) {
        buildMap {
            messages.forEach { m ->
                put(m.id, m.senderPubkey)
                m.rumorId?.let { put(it, m.senderPubkey) }
            }
        }
    }

    // Purge periodico dei messaggi effimeri scaduti (NIP-40).
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            groupViewModel.purgeExpired()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
            if (selectionActive) {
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
                            val selWireKey = wireKey(singleSelected)
                            var showSelOverflow by remember(singleSelected.id) { mutableStateOf(false) }
                            if (!unconfirmed && !removed && selWireKey != null) {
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
                                replyTo = singleSelected
                                selectedMessageIds = emptySet()
                            }) { Icon(Icons.AutoMirrored.Filled.Reply, stringResource(R.string.common_reply)) }
                            if (singleSelected.content.isNotBlank()) {
                                IconButton(onClick = {
                                    copySensitiveText(shareContext, singleSelected.content)
                                    selectedMessageIds = emptySet()
                                }) { Icon(Icons.Default.ContentCopy, stringResource(R.string.common_copy)) }
                            }
                            IconButton(onClick = {
                                val canDeleteForAll = !unconfirmed && !removed && singleSelected.isOwn && wireKey(singleSelected) != null
                                if (canDeleteForAll) deleteDialogFor = singleSelected
                                else deleteLocalDialogFor = singleSelected
                                selectedMessageIds = emptySet()
                            }) {
                                Icon(
                                    Icons.Default.Delete,
                                    stringResource(R.string.common_delete),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                            Box {
                                IconButton(onClick = { showSelOverflow = true }) {
                                    Icon(Icons.Default.MoreVert, stringResource(R.string.chat_more_actions))
                                }
                                DropdownMenu(expanded = showSelOverflow, onDismissRequest = { showSelOverflow = false }) {
                                    if (!unconfirmed && !removed && selWireKey != null) {
                                        val selPinned = selWireKey in pinnedTargetIds
                                        DropdownMenuItem(
                                            text = { Text(stringResource(if (selPinned) R.string.chat_unpin_message else R.string.chat_pin_message)) },
                                            leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null) },
                                            onClick = {
                                                showSelOverflow = false
                                                groupViewModel.togglePin(selWireKey, desiredPinned = !selPinned)
                                                selectedMessageIds = emptySet()
                                            },
                                        )
                                    }
                                    if (singleSelected.content.isNotBlank() || singleSelected.mediaUrl != null) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.common_forward)) },
                                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Forward, contentDescription = null) },
                                            onClick = {
                                                showSelOverflow = false
                                                forwardMessages = listOf(singleSelected)
                                                selectedMessageIds = emptySet()
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.chat_delivery_details)) },
                                        leadingIcon = { Icon(Icons.Default.Hub, contentDescription = null) },
                                        onClick = {
                                            showSelOverflow = false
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
                                    copySensitiveText(shareContext, textToCopy)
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
                                Icon(
                                    Icons.Default.Delete,
                                    stringResource(R.string.common_delete),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                )
            } else {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                groupName,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium
                            )
                            if (memberCount > 0) {
                                Text(
                                    pluralStringResource(
                                        R.plurals.group_members_count,
                                        memberCount,
                                        memberCount
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
                        }
                    },
                    actions = {
                        Box {
                            IconButton(onClick = { showTimerMenu = true }) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.chat_more_actions),
                                    tint = if (ephemeralSeconds > 0) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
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
                                        onClick = { groupViewModel.setEphemeralTimer(secs); showTimerMenu = false }
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onOpenInfo) {
                            Icon(Icons.Default.Info, stringResource(R.string.group_info))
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
                    senderLabelFor = { row ->
                        if (row.isOwn) youLabel
                        else memberNames[row.senderPubkey] ?: NpubUtils.npubShort(row.senderPubkey)
                    },
                    onJump = groupViewModel::jumpToMessage,
                    onUnpin = if (!unconfirmed && !removed) {
                        { targetId -> groupViewModel.togglePin(targetId, desiredPinned = false) }
                    } else null,
                )
            }
            if (showInChatSearch && !selectionActive) {
                ChatSearchBar(
                    onSearch = { groupViewModel.searchInConversation(it) },
                    onJumpToMessage = groupViewModel::jumpToMessage,
                    onQueryChange = { inChatSearchQuery = it },
                    onClose = { showInChatSearch = false; inChatSearchQuery = "" },
                )
            }
            }
        },
        bottomBar = {
            // L'avviso di gruppo non confermato (FL-03) sta SOPRA l'input, non al
            // suo posto: la chat deve restare usabile mentre si decide.
            Column {
                if (unconfirmed) {
                    UnconfirmedGroupBar(
                        onConfirm = { groupViewModel.confirmGroup() },
                        onLeave = { showLeaveConfirm = true }
                    )
                }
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
                ChatErrorBanner(
                    error = uploadError,
                    onDismiss = groupViewModel::clearUploadError,
                    actionLabelRes = if (uploadOfferUpgrade) R.string.settings_storage_expand else null,
                    onAction = if (uploadOfferUpgrade) {
                        { showBlossomPlanModal = true }
                    } else null,
                )
                if (removed) {
                    RemovedFromGroupBar()
                } else {
                    GroupMessageInputBar(
                        text = inputText,
                        onTextChange = { inputText = it },
                        onSend = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            optimisticText = inputText
                            groupViewModel.sendMessage(inputText, replyTo?.let { wireKey(it) })
                            inputText = ""
                            groupViewModel.saveDraft(groupId, "")
                            replyTo = null
                        },
                        enabled = !selectionActive && !unconfirmed && !uploading && !readingAttachment,
                        busy = uploading || readingAttachment,
                        mentionCandidates = mentionCandidates,
                        onSendMedia = { bytes, mime, name -> groupViewModel.sendMedia(bytes, mime, name) },
                        onPickAttachments = { uris ->
                            groupViewModel.clearUploadError()
                            val wasIdle = pendingAttachment == null && pendingShareQueue.isEmpty()
                            val items = uris.map { uri ->
                                IncomingShare.SharedFile(uri = uri, mimeType = "application/octet-stream", displayName = "upload")
                            }
                            pendingShareQueue = pendingShareQueue + items
                            pendingShareTotal = if (wasIdle) items.size else pendingShareTotal + items.size
                            if (wasIdle) pendingShareIndex = 0
                        },
                        onPhotoCaptured = { bytes ->
                            groupViewModel.clearUploadError()
                            pendingAttachment = SelectedAttachment(
                                bytes = bytes,
                                mime = "image/jpeg",
                                name = "photo-${System.currentTimeMillis()}.jpg",
                            )
                        },
                        onAttachmentError = groupViewModel::reportAttachmentError,
                        onSendLocation = { content -> groupViewModel.sendMessage(content) },
                        replyTo = replyTo,
                        replyToSenderLabel = when {
                            replyTo?.isOwn == true -> stringResource(R.string.chat_you)
                            replyTo != null -> memberNames[replyTo!!.senderPubkey] ?: NpubUtils.npubShort(replyTo!!.senderPubkey)
                            else -> null
                        },
                        onCancelReply = { replyTo = null }
                    )
                }
            }
        }
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .obsidianChatPattern(LocalFlectosDark.current),
        ) {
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
                    is ChatHistoryListItem.UnreadHeader -> Unit // Group read markers remain managed by GroupRepository.
                    is ChatHistoryListItem.CallItem -> CallHistoryRow(item.call)
                    is ChatHistoryListItem.MessageItem -> {
                        val msg = item.message
                        val senderLabel = memberNames[msg.senderPubkey] ?: NpubUtils.npubShort(msg.senderPubkey)
                        // L'autore del messaggio CITATO, non di chi risponde: prima
                        // si usava msg.senderPubkey e la citazione portava il nome
                        // sbagliato (A-UX-4). Se il citato non è fra quelli caricati
                        // non si mette un nome piuttosto che metterne uno falso.
                        val replyToSender = when (msg.replyToIsOwn) {
                            true -> stringResource(R.string.chat_you)
                            false -> msg.replyToId?.let { autorePerId[it] }
                                ?.let { autore -> memberNames[autore] ?: NpubUtils.npubShort(autore) }
                            null -> null
                        }
                        val msgKey = wireKey(msg)
                        val msgReactions = msgKey?.let { reactions[it] }
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = if (msg.isOwn) Alignment.End else Alignment.Start
                        ) {
                            LiveMessageEntrance(
                                animate = msg.id in liveAnimatedIds,
                                isOwn = msg.isOwn,
                            ) {
                                GroupMessageBubble(
                                    message = msg,
                                    isOwn = msg.isOwn,
                                    senderLabel = senderLabel,
                                    isSelected = msg.id in selectedMessageIds,
                                    selectionMode = selectionActive,
                                    mentionNames = mentionHighlightNames,
                                    isHighlighted = highlightedMessageId == msg.id,
                                    isPinned = msgKey?.let { it in pinnedTargetIds } == true,
                                    highlightQuery = if (showInChatSearch) inChatSearchQuery else "",
                                    onOpenReply = { msg.replyToId?.let(groupViewModel::jumpToMessage) },
                                    replyToSenderLabel = replyToSender,
                                    onClick = {
                                        if (selectionActive) {
                                            selectedMessageIds = MultiSelectPolicy.toggle(selectedMessageIds, msg.id)
                                        }
                                    },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        selectedMessageIds = MultiSelectPolicy.toggle(selectedMessageIds, msg.id)
                                    },
                                    onDoubleClick = if (!selectionActive && !unconfirmed && !removed && msgKey != null) {
                                        {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            groupViewModel.sendReaction(msgKey, "❤️")
                                        }
                                    } else null,
                                    onReply = {
                                        replyTo = msg
                                    },
                                    onSenderClick = { profilePubkey = msg.senderPubkey },
                                    onDecryptMedia = { groupViewModel.decryptMediaBytes(it) },
                                    onExternalLinkClick = if (!msg.isOwn && msg.senderPubkey !in savedContactPubkeys) {
                                        { url -> pendingExternalUrl = url }
                                    } else null,
                                    sendState = if (msg.isOwn) sendStates[msg.id] else null,
                                    onRetry = { groupViewModel.retrySend(msg.id) },
                                )
                            }
                            if (!msgReactions.isNullOrEmpty()) {
                                ReactionRow(msgReactions.values.map { it.emoji })
                            }
                        }
                    }
                }
            }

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
                if (history.hasNewer || !history.followingLatest) groupViewModel.latestMessages()
                else scope.launch { listState.animateScrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
            },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
        }
    }

    // Dialog profilo Nostr (click sul nome mittente di un membro)
    profilePubkey?.let { pk ->
        val pendingIdentityChange by remember(pk) {
            groupViewModel.observePendingIdentityChange(pk)
        }.collectAsStateWithLifecycle(initialValue = null)
        val isSelf = pk == groupViewModel.myPublicKey
        ProfileDialog(
            pubkey = pk,
            profile = memberProfiles[pk],
            nickname = memberNicknames[pk],
            showExternalAvatars = showExternalAvatars,
            onCopyNpub = {
                scope.launch {
                    clipboard.setClipEntry(
                        ClipEntry(ClipData.newPlainText("flectos", NpubUtils.npub(pk)))
                    )
                }
            },
            selfPubkey = groupViewModel.myPublicKey,
            onCopySafetyNumber = { numero ->
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("flectos", numero)))
                }
            },
            onDismiss = { profilePubkey = null },
            isBlocked = pk in blockedPubkeys,
            onToggleBlock = { groupViewModel.toggleBlock(pk) },
            isVerified = pk.lowercase() in verifiedPubkeys,
            onToggleVerified = { groupViewModel.toggleVerified(pk) },
            pendingIdentityChange = if (!isSelf) pendingIdentityChange else null,
            onAcknowledgeIdentityChange = if (!isSelf) { { groupViewModel.acknowledgeIdentityChange(pk) } } else null,
            isContact = pk in savedContactPubkeys,
            onToggleContact = { groupViewModel.toggleSaveContact(pk) }
        )
    }

    // FL-03: "Esci" dall'avviso di gruppo non confermato. Stesso percorso dello
    // "esci dal gruppo" esistente (GroupRepository.leaveGroup marca il tombstone
    // leftGroups PRIMA di cancellare in locale): senza il tombstone il replay
    // dell'invito dai relay ricrea il gruppo e l'avviso torna al reload.
    if (showMediaGallery) {
        ChatMediaGallerySheet(
            loadMedia = { groupViewModel.loadConversationMedia() },
            decryptMedia = { msg -> groupViewModel.decryptMediaBytes(msg) },
            onDismiss = { showMediaGallery = false },
            onJumpToMessage = { msgId -> groupViewModel.jumpToMessage(msgId) },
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
                groupViewModel.sendMedia(att.bytes, att.mime, att.name, compressOverride = compress, stripMetadata = stripMetadata)
            },
        )
    }

    pendingUnstrippedAttachment?.let { pending ->
        UnstrippedMetadataConfirmDialog(
            fileName = pending.fileName,
            onConfirm = groupViewModel::confirmSendUnstripped,
            onDismiss = groupViewModel::cancelSendUnstripped,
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
                groupViewModel.clearUploadError()
            },
        )
    }

    if (forwardMessages.isNotEmpty()) {
        val myPk = groupViewModel.myPublicKey
        val forwardTargets = remember(conversationsForForward, myPk, savedMessagesTitle) {
            val base = conversationsForForward.filter { it.first != myPk }
            if (myPk != null) listOf(myPk to savedMessagesTitle) + base else base
        }
        ForwardDialog(
            conversations = forwardTargets,
            groups = groupsForForward,
            onDismiss = { forwardMessages = emptyList() },
            onConfirmContact = { targetPubkey ->
                forwardMessages.forEach { groupViewModel.forwardMessageToContact(it, targetPubkey) }
                forwardMessages = emptyList()
            },
            onConfirmGroup = { targetGroupId ->
                forwardMessages.forEach { groupViewModel.forwardMessageToGroup(it, targetGroupId) }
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
                    selectedMessages.forEach { groupViewModel.deleteMessage(it.id) }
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

    if (showLeaveConfirm) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirm = false },
            title = { Text(stringResource(R.string.conv_leave_group_title)) },
            text = { Text(stringResource(R.string.group_leave_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showLeaveConfirm = false
                    groupViewModel.leaveGroup(onBack)
                }) { Text(stringResource(R.string.conv_leave), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveConfirm = false }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    // Picker emoji per reagire al messaggio di gruppo selezionato (Tipo A)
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
                                    wireKey(target)?.let { groupViewModel.sendReaction(it, emoji) }
                                    reactingTo = null
                                }
                                .padding(8.dp)
                        )
                    }
                }
            }
        )
    }

    // Dialog eliminazione di un messaggio proprio: per me (locale) o per tutti (best-effort).
    deleteDialogFor?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteDialogFor = null },
            title = { Text(stringResource(R.string.chat_delete_message)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.group_delete_for_everyone_body))
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = {
                            groupViewModel.deleteForEveryone(target)
                            deleteDialogFor = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.chat_delete_for_everyone), color = MaterialTheme.colorScheme.error) }
                    TextButton(
                        onClick = {
                            groupViewModel.deleteMessage(target.id)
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

    deliveryFor?.let { target ->
        val traces by groupViewModel.deliveryTraces.collectAsStateWithLifecycle()
        DeliveryDetailsDialog(
            trace = groupViewModel.deliveryTraceFor(target.id, traces),
            isOwn = target.isOwn,
            onDismiss = { deliveryFor = null },
        )
    }

    deleteLocalDialogFor?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteLocalDialogFor = null },
            title = { Text(stringResource(R.string.chat_delete_message)) },
            text = { Text(stringResource(R.string.confirm_delete_message_body)) },
            confirmButton = {
                TextButton(onClick = {
                    groupViewModel.deleteMessage(target.id)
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
}
