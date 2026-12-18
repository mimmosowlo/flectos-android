package com.flectos.ui.conversations

import com.flectos.ui.navigation.IncomingContact
import com.flectos.ui.navigation.IncomingShare
import com.flectos.ui.contacts.QrScanDialog
import com.flectos.domain.contact.ContactInput
import com.flectos.domain.contact.ContactInputParser
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.activity.compose.BackHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.flectos.R
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.PendingGroupInviteEntity
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.data.remote.RelayStatus
import com.flectos.domain.DisplayNameResolver
import com.flectos.data.repository.GroupRepository
import com.flectos.ui.theme.FlectosBrand
import com.flectos.ui.theme.FlectosLogoChip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import android.widget.Toast
import com.flectos.ui.chat.GroupActionErrorToast
import com.flectos.ui.chat.GroupViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationListScreen(
    onOpenChat: (pubkey: String, messageId: String?) -> Unit,
    onOpenGroup: (groupId: String, messageId: String?) -> Unit,
    onNewGroup: () -> Unit,
    onOpenDrive: () -> Unit = {},
    viewModel: ConversationViewModel = hiltViewModel(),
    groupViewModel: GroupViewModel = hiltViewModel()
) {
    val conversations by viewModel.conversations.collectAsState()
    val relayStatuses by viewModel.relayStatuses.collectAsState()
    val nicknames by viewModel.nicknames.collectAsState()
    val profiles by viewModel.profiles.collectAsState()
    val messageSearchResults by viewModel.messageSearchResults.collectAsState()
    val groups by groupViewModel.groups.collectAsState()
    val pendingInvites by viewModel.pendingGroupInvites.collectAsState()
    val inviteError by viewModel.groupActionError.collectAsState()
    val groupActionError by groupViewModel.groupActionError.collectAsState()
    GroupActionErrorToast(inviteError, viewModel::clearGroupActionError)
    GroupActionErrorToast(groupActionError, groupViewModel::clearGroupActionError)
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsState()
    val showConversationPreview by viewModel.showConversationPreview.collectAsState()
    val pinnedIds by viewModel.pinnedConversations.collectAsState()
    val mutedIds by viewModel.mutedConversations.collectAsState()
    val availableBackup by viewModel.availableBackup.collectAsState()
    val restoringBackup by viewModel.restoringBackup.collectAsState()
    val backupRestoreFailed by viewModel.backupRestoreFailed.collectAsState()
    val isConnectingRelays by viewModel.isConnectingRelays.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val myPubkey = viewModel.myPubkey
    val savedMessagesTitle = stringResource(R.string.saved_messages_title)
    var showNewChatDialog by remember { mutableStateOf(false) }
    // Testo con cui aprire "Nuova chat" (link nostr:, Condividi, QR).
    var newChatInitial by remember { mutableStateOf("") }
    val incomingContact by IncomingContact.pending.collectAsState()
    LaunchedEffect(incomingContact) {
        IncomingContact.consume()?.let { text ->
            newChatInitial = text
            showNewChatDialog = true
        }
    }
    val incomingShare by IncomingShare.pendingPick.collectAsState()
    var showNicknameDialogFor by remember { mutableStateOf<String?>(null) }
    var showLeaveGroupConfirmFor by remember { mutableStateOf<GroupEntity?>(null) }
    var actionMenuChatPubkey by remember { mutableStateOf<String?>(null) }
    var actionMenuGroup by remember { mutableStateOf<GroupEntity?>(null) }

    var searchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableIntStateOf(0) } // 0 = tutte, 1 = non lette, 2 = gruppi
    val searchFocusRequester = remember { FocusRequester() }

    val unreadChatsCount by remember(conversations, groups) {
        derivedStateOf {
            conversations.count { it.unreadCount > 0 } + groups.count { it.unreadCount > 0 }
        }
    }

    val filteredConversations by remember(savedMessagesTitle, myPubkey, pinnedIds, activeFilter) {
        derivedStateOf {
            val base = if (searchQuery.isBlank()) conversations
            else conversations.filter { conv ->
                val isSelf = myPubkey != null && conv.contactPubkey == myPubkey
                val name = if (isSelf) savedMessagesTitle
                else DisplayNameResolver.resolve(nicknames[conv.contactPubkey], profiles[conv.contactPubkey], conv.contactPubkey)
                name.contains(searchQuery, ignoreCase = true) ||
                conv.lastMessage.contains(searchQuery, ignoreCase = true)
            }
            val scoped = when {
                searchActive -> base
                activeFilter == 1 -> base.filter { it.unreadCount > 0 }
                activeFilter == 2 -> emptyList()
                else -> base
            }
            com.flectos.data.local.RelayRepository.sortPinnedFirst(scoped, pinnedIds) { it.contactPubkey }
        }
    }
    val sortedGroups = remember(groups, pinnedIds, activeFilter, searchActive) {
        val scoped = if (!searchActive && activeFilter == 1) groups.filter { it.unreadCount > 0 } else groups
        com.flectos.data.local.RelayRepository.sortPinnedFirst(scoped, pinnedIds) { it.groupId }
    }

    // Ricerca nei messaggi con debounce di 300ms
    LaunchedEffect(searchQuery) {
        if (searchQuery.length >= 2) {
            delay(300)
            viewModel.searchInMessages(searchQuery)
        } else {
            viewModel.clearMessageSearch()
        }
    }

    LaunchedEffect(searchActive) {
        if (searchActive) searchFocusRequester.requestFocus()
    }

    LaunchedEffect(groups.isEmpty(), activeFilter) {
        if (groups.isEmpty() && activeFilter == 2) activeFilter = 0
    }

    BackHandler(enabled = searchActive) {
        searchActive = false
        searchQuery = ""
        viewModel.clearMessageSearch()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searchActive) {
                        TextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text(stringResource(R.string.conv_search_placeholder)) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocusRequester),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FlectosLogoChip(size = 30.dp, corner = 15.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold)
                        }
                    }
                },
                navigationIcon = {
                    if (searchActive) {
                        IconButton(onClick = {
                            searchActive = false
                            searchQuery = ""
                            viewModel.clearMessageSearch()
                        }) {
                            Icon(Icons.Default.Close, stringResource(R.string.conv_close_search))
                        }
                    }
                },
                actions = {
                    if (!searchActive) {
                        IconButton(onClick = { searchActive = true }) {
                            Icon(Icons.Default.Search, stringResource(R.string.conv_search))
                        }
                        RelayStatusBar(relayStatuses)
                        Spacer(Modifier.width(4.dp))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                // windowInsets = 0: la status bar è già riservata dallo Scaffold
                // esterno di HomeShell, altrimenti il TopAppBar la conta due volte.
                windowInsets = WindowInsets(0, 0, 0, 0)
            )
        },
        floatingActionButton = {
            if (!searchActive) {
                val fabShape = RoundedCornerShape(18.dp)
                Row(
                    modifier = Modifier
                        .shadow(10.dp, fabShape)
                        .clip(fabShape)
                        .background(FlectosBrand.gradient())
                        .clickable { newChatInitial = ""; showNewChatDialog = true }
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = FlectosBrand.onGradient())
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(R.string.conv_new_chat),
                        color = FlectosBrand.onGradient(),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        val hasResults = filteredConversations.isNotEmpty() || messageSearchResults.isNotEmpty() || (sortedGroups.isNotEmpty() && !searchActive) || (pendingInvites.isNotEmpty() && !searchActive && activeFilter == 0)
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { viewModel.refreshRelays() },
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
        Column(Modifier.fillMaxSize()) {
            AnimatedVisibility(visible = isConnectingRelays && !searchActive) {
                Column(Modifier.fillMaxWidth()) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    )
                    Text(
                        text = stringResource(R.string.conv_syncing_relays),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                            .padding(vertical = 4.dp),
                    )
                }
            }
            if (!searchActive && (conversations.isNotEmpty() || groups.isNotEmpty())) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = activeFilter == 0,
                        onClick = { activeFilter = 0 },
                        label = { Text(stringResource(R.string.conv_filter_all)) },
                    )
                    FilterChip(
                        selected = activeFilter == 1,
                        onClick = { activeFilter = 1 },
                        label = {
                            val base = stringResource(R.string.conv_filter_unread)
                            Text(if (unreadChatsCount > 0) "$base ($unreadChatsCount)" else base)
                        },
                    )
                    if (groups.isNotEmpty()) {
                        FilterChip(
                            selected = activeFilter == 2,
                            onClick = { activeFilter = 2 },
                            label = { Text(stringResource(R.string.conv_filter_groups)) },
                        )
                    }
                }
            }
        if (!hasResults) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 32.dp)
                ) {
                    if (!searchActive && activeFilter == 1 && (conversations.isNotEmpty() || groups.isNotEmpty())) {
                        Text(
                            stringResource(R.string.conv_filter_empty_unread),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (searchActive && conversations.isNotEmpty()) {
                        Text("🔍", fontSize = 40.sp)
                        Spacer(Modifier.height(16.dp))
                        Text(stringResource(R.string.conv_no_results), style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.conv_no_results_query, searchQuery),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.outline,
                            textAlign = TextAlign.Center
                        )
                    } else {
                        Text("⚡", fontSize = 48.sp)
                        Spacer(Modifier.height(16.dp))
                        Text(stringResource(R.string.conv_empty_title), style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.conv_empty_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.outline,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(24.dp))
                        Button(onClick = { newChatInitial = ""; showNewChatDialog = true }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.conv_start_chat))
                        }
                        if (myPubkey != null) {
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(onClick = { onOpenChat(myPubkey, null) }) {
                                Icon(Icons.Default.Bookmark, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(savedMessagesTitle)
                            }
                        }
                        availableBackup?.let { ptr ->
                            Spacer(Modifier.height(20.dp))
                            GuidedBackupRestoreCard(
                                createdAtSec = ptr.createdAt,
                                restoring = restoringBackup,
                                failed = backupRestoreFailed,
                                onRestore = { viewModel.restoreAvailableBackup() },
                                onDismiss = { viewModel.dismissBackupBanner() },
                            )
                        }
                    }
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                if (!searchActive) {
                    availableBackup?.let { ptr ->
                        item(key = "guided_backup_restore") {
                            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                GuidedBackupRestoreCard(
                                    createdAtSec = ptr.createdAt,
                                    restoring = restoringBackup,
                                    failed = backupRestoreFailed,
                                    onRestore = { viewModel.restoreAvailableBackup() },
                                    onDismiss = { viewModel.dismissBackupBanner() },
                                )
                            }
                        }
                    }
                }
                // Inviti di gruppo in attesa di consenso (Accept/Decline). Sezione
                // sempre in cima quando non si cerca, parità web. Nascosta durante
                // la ricerca per non confondere con i risultati.
                if (pendingInvites.isNotEmpty() && !searchActive) {
                    item(key = "invites_header") {
                        Text(
                            stringResource(R.string.conv_invites_header),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    items(pendingInvites, key = { "invite_${it.groupId}_${it.senderPubkey}" }) { invite ->
                        PendingInviteItem(
                            invite = invite,
                            inviterName = DisplayNameResolver.resolve(
                                nicknames[invite.senderPubkey],
                                profiles[invite.senderPubkey],
                                invite.senderPubkey,
                            ),
                            inviterPicture = profiles[invite.senderPubkey]?.picture,
                            showExternalAvatars = showExternalAvatars,
                            onAccept = { viewModel.acceptPendingInvite(invite.groupId, invite.senderPubkey) },
                            onDecline = { viewModel.declinePendingInvite(invite.groupId, invite.senderPubkey) },
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                            thickness = 0.5.dp, modifier = Modifier.padding(start = 72.dp)
                        )
                    }
                }
                if (searchActive && messageSearchResults.isNotEmpty()) {
                    item(key = "msg_header") {
                        Text(
                            stringResource(R.string.conv_messages_header),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    items(messageSearchResults, key = { "msg_${it.messageId}" }) { result ->
                        val isSelfHit = result.groupId == null && myPubkey != null && result.conversationId == myPubkey
                        val contactName = groups.firstOrNull { it.groupId == result.groupId }?.name
                            ?: if (isSelfHit) savedMessagesTitle
                            else DisplayNameResolver.resolve(nicknames[result.conversationId], profiles[result.conversationId], result.conversationId)
                        MessageSearchResultItem(
                            result = result,
                            contactName = contactName,
                            profile = profiles[result.conversationId],
                            isSelfChat = isSelfHit,
                            showExternalAvatars = showExternalAvatars,
                            query = searchQuery,
                            onClick = {
                                val group = result.groupId
                                if (group == null) onOpenChat(result.conversationId, result.messageId)
                                else onOpenGroup(group, result.messageId)
                            }
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                            thickness = 0.5.dp, modifier = Modifier.padding(start = 72.dp)
                        )
                    }
                    item(key = "conv_header") {
                        if (filteredConversations.isNotEmpty()) {
                            Text(
                                stringResource(R.string.conv_conversations_header),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
                items(filteredConversations, key = { it.contactPubkey }) { conv ->
                    val isSelf = myPubkey != null && conv.contactPubkey == myPubkey
                    val profile = profiles[conv.contactPubkey]
                    // Precedenza: nickname locale → display_name → name → npub.
                    // Per i Messaggi salvati (self-DM) usiamo sempre il titolo localizzato.
                    val displayName = if (isSelf) savedMessagesTitle
                    else DisplayNameResolver.resolve(nicknames[conv.contactPubkey], profile, conv.contactPubkey)
                    var showDeleteConfirm by remember { mutableStateOf(false) }
                    val dismissState = rememberSwipeToDismissBoxState()
                    val scope = rememberCoroutineScope()
                    val haptic = LocalHapticFeedback.current

                    LaunchedEffect(dismissState.currentValue) {
                        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
                            showDeleteConfirm = true
                        }
                    }

                    ConversationSwipeToDismiss(
                        state = dismissState,
                        backgroundContent = {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.errorContainer)
                                    .padding(horizontal = 20.dp),
                                contentAlignment = Alignment.CenterEnd
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        Icons.Default.Delete, contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Text(
                                        stringResource(R.string.common_delete),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                    ) {
                        ConversationItem(
                            item = conv,
                            displayName = displayName,
                            profile = profile,
                            isSelfChat = isSelf,
                            showExternalAvatars = showExternalAvatars,
                            showConversationPreview = showConversationPreview,
                            isPinned = conv.contactPubkey in pinnedIds,
                            isMuted = conv.contactPubkey in mutedIds,
                            onClick = { onOpenChat(conv.contactPubkey, null) },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                actionMenuChatPubkey = conv.contactPubkey
                            }
                        )
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                        thickness = 0.5.dp, modifier = Modifier.padding(start = 72.dp)
                    )

                    if (showDeleteConfirm) {
                        AlertDialog(
                            onDismissRequest = {
                                showDeleteConfirm = false
                                scope.launch { dismissState.reset() }
                            },
                            title = { Text(stringResource(R.string.conv_remove_chat_title)) },
                            text = { Text(stringResource(R.string.conv_remove_chat_body)) },
                            confirmButton = {
                                TextButton(onClick = {
                                    showDeleteConfirm = false
                                    viewModel.deleteConversation(conv.contactPubkey)
                                }) {
                                    Text(stringResource(R.string.common_remove), color = MaterialTheme.colorScheme.error)
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = {
                                    showDeleteConfirm = false
                                    scope.launch { dismissState.reset() }
                                }) { Text(stringResource(R.string.common_cancel)) }
                            }
                        )
                    }
                }

                // Sezione gruppi
                if (sortedGroups.isNotEmpty() && !searchActive) {
                    item(key = "groups_header") {
                        Text(
                            stringResource(R.string.conv_groups_header),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    items(sortedGroups, key = { "group_${it.groupId}" }) { group ->
                        val haptic = LocalHapticFeedback.current
                        GroupConversationItem(
                            group = group,
                            isPinned = group.groupId in pinnedIds,
                            isMuted = group.groupId in mutedIds,
                            onClick = { onOpenGroup(group.groupId, null) },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                actionMenuGroup = group
                            }
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                            thickness = 0.5.dp,
                            modifier = Modifier.padding(start = 72.dp)
                        )
                    }
                }
            }
        }
        }
        }
    }

    actionMenuChatPubkey?.let { pubkey ->
        val isSelf = myPubkey != null && pubkey == myPubkey
        val isPinned = pubkey in pinnedIds
        val isMuted = pubkey in mutedIds
        val title = if (isSelf) savedMessagesTitle
        else DisplayNameResolver.resolve(nicknames[pubkey], profiles[pubkey], pubkey)
        AlertDialog(
            onDismissRequest = { actionMenuChatPubkey = null },
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            viewModel.togglePinConversation(pubkey)
                            actionMenuChatPubkey = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.PushPin, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(if (isPinned) R.string.conv_unpin else R.string.conv_pin))
                        }
                    }
                    TextButton(
                        onClick = {
                            viewModel.toggleMuteConversation(pubkey)
                            actionMenuChatPubkey = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (isMuted) Icons.Default.Notifications else Icons.Default.NotificationsOff,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(if (isMuted) R.string.conv_unmute else R.string.conv_mute))
                        }
                    }
                    if (!isSelf) {
                        TextButton(
                            onClick = {
                                actionMenuChatPubkey = null
                                showNicknameDialogFor = pubkey
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.conv_set_nickname))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionMenuChatPubkey = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    actionMenuGroup?.let { group ->
        val isPinned = group.groupId in pinnedIds
        val isMuted = group.groupId in mutedIds
        val title = group.name.ifBlank { stringResource(R.string.conv_group_fallback) }
        AlertDialog(
            onDismissRequest = { actionMenuGroup = null },
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            viewModel.togglePinConversation(group.groupId)
                            actionMenuGroup = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.PushPin, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(if (isPinned) R.string.conv_unpin else R.string.conv_pin))
                        }
                    }
                    TextButton(
                        onClick = {
                            viewModel.toggleMuteConversation(group.groupId)
                            actionMenuGroup = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (isMuted) Icons.Default.Notifications else Icons.Default.NotificationsOff,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(if (isMuted) R.string.conv_unmute else R.string.conv_mute))
                        }
                    }
                    TextButton(
                        onClick = {
                            actionMenuGroup = null
                            showLeaveGroupConfirmFor = group
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.conv_leave),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionMenuGroup = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    showLeaveGroupConfirmFor?.let { group ->
        val scope = rememberCoroutineScope()
        AlertDialog(
            onDismissRequest = { showLeaveGroupConfirmFor = null },
            title = { Text(stringResource(R.string.conv_leave_group_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.conv_leave_group_body,
                        group.name.ifBlank { stringResource(R.string.conv_group_fallback) }
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    // openGroup è necessario affinché leaveGroup conosca l'id attivo
                    groupViewModel.openGroup(group.groupId)
                    groupViewModel.leaveGroup()
                    showLeaveGroupConfirmFor = null
                }) {
                    Text(stringResource(R.string.conv_leave), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveGroupConfirmFor = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (showNewChatDialog) {
        val context = LocalContext.current
        val stringResources = LocalResources.current
        NewChatDialog(
            initialInput = newChatInitial,
            onDismiss = { showNewChatDialog = false; newChatInitial = "" },
            onConfirm = { pubkey -> showNewChatDialog = false; onOpenChat(pubkey, null) },
            onNewGroup = { showNewChatDialog = false; onNewGroup() },
            onSavedMessages = myPubkey?.let { pk -> { showNewChatDialog = false; onOpenChat(pk, null) } },
            // Risoluzione npub/hex/NIP-05 (nome@dominio) via lo stesso resolver dei gruppi.
            onResolve = { input, cb -> groupViewModel.resolveMember(input, cb) },
            onJoinLink = { url ->
                showNewChatDialog = false
                groupViewModel.joinViaLink(url) { res ->
                    when (res) {
                        is GroupRepository.JoinResult.RequestSent ->
                            Toast.makeText(
                                context,
                                stringResources.getString(R.string.conv_request_sent, res.name),
                                Toast.LENGTH_LONG
                            ).show()
                        is GroupRepository.JoinResult.Error ->
                            Toast.makeText(
                                context,
                                stringResources.getString(res.messageRes),
                                Toast.LENGTH_LONG
                            ).show()
                    }
                }
            }
        )
    }

    showNicknameDialogFor?.let { pubkey ->
        NicknameDialog(
            title = stringResource(R.string.conv_set_nickname),
            currentNickname = nicknames[pubkey] ?: "",
            onDismiss = { showNicknameDialogFor = null },
            onConfirm = { nick ->
                viewModel.setNickname(pubkey, nick)
                showNicknameDialogFor = null
            }
        )
    }

    incomingShare?.let { payload ->
        ShareTargetDialog(
            payload = payload,
            myPubkey = myPubkey,
            savedMessagesTitle = savedMessagesTitle,
            conversations = conversations.filter { it.contactPubkey != myPubkey },
            groups = groups.filter { !it.removed && !it.unconfirmed },
            nicknames = nicknames,
            profiles = profiles,
            showExternalAvatars = showExternalAvatars,
            onDismiss = { IncomingShare.dismissPick() },
            onPickChat = { pubkey ->
                IncomingShare.dispatchToChat(pubkey, payload)
                onOpenChat(pubkey, null)
            },
            onPickGroup = { groupId ->
                IncomingShare.dispatchToGroup(groupId, payload)
                onOpenGroup(groupId, null)
            },
            onPickDrive = (payload as? IncomingShare.SharedPayload.File)?.let { filePayload ->
                {
                    IncomingShare.dispatchToDrive(filePayload)
                    onOpenDrive()
                }
            },
        )
    }
}

@Composable
private fun ShareTargetDialog(
    payload: IncomingShare.SharedPayload,
    myPubkey: String?,
    savedMessagesTitle: String,
    conversations: List<ConversationItem>,
    groups: List<GroupEntity>,
    nicknames: Map<String, String>,
    profiles: Map<String, ProfileEntity>,
    showExternalAvatars: Boolean,
    onDismiss: () -> Unit,
    onPickChat: (String) -> Unit,
    onPickGroup: (String) -> Unit,
    onPickDrive: (() -> Unit)?,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_target_title)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (payload is IncomingShare.SharedPayload.File) {
                            Icon(
                                Icons.Default.Description,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Text(
                            text = when (payload) {
                                is IncomingShare.SharedPayload.Text -> payload.text
                                is IncomingShare.SharedPayload.File -> payload.displayName
                            },
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                ) {
                    if (myPubkey != null) {
                        item(key = "share_saved") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onPickChat(myPubkey) }
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                SavedMessagesAvatar(size = 36.dp)
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        savedMessagesTitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        stringResource(R.string.saved_messages_subtitle),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    if (onPickDrive != null) {
                        item(key = "share_drive") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(onClick = onPickDrive)
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.secondaryContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.CloudUpload,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        stringResource(R.string.share_target_drive),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        stringResource(R.string.share_target_drive_subtitle),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                    if (groups.isNotEmpty()) {
                        item(key = "share_groups_hdr") {
                            Text(
                                stringResource(R.string.share_target_groups_section),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 4.dp)
                            )
                        }
                        items(groups, key = { "share_grp_${it.groupId}" }) { group ->
                            val groupTitle = group.name.ifBlank { stringResource(R.string.conv_group_fallback) }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onPickGroup(group.groupId) }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        groupTitle.take(1).uppercase(),
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    groupTitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                    if (conversations.isNotEmpty()) {
                        item(key = "share_chats_hdr") {
                            Text(
                                stringResource(R.string.share_target_chats_section),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 4.dp)
                            )
                        }
                        items(conversations, key = { "share_dm_${it.contactPubkey}" }) { conv ->
                            val profile = profiles[conv.contactPubkey]
                            val name = DisplayNameResolver.resolve(
                                nicknames[conv.contactPubkey],
                                profile,
                                conv.contactPubkey
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onPickChat(conv.contactPubkey) }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                ProfileAvatar(
                                    pubkey = conv.contactPubkey,
                                    pictureUrl = profile?.picture,
                                    displayName = name,
                                    size = 36.dp,
                                    showExternalAvatars = showExternalAvatars
                                )
                                Text(
                                    name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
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

// ─── GroupConversationItem ────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupConversationItem(
    group: GroupEntity,
    isPinned: Boolean = false,
    isMuted: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    // Il nome di ripiego NON sta piu' nel database: un gruppo senza nome ci
    // finiva come «Gruppo», e da li' restava italiano per sempre, anche in
    // un'app in inglese. Ora il database conserva la stringa vuota e la frase
    // si risolve qui, dove la lingua e' quella corrente.
    val nome = group.name.ifBlank { stringResource(R.string.conv_group_fallback) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Avatar del gruppo: prima lettera del nome su sfondo viola
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center
        ) {
            Text(
                nome.take(1).uppercase(),
                color = MaterialTheme.colorScheme.onPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(
                    nome,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (isPinned) {
                        Icon(
                            Icons.Default.PushPin,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    if (isMuted) {
                        Icon(
                            Icons.Default.NotificationsOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    if (group.lastMessageAt > 0) {
                        Text(
                            formatTimestamp(group.lastMessageAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (group.unreadCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(
                                if (isMuted) MaterialTheme.colorScheme.surfaceVariant
                                else MaterialTheme.colorScheme.primary
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (group.unreadCount > 99) "99+" else group.unreadCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isMuted) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

// ─── RelayStatusBar ──────────────────────────────────────────────────────────

@Composable
fun RelayStatusBar(statuses: Map<String, RelayStatus>) {
    val connected = statuses.values.count { it == RelayStatus.CONNECTED }
    val total = statuses.size
    val allOk = connected == total && total > 0
    val allDown = connected == 0 && total > 0

    val chipColor = when {
        allOk   -> Color(0xFF22C55E)
        allDown -> Color(0xFFEF4444)
        else    -> Color(0xFFFACC15)
    }

    val infiniteTransition = rememberInfiniteTransition(label = "relay_pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 1f, targetValue = if (allOk) 1f else 0.3f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "relay_alpha"
    )

    var expanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.padding(end = 4.dp)) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                .clickable { expanded = true }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(chipColor.copy(alpha = if (allOk) 1f else pulseAlpha))
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = if (allDown) stringResource(R.string.conv_offline) else "$connected/$total",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 220.dp)
        ) {
            Text(
                text = stringResource(R.string.conv_relay),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            )
            HorizontalDivider()
            // Connessi prima, poi connecting, poi errore
            statuses.entries
                .sortedByDescending { it.value == RelayStatus.CONNECTED }
                .forEach { (url, status) ->
                    val dotColor = when (status) {
                        RelayStatus.CONNECTED  -> Color(0xFF22C55E)
                        RelayStatus.CONNECTING -> Color(0xFFFACC15)
                        RelayStatus.ERROR      -> Color(0xFFEF4444)
                    }
                    val statusLabel = when (status) {
                        RelayStatus.CONNECTED  -> stringResource(R.string.conv_relay_connected)
                        RelayStatus.CONNECTING -> stringResource(R.string.conv_relay_connecting)
                        RelayStatus.ERROR      -> stringResource(R.string.conv_relay_error)
                    }
                    DropdownMenuItem(
                        leadingIcon = {
                            Box(
                                Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                        },
                        text = {
                            Column {
                                Text(
                                    url.removePrefix("wss://").removePrefix("ws://"),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    statusLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = dotColor
                                )
                            }
                        },
                        onClick = { expanded = false }
                    )
                }
        }
    }
}

// ─── ConversationItem ─────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationItem(
    item: ConversationItem,
    displayName: String,
    profile: ProfileEntity?,
    isSelfChat: Boolean = false,
    showExternalAvatars: Boolean,
    showConversationPreview: Boolean,
    isPinned: Boolean = false,
    isMuted: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isSelfChat) {
            SavedMessagesAvatar(size = 48.dp)
        } else {
            ProfileAvatar(
                pubkey = item.contactPubkey,
                pictureUrl = profile?.picture,
                displayName = displayName,
                size = 48.dp,
                showExternalAvatars = showExternalAvatars
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(displayName, style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (isPinned) {
                        Icon(
                            Icons.Default.PushPin,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    if (isMuted) {
                        Icon(
                            Icons.Default.NotificationsOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    Text(formatTimestamp(item.lastTimestamp), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline)
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // showConversationPreview = FALSE → niente anteprima, solo un placeholder
                // per mantenere l'allineamento col badge dei non letti.
                Text(
                    text = when {
                        !showConversationPreview -> ""
                        item.isOwn -> stringResource(R.string.conv_own_prefix, item.lastMessage)
                        else -> item.lastMessage
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (item.unreadCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                            .clip(CircleShape)
                            .background(
                                if (isMuted) MaterialTheme.colorScheme.surfaceVariant
                                else MaterialTheme.colorScheme.primary
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (item.unreadCount > 99) "99+" else item.unreadCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isMuted) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Avatar circolare per un contatto: prova a caricare la `pictureUrl` con Coil
 * e fa fallback alle iniziali su colore derivato dalla pubkey se l'immagine
 * non c'è o non riesce a caricare. La picture URL è già stata filtrata HTTPS
 * dal ProfileRepository prima di arrivare qui.
 */
@Composable
fun ProfileAvatar(
    pubkey: String,
    pictureUrl: String?,
    displayName: String,
    size: androidx.compose.ui.unit.Dp,
    showExternalAvatars: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    var imgError by remember(pictureUrl) { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(avatarColor(pubkey))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        if (pictureUrl != null && showExternalAvatars && !imgError) {
            AsyncImage(
                model = pictureUrl,
                contentDescription = stringResource(R.string.conv_avatar_of, displayName),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.size(size).clip(CircleShape),
                onError = { imgError = true }
            )
        } else {
            Text(
                displayName.take(2).uppercase(),
                // Bianco fisso: lo sfondo è un colore saturo della palette degli
                // avatar, uguale nei due temi. `onPrimary` in tema scuro è quasi
                // nero e su quei colori scendeva a 1,6:1 (audit 2026-12-05, A-UX-5).
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = if (size >= 48.dp) 16.sp else 12.sp
            )
        }
    }
}

// ─── NicknameDialog ───────────────────────────────────────────────────────────

@Composable
fun NicknameDialog(
    title: String,
    currentNickname: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var input by remember(currentNickname) { mutableStateOf(currentNickname) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text(stringResource(R.string.conv_nickname_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(input) }) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

// ─── NewChatDialog ────────────────────────────────────────────────────────────

@Composable
private fun NewChatDialog(
    initialInput: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
    onResolve: (String, (String?) -> Unit) -> Unit,
    onJoinLink: (String) -> Unit,
    onNewGroup: () -> Unit,
    onSavedMessages: (() -> Unit)? = null
) {
    var input by remember(initialInput) { mutableStateOf(initialInput) }
    // L'errore e' un ID di risorsa, non una frase gia' scritta: una frase
    // risolta non si rilegge al cambio di lingua (vedi `LoginUiState.Error`).
    var error by remember { mutableStateOf<Int?>(null) }
    var resolving by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    if (scanning) {
        // Il QR riempie solo il campo: l'utente vede cosa e' stato letto e conferma.
        QrScanDialog(
            onDismiss = { scanning = false },
            onResult = { input = it; error = null; scanning = false },
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.conv_new_chat_or_group)) },
        text = {
            Column {
                OutlinedTextField(
                    value = input, onValueChange = { input = it; error = null },
                    label = { Text(stringResource(R.string.conv_input_label)) },
                    isError = error != null,
                    supportingText = error?.let { id -> { Text(stringResource(id)) } },
                    trailingIcon = {
                        IconButton(onClick = { scanning = true }, enabled = !resolving) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = stringResource(R.string.qr_scan_open))
                        }
                    },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onNewGroup, modifier = Modifier.align(Alignment.Start)) {
                    Icon(Icons.Default.Group, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.conv_new_group))
                }
                if (onSavedMessages != null) {
                    TextButton(onClick = onSavedMessages, modifier = Modifier.align(Alignment.Start)) {
                        Icon(Icons.Default.Bookmark, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.saved_messages_title))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !resolving, onClick = {
                val t = input.trim()
                val parsed = ContactInputParser.parse(t)
                when {
                    t.isEmpty() -> {}
                    // Link d'invito a un gruppo di flectos.com (stesso formato del
                    // sito web), ricostruito dal parser dai soli parametri noti.
                    parsed is ContactInput.GroupInvite -> onJoinLink(parsed.url)
                    // npub1…/hex/NIP-05 (nome@dominio): risolto async (il NIP-05 richiede rete).
                    else -> {
                        resolving = true
                        error = null
                        onResolve(t) { hex ->
                            resolving = false
                            if (hex == null) error = R.string.conv_input_invalid
                            else onConfirm(hex)
                        }
                    }
                }
            }) {
            Text(
                if (resolving) stringResource(R.string.conv_resolving)
                else stringResource(R.string.common_open)
            )
        }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}

// ─── MessageSearchResultItem ──────────────────────────────────────────────────

@Composable
private fun MessageSearchResultItem(
    result: MessageSearchResult,
    contactName: String,
    profile: ProfileEntity?,
    isSelfChat: Boolean = false,
    showExternalAvatars: Boolean,
    query: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isSelfChat) {
            SavedMessagesAvatar(size = 40.dp)
        } else {
            ProfileAvatar(
                pubkey = result.conversationId,
                pictureUrl = profile?.picture,
                displayName = contactName,
                size = 40.dp,
                showExternalAvatars = showExternalAvatars
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(
                    contactName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    formatTimestamp(result.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            Spacer(Modifier.height(2.dp))
            val snippet = highlightedSnippet(
                content = result.content,
                query = query,
                highlightColor = MaterialTheme.colorScheme.primaryContainer,
                highlightTextColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Text(
                snippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun highlightedSnippet(
    content: String,
    query: String,
    highlightColor: Color,
    highlightTextColor: Color,
    contextChars: Int = 35
): AnnotatedString {
    val lowerContent = content.lowercase()
    val lowerQuery = query.lowercase()
    val matchIdx = lowerContent.indexOf(lowerQuery)
    if (matchIdx == -1) return AnnotatedString(content.take(80))

    val start = maxOf(0, matchIdx - contextChars)
    val end = minOf(content.length, matchIdx + query.length + contextChars)
    val prefix = if (start > 0) "…" else ""
    val suffix = if (end < content.length) "…" else ""

    return buildAnnotatedString {
        append(prefix)
        append(content.substring(start, matchIdx))
        pushStyle(SpanStyle(background = highlightColor, color = highlightTextColor, fontWeight = FontWeight.SemiBold))
        append(content.substring(matchIdx, matchIdx + query.length))
        pop()
        append(content.substring(matchIdx + query.length, end))
        append(suffix)
    }
}

// ─── SavedMessagesAvatar ──────────────────────────────────────────────────────

@Composable
fun SavedMessagesAvatar(size: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(FlectosBrand.gradient()),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Default.Bookmark,
            contentDescription = null,
            tint = FlectosBrand.onGradient(),
            modifier = Modifier.size(size * 0.52f)
        )
    }
}

// ─── Helpers ─────────────────────────────────────────────────────────────────

private fun avatarColor(pubkey: String): Color {
    val colors = listOf(0xFF6B21A8L, 0xFF7C3AEDL, 0xFF2563EBL, 0xFF059669L,
        0xFFD97706L, 0xFFDC2626L, 0xFF0891B2L, 0xFF7C2D12L)
    // Usa i primi 8 hex chars della pubkey (32 bit) come indice deterministico
    // cross-platform — evita String.hashCode() che non è stabile tra JVM versioni.
    val index = (pubkey.take(8).toLongOrNull(16) ?: 0L).mod(colors.size.toLong()).toInt()
    return Color(colors[index])
}

/**
 * Orario relativo per l'elenco, in forma compatta.
 *
 * Era l'unico punto dell'app con le unita' di misura italiane cablate
 * («5min», «3h») e una data forzata a `Locale.ITALIAN`: con l'app in inglese
 * avrebbe continuato a scrivere in italiano, ed e' il tipo di difetto che non
 * si vede finche' non lo vede un utente straniero.
 *
 * La data NON si compone a mano (GLOSSARIO §4.4: la formattano le API di
 * sistema): si chiede al sistema il formato medio per la lingua in uso, che in
 * italiano e' «5 mar 2026» e in inglese «Mar 5, 2026». La lingua si legge
 * dalla CONFIGURAZIONE delle risorse, non da `Locale.getDefault()`: la prima
 * segue la lingua scelta dall'utente per l'app, la seconda no.
 */
@Composable
private fun formatTimestamp(epochSeconds: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val diff = System.currentTimeMillis() / 1000 - epochSeconds
    return when {
        diff < 60 -> stringResource(R.string.conv_now)
        diff < 3600 -> stringResource(R.string.conv_time_minutes, (diff / 60).toInt())
        diff < 86400 -> stringResource(R.string.conv_time_hours, (diff / 3600).toInt())
        else -> java.text.DateFormat
            .getDateInstance(java.text.DateFormat.MEDIUM, locale)
            .format(Date(epochSeconds * 1000))
    }
}

// ─── PendingInviteItem ────────────────────────────────────────────────────────

/**
 * Card con un invito di gruppo in attesa di consenso. TOFU visibile: dichiara
 * esplicitamente "Accettando, X sarà l'admin nella tua vista del gruppo" (parità
 * web, commit `8c6c7ae`) — l'invitante viene elevato ad admin nella member list
 * locale all'accept, quindi l'utente deve saperlo prima di cliccare.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PendingInviteItem(
    invite: PendingGroupInviteEntity,
    inviterName: String,
    inviterPicture: String?,
    showExternalAvatars: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    val groupName = invite.groupName ?: stringResource(R.string.conv_group_fallback)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Avatar del gruppo (prima lettera) — coerente con GroupConversationItem.
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    groupName.take(1).uppercase(),
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    groupName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(R.string.conv_invite_from, inviterName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        if (confirming) {
            // TOFU visibile: dichiara chi diventa admin se accetti. Senza, l'utente
            // potrebbe accettare un invito di un NON-admin (vedi scenario residuo
            // "membro non-admin crafta invito" in kimi_fix.md) e scoprirlo solo
            // quando gli update del vero admin non si applicano.
            Text(
                stringResource(R.string.conv_accept_admin, inviterName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // F-44: la lista membri dichiarata nell'invito è accettata per intero,
            // ruoli admin compresi. Dirlo solo per l'invitante era una mezza
            // verità; non elenchiamo i nomi perché l'invito non li porta in forma
            // verificabile. Parità con ConversationList.tsx.
            Text(
                stringResource(R.string.conv_accept_members),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { confirming = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { confirming = false; onDecline() }) {
                    Text(stringResource(R.string.common_decline), color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { onAccept() }) {
                    Text(stringResource(R.string.common_accept))
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { onDecline() }) {
                    Text(stringResource(R.string.common_decline), color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { confirming = true }) {
                    Text(stringResource(R.string.common_accept))
                }
            }
        }
    }

    // Riferimento silenzioso a inviterPicture/showExternalAvatars per future
    // estensioni UI (mostrare avatar dell'invitante). Soppressi per ora: il gate
    // avatars è già presente ma il layout attuale è name-based.
    @Suppress("UNUSED_EXPRESSION") inviterPicture
    @Suppress("UNUSED_EXPRESSION") showExternalAvatars
}

@Composable
private fun GuidedBackupRestoreCard(
    createdAtSec: Long,
    restoring: Boolean,
    failed: Boolean,
    onRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val dateStr = remember(createdAtSec) {
        java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.MEDIUM,
            java.text.DateFormat.SHORT,
            Locale.getDefault(),
        ).format(Date(createdAtSec * 1000L))
    }
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    Icons.Default.CloudUpload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.conv_backup_banner_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        stringResource(R.string.conv_backup_banner_body, dateStr),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                    )
                }
            }
            if (failed) {
                Text(
                    stringResource(R.string.conv_backup_banner_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss, enabled = !restoring) {
                    Text(stringResource(R.string.conv_backup_banner_dismiss))
                }
                Spacer(Modifier.width(8.dp))
                Button(onClick = onRestore, enabled = !restoring) {
                    if (restoring) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.conv_backup_banner_restoring))
                    } else {
                        Text(stringResource(R.string.conv_backup_banner_restore))
                    }
                }
            }
        }
    }
}
