package com.flectos.ui.chat

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.flectos.R
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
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
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ─── Modello lista ────────────────────────────────────────────────────────────

private sealed interface GroupChatListItem {
    data class DateHeader(val date: String) : GroupChatListItem
    data class MessageItem(val message: MessageEntity) : GroupChatListItem
}

private fun List<MessageEntity>.toGroupChatListItems(locale: Locale): List<GroupChatListItem> {
    // Formato di sistema per la lingua in uso: «5 marzo 2026» / «March 5, 2026».
    val formatter = java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG, locale)
    var lastDate = ""
    return buildList {
        for (msg in this@toGroupChatListItems) {
            val date = formatter.format(Date(msg.createdAt * 1000))
            if (date != lastDate) {
                add(GroupChatListItem.DateHeader(date))
                lastDate = date
            }
            add(GroupChatListItem.MessageItem(msg))
        }
    }
}

// ─── GroupChatScreen ──────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupChatScreen(
    groupId: String,
    onBack: () -> Unit,
    onOpenInfo: () -> Unit,
    groupViewModel: GroupViewModel = hiltViewModel()
) {
    val activeGroup by groupViewModel.activeGroup.collectAsState()
    val messages by groupViewModel.groupMessages.collectAsState()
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
    var optimisticText by remember { mutableStateOf<String?>(null) }
    var replyTo by remember { mutableStateOf<MessageEntity?>(null) }
    var selectedMessage by remember { mutableStateOf<MessageEntity?>(null) }
    var profilePubkey by remember { mutableStateOf<String?>(null) }

    val memberProfiles by groupViewModel.memberProfiles.collectAsState()
    val memberNicknames by groupViewModel.memberNicknames.collectAsState()
    val showExternalAvatars by groupViewModel.showExternalAvatars.collectAsState()
    val blockedPubkeys by groupViewModel.blockedPubkeys.collectAsState()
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
    val chatItems = remember(messages, locale) { messages.toGroupChatListItems(locale) }

    // Mappa pubkey → nome visualizzato dai membri caricati
    // Nomi membri con l'ordine UNICO (nickname → display_name → name → nip05 → npub).
    val memberNames by groupViewModel.memberNames.collectAsState()

    LaunchedEffect(groupId) {
        groupViewModel.openGroup(groupId)
    }

    DisposableEffect(groupId) {
        onDispose { groupViewModel.closeGroup() }
    }

    // Auto-scroll all'ultimo messaggio o all'arrivo di ottimistico
    LaunchedEffect(chatItems.size, optimisticText) {
        val lastIndex = chatItems.size + (if (optimisticText != null) 1 else 0) - 1
        if (lastIndex < 0) return@LaunchedEffect
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        if (optimisticText != null || lastVisible >= lastIndex - 2) {
            listState.animateScrollToItem(lastIndex)
        }
    }

    // Cancella la bolla ottimistica non appena il messaggio reale arriva
    LaunchedEffect(messages.size) { optimisticText = null }

    // Purge periodico dei messaggi effimeri scaduti (NIP-40).
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            groupViewModel.purgeExpired()
        }
    }

    Scaffold(
        topBar = {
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
                        // Timer messaggi effimeri (NIP-40): locale per-gruppo.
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
                                GROUP_EPHEMERAL_OPTIONS.forEach { (label, secs) ->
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
                        onSendMedia = { bytes, mime, name -> groupViewModel.sendMedia(bytes, mime, name) },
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
                        is GroupChatListItem.DateHeader -> "date_${item.date}"
                        is GroupChatListItem.MessageItem -> item.message.id
                    }
                }
            ) { item ->
                when (item) {
                    is GroupChatListItem.DateHeader -> GroupDateSeparator(item.date)
                    is GroupChatListItem.MessageItem -> {
                        val msg = item.message
                        val senderLabel = memberNames[msg.senderPubkey] ?: NpubUtils.npubShort(msg.senderPubkey)
                        val replyToSender = when (msg.replyToIsOwn) {
                            true -> stringResource(R.string.chat_you)
                            false -> memberNames[msg.senderPubkey] ?: NpubUtils.npubShort(msg.senderPubkey)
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
                                onDecryptMedia = { groupViewModel.decryptMediaBytes(it) }
                            )
                            if (!msgReactions.isNullOrEmpty()) {
                                GroupReactionRow(msgReactions.values.map { it.emoji })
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
            isContact = pk in savedContactPubkeys,
            onToggleContact = { groupViewModel.toggleSaveContact(pk) }
        )
    }

    // FL-03: "Esci" dall'avviso di gruppo non confermato. Stesso percorso dello
    // "esci dal gruppo" esistente (GroupRepository.leaveGroup marca il tombstone
    // leftGroups PRIMA di cancellare in locale): senza il tombstone il replay
    // dell'invito dai relay ricrea il gruppo e l'avviso torna al reload.
    if (showLeaveConfirm) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirm = false },
            title = { Text(stringResource(R.string.conv_leave_group_title)) },
            text = { Text(stringResource(R.string.group_leave_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showLeaveConfirm = false
                    groupViewModel.leaveGroup()
                    onBack()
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
                    GROUP_QUICK_REACTIONS.forEach { emoji ->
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

private val GROUP_QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

private val GROUP_EPHEMERAL_OPTIONS = listOf(
    R.string.chat_ephemeral_off to 0,
    R.string.chat_ephemeral_1h to 3600,
    R.string.chat_ephemeral_1d to 86400,
    R.string.chat_ephemeral_1w to 604800,
)

@Composable
private fun GroupReactionRow(emojis: List<String>) {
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

// ─── GroupMessageBubble ───────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupMessageBubble(
    message: MessageEntity,
    isOwn: Boolean,
    senderLabel: String,
    isSelected: Boolean,
    replyToSenderLabel: String? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onReply: () -> Unit,
    onSenderClick: (() -> Unit)? = null,
    onDecryptMedia: (suspend (MessageEntity) -> ByteArray)? = null
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val swipeThresholdPx = remember(density) { with(density) { 80.dp.toPx() } }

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
        targetValue = if (isSelected)
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        else Color.Transparent,
        animationSpec = tween(durationMillis = 400),
        label = "group_bubble_bg"
    )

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

        Box(modifier = Modifier.fillMaxWidth()) {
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
                                    message.content,
                                    color = textColor,
                                    style = MaterialTheme.typography.bodyMedium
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
                                formatGroupMessageTime(message.createdAt),
                                color = textColor.copy(alpha = 0.75f),
                                style = MaterialTheme.typography.labelSmall
                            )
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
}

// ─── GroupDateSeparator ───────────────────────────────────────────────────────

@Composable
private fun GroupDateSeparator(date: String) {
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

// ─── GroupMessageInputBar ─────────────────────────────────────────────────────

@Composable
private fun GroupReplyPreviewBanner(senderLabel: String, previewText: String, onDismiss: () -> Unit) {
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
private fun GroupMessageInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    enabled: Boolean,
    onSendMedia: (bytes: ByteArray, mimeType: String, fileName: String) -> Unit = { _, _, _ -> },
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
    Column {
        if (replyTo != null && replyToSenderLabel != null) {
            GroupReplyPreviewBanner(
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
                    onClick = { fileLauncher.launch(arrayOf("image/*", "video/*", "audio/*", "application/pdf", "text/plain", "application/zip")) },
                    enabled = enabled,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(Icons.Default.AttachFile, stringResource(R.string.chat_attach_file),
                        tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                               else MaterialTheme.colorScheme.outline)
                }
                OutlinedTextField(
                    value = text,
                    // Nessun cap di lunghezza (parità col web): un paste lungo non
                    // va scartato. Il limite reale è NIP-44 (65535 byte) lato invio.
                    onValueChange = { onTextChange(it) },
                    placeholder = { Text(stringResource(R.string.chat_input_placeholder)) },
                    modifier = Modifier.weight(1f).focusRequester(focusRequester),
                    enabled = enabled,
                    maxLines = 5,
                    shape = RoundedCornerShape(24.dp),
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

@Composable
private fun formatGroupMessageTime(epochSeconds: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return java.text.DateFormat
        .getTimeInstance(java.text.DateFormat.SHORT, locale)
        .format(Date(epochSeconds * 1000))
}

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
