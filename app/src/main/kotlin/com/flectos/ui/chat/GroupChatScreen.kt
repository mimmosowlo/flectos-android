package com.flectos.ui.chat

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.flectos.R
import com.flectos.ui.navigation.IncomingShare
import com.flectos.util.AttachmentTooLargeException
import com.flectos.util.ErroreUi
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.data.local.entities.MessageEntity
import com.flectos.domain.crypto.NpubUtils
import com.flectos.ui.profile.ProfileDialog
import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import java.util.*
import kotlinx.coroutines.launch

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
    val uploading by groupViewModel.uploading.collectAsState()
    val uploadProgress by groupViewModel.uploadProgress.collectAsState()
    val uploadError by groupViewModel.uploadError.collectAsState()
    val groupActionError by groupViewModel.groupActionError.collectAsState()
    GroupActionErrorToast(groupActionError, groupViewModel::clearGroupActionError)
    val activeGroup by groupViewModel.activeGroup.collectAsState()
    val history by groupViewModel.history.collectAsState()
    val sendStates by groupViewModel.sendStates.collectAsState()
    val messages = history.messages
    val historyMissing by groupViewModel.historyMissing.collectAsState()
    HistoryMissingToast(historyMissing, groupViewModel::dismissHistoryMissing)
    val members by groupViewModel.members.collectAsState()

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
    var inputText by remember { mutableStateOf("") }
    var pendingAttachment by remember { mutableStateOf<SelectedAttachment?>(null) }
    var showMediaGallery by remember { mutableStateOf(false) }
    var showInChatSearch by remember { mutableStateOf(false) }
    var inChatSearchQuery by remember { mutableStateOf("") }
    val shareContext = LocalContext.current
    val pendingGroupShare by IncomingShare.pendingForGroup.collectAsState()
    LaunchedEffect(pendingGroupShare, groupId) {
        val payload = IncomingShare.consumeForGroup(groupId) ?: return@LaunchedEffect
        when (payload) {
            is IncomingShare.SharedPayload.Text -> {
                inputText = if (inputText.isBlank()) payload.text else "$inputText\n${payload.text}"
            }
            is IncomingShare.SharedPayload.File -> {
                try {
                    val selected = readAttachmentFromUri(
                        resolver = shareContext.contentResolver,
                        uri = payload.uri,
                        fallbackMime = payload.mimeType,
                        fallbackName = payload.displayName,
                    )
                    pendingAttachment = selected
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: AttachmentTooLargeException) {
                    groupViewModel.reportAttachmentError(ErroreUi(R.string.chat_attachment_too_large))
                } catch (_: Exception) {
                    groupViewModel.reportAttachmentError(ErroreUi(R.string.chat_attachment_read_failed))
                }
            }
        }
    }
    var optimisticText by remember { mutableStateOf<String?>(null) }
    var replyTo by remember { mutableStateOf<MessageEntity?>(null) }
    var selectedMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var highlightedMessageId by remember { mutableStateOf<String?>(null) }
    var profilePubkey by remember { mutableStateOf<String?>(null) }

    val memberProfiles by groupViewModel.memberProfiles.collectAsState()
    val memberNicknames by groupViewModel.memberNicknames.collectAsState()
    val showExternalAvatars by groupViewModel.showExternalAvatars.collectAsState()
    val compressPhotos by groupViewModel.compressPhotos.collectAsState()
    val blockedPubkeys by groupViewModel.blockedPubkeys.collectAsState()
    val verifiedPubkeys by groupViewModel.verifiedPubkeys.collectAsState()
    val savedContactPubkeys by groupViewModel.savedContactPubkeys.collectAsState()
    val reactions by groupViewModel.reactions.collectAsState()
    var reactingTo by remember { mutableStateOf<MessageEntity?>(null) }
    var deleteDialogFor by remember { mutableStateOf<MessageEntity?>(null) }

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
    val ephemeralSeconds by groupViewModel.ephemeralSeconds.collectAsState()
    var showTimerMenu by remember { mutableStateOf(false) }

    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current

    // La lingua fra le chiavi del `remember`, o le date restano indietro al cambio.
    val locale = LocalConfiguration.current.locales[0]
    val chatItems = remember(messages, locale) { messages.toHistoryListItems(locale = locale) }

    // Mappa pubkey → nome visualizzato dai membri caricati
    // Nomi membri con l'ordine UNICO (nickname → display_name → name → nip05 → npub).
    val memberNames by groupViewModel.memberNames.collectAsState()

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
        topBar = {
            Column {
            if (selectedMessage != null) {
                TopAppBar(
                    title = { Text(stringResource(R.string.chat_selected_one)) },
                    navigationIcon = {
                        IconButton(onClick = { selectedMessage = null }) {
                            Icon(Icons.Default.Close, stringResource(R.string.chat_clear_selection))
                        }
                    },
                    actions = {
                        // Reazione: Tipo A se il messaggio ha rumorId, Tipo B sempre (target = id).
                        if (!unconfirmed && !removed && selectedMessage?.let { wireKey(it) } != null) {
                            IconButton(onClick = {
                                reactingTo = selectedMessage
                                selectedMessage = null
                            }) { Text("😊", style = MaterialTheme.typography.titleMedium) }
                        }
                        IconButton(onClick = {
                            replyTo = selectedMessage
                            selectedMessage = null
                        }) { Icon(Icons.AutoMirrored.Filled.Reply, stringResource(R.string.common_reply)) }
                        // Elimina: messaggio proprio → scelta per me / per tutti; altrimenti locale.
                        IconButton(onClick = {
                            val sel = selectedMessage!!
                            val canDeleteForAll = !unconfirmed && !removed && sel.isOwn && wireKey(sel) != null
                            if (canDeleteForAll) deleteDialogFor = sel
                            else groupViewModel.deleteMessage(sel.id)
                            selectedMessage = null
                        }) {
                            Icon(
                                Icons.Default.Delete,
                                stringResource(R.string.common_delete),
                                tint = MaterialTheme.colorScheme.error
                            )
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
            if (showInChatSearch && selectedMessage == null) {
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
                ChatErrorBanner(uploadError, groupViewModel::clearUploadError)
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
                            replyTo = null
                        },
                        enabled = selectedMessage == null && !unconfirmed,
                        onSendMedia = { bytes, mime, name -> pendingAttachment = SelectedAttachment(bytes, mime, name) },
                        onAttachmentError = groupViewModel::reportAttachmentError,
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
        Box(Modifier.fillMaxSize().padding(padding)) {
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
                        val msgReactions = wireKey(msg)?.let { reactions[it] }
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = if (msg.isOwn) Alignment.End else Alignment.Start
                        ) {
                            GroupMessageBubble(
                                message = msg,
                                isOwn = msg.isOwn,
                                senderLabel = senderLabel,
                                isSelected = selectedMessage?.id == msg.id,
                                isHighlighted = highlightedMessageId == msg.id,
                                highlightQuery = if (showInChatSearch) inChatSearchQuery else "",
                                onOpenReply = { msg.replyToId?.let(groupViewModel::jumpToMessage) },
                                replyToSenderLabel = replyToSender,
                                onClick = { if (selectedMessage != null) selectedMessage = null },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    selectedMessage = msg
                                },
                                onReply = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    replyTo = msg
                                },
                                onSenderClick = { profilePubkey = msg.senderPubkey },
                                onDecryptMedia = { groupViewModel.decryptMediaBytes(it) },
                                sendState = if (msg.isOwn) sendStates[msg.id] else null,
                                onRetry = { groupViewModel.retrySend(msg.id) },
                            )
                            if (!msgReactions.isNullOrEmpty()) {
                                ReactionRow(msgReactions.values.map { it.emoji })
                            }
                        }
                    }
                }
            }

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
                if (history.hasNewer || !history.followingLatest) groupViewModel.latestMessages()
                else scope.launch { listState.animateScrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
            },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
        }
    }

    // Dialog profilo Nostr (click sul nome mittente di un membro)
    profilePubkey?.let { pk ->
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
            onDismiss = { pendingAttachment = null },
            onSend = { compress ->
                pendingAttachment = null
                groupViewModel.sendMedia(att.bytes, att.mime, att.name, compressOverride = compress)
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
            text = { Text(stringResource(R.string.group_delete_for_everyone_body)) },
            confirmButton = {
                TextButton(onClick = {
                    groupViewModel.deleteForEveryone(target)
                    deleteDialogFor = null
                }) { Text(stringResource(R.string.chat_delete_for_everyone), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = {
                    groupViewModel.deleteMessage(target.id)
                    deleteDialogFor = null
                }) { Text(stringResource(R.string.chat_delete_for_me)) }
            }
        )
    }
}

// ─── GroupMessageBubble ───────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupMessageBubble(
    message: MessageEntity,
    isOwn: Boolean,
    senderLabel: String,
    isSelected: Boolean,
    isHighlighted: Boolean = false,
    highlightQuery: String = "",
    replyToSenderLabel: String? = null,
    onOpenReply: () -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onReply: () -> Unit,
    onSenderClick: (() -> Unit)? = null,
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

        ChatBubbleGestureRow(isOwn, isSelected, isHighlighted, onClick, onLongClick, onReply) {
                Surface(
                    shape = RoundedCornerShape(
                        topStart = 16.dp, topEnd = 16.dp,
                        bottomStart = if (isOwn) 16.dp else 4.dp,
                        bottomEnd = if (isOwn) 4.dp else 16.dp
                    ),
                    color = bubbleColor,
                    modifier = Modifier.widthIn(max = 280.dp)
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
                            DecryptedMediaContent(message, isOwn, textColor, onDecryptMedia)
                        }

                        if (message.content.isNotBlank()) {
                            // Solo il testo è selezionabile: media, controlli e la bolla
                            // stessa restano fuori, per non degradare scroll e long-press.
                            SelectionContainer {
                                Text(
                                    text = highlightSearchQuery(
                                        androidx.compose.ui.text.AnnotatedString(message.content),
                                        highlightQuery,
                                        isOwn,
                                    ),
                                    color = textColor,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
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
                            // Come nella chat 1:1: la spunta solo quando un relay ha
                            // accettato ogni evento del messaggio (vedi OutboxRepository).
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
}

// ─── GroupDateSeparator ───────────────────────────────────────────────────────

// ─── GroupMessageInputBar ─────────────────────────────────────────────────────

@Composable
private fun GroupMessageInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    enabled: Boolean,
    onSendMedia: (bytes: ByteArray, mimeType: String, fileName: String) -> Unit = { _, _, _ -> },
    onAttachmentError: (ErroreUi) -> Unit,
    replyTo: MessageEntity? = null,
    replyToSenderLabel: String? = null,
    onCancelReply: () -> Unit = {}
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val attachmentPicker = rememberAttachmentPicker(onSendMedia, onAttachmentError)
    Column {
        if (replyTo != null && replyToSenderLabel != null) {
            ReplyPreviewBanner(
                senderLabel = replyToSenderLabel,
                previewText = replyTo.content,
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
                ChatComposerField(
                    value = text,
                    // Nessun cap di lunghezza (parità col web): un paste lungo non
                    // va scartato. Il limite reale è NIP-44 (65535 byte) lato invio.
                    onValueChange = { onTextChange(it) },
                    modifier = Modifier.weight(1f).focusRequester(focusRequester),
                    enabled = enabled,
                )
                Spacer(Modifier.width(4.dp))
                FilledIconButton(
                    onClick = {
                        onSend()
                        // FilledIconButton è focusable: toccarlo ruba il focus IME al
                        // campo di testo e chiude la tastiera. Lo si riporta sul campo.
                        focusRequester.requestFocus()
                        keyboardController?.show()
                    },
                    enabled = text.isNotBlank() && enabled
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.common_send))
                }
            }
        }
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
private fun RemovedFromGroupBar() {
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
private fun UnconfirmedGroupBar(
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
