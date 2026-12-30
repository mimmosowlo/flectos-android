package com.flectos.ui.conversations

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.flectos.BuildConfig
import com.flectos.data.push.BatteryBannerPolicy
import com.flectos.data.push.BatteryOptimizationHelper
import com.flectos.data.push.OnboardingNotificationPromptPolicy
import com.flectos.data.push.OnboardingPromptAction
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.MarkChatRead
import androidx.compose.material.icons.filled.MarkChatUnread
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.flectos.ui.theme.FlectosSemanticColors
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.activity.compose.BackHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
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
    val savedContacts by viewModel.savedContactPubkeys.collectAsState()
    val profiles by viewModel.profiles.collectAsState()
    val messageSearchResults by viewModel.messageSearchResults.collectAsState()
    val groups by groupViewModel.groups.collectAsState()
    val groupMemberCounts by groupViewModel.groupMemberCounts.collectAsState()
    val pendingInvites by viewModel.pendingGroupInvites.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val inviteError by viewModel.groupActionError.collectAsState()
    val groupActionError by groupViewModel.groupActionError.collectAsState()
    GroupActionErrorToast(inviteError, snackbarHostState, viewModel::clearGroupActionError)
    GroupActionErrorToast(groupActionError, snackbarHostState, groupViewModel::clearGroupActionError)
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsState()
    val showConversationPreview by viewModel.showConversationPreview.collectAsState()
    val pinnedIds by viewModel.pinnedConversations.collectAsState()
    val mutedIds by viewModel.mutedConversations.collectAsState()
    val manualUnreadIds by viewModel.manualUnreadConversations.collectAsState()
    val archivedIds by viewModel.archivedConversations.collectAsState()
    val drafts by viewModel.drafts.collectAsState()
    val availableBackup by viewModel.availableBackup.collectAsState()
    val restoringBackup by viewModel.restoringBackup.collectAsState()
    val backupRestoreFailed by viewModel.backupRestoreFailed.collectAsState()
    val isConnectingRelays by viewModel.isConnectingRelays.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val pushMode by viewModel.pushMode.collectAsState()
    val isIgnoringBatteryOptimizations by viewModel.isIgnoringBatteryOptimizations.collectAsState()
    val batteryBannerDismissed by viewModel.batteryBannerDismissed.collectAsState()
    val onboardingPromptCompleted by viewModel.onboardingPromptCompleted.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var onboardingPromptStarted by rememberSaveable { mutableStateOf(false) }
    var showOnboardingBatteryDialog by rememberSaveable { mutableStateOf(false) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshBatteryOptimization()
        val next = OnboardingNotificationPromptPolicy.nextAction(
            onboardingPromptCompleted = false,
            sdkInt = Build.VERSION.SDK_INT,
            hasPostNotificationsPermission = granted,
            postNotificationsRequestedThisFlow = true,
            mode = viewModel.pushMode.value,
            hasFcm = BuildConfig.HAS_FCM,
            isIgnoringBatteryOptimizations = viewModel.isIgnoringBatteryOptimizations.value,
        )
        viewModel.markOnboardingPromptCompleted()
        if (next == OnboardingPromptAction.REQUEST_BATTERY_OPTIMIZATION) {
            showOnboardingBatteryDialog = true
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshBatteryOptimization()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(onboardingPromptCompleted) {
        if (!onboardingPromptCompleted && !onboardingPromptStarted) {
            onboardingPromptStarted = true
            viewModel.refreshBatteryOptimization()
            val hasNotifPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            when (
                OnboardingNotificationPromptPolicy.nextAction(
                    onboardingPromptCompleted = false,
                    sdkInt = Build.VERSION.SDK_INT,
                    hasPostNotificationsPermission = hasNotifPerm,
                    postNotificationsRequestedThisFlow = false,
                    mode = viewModel.pushMode.value,
                    hasFcm = BuildConfig.HAS_FCM,
                    isIgnoringBatteryOptimizations = viewModel.isIgnoringBatteryOptimizations.value,
                )
            ) {
                OnboardingPromptAction.REQUEST_POST_NOTIFICATIONS -> {
                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                OnboardingPromptAction.REQUEST_BATTERY_OPTIMIZATION -> {
                    viewModel.markOnboardingPromptCompleted()
                    showOnboardingBatteryDialog = true
                }
                OnboardingPromptAction.NONE -> {
                    viewModel.markOnboardingPromptCompleted()
                }
            }
        }
    }

    val myPubkey = viewModel.myPubkey
    val savedMessagesTitle = stringResource(R.string.saved_messages_title)
    val convScope = rememberCoroutineScope()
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
    var deleteConfirmChatPubkey by remember { mutableStateOf<String?>(null) }
    var blockConfirmChatPubkey by remember { mutableStateOf<String?>(null) }

    var searchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableIntStateOf(0) } // 0 = all, 1 = unread, 2 = groups, 3 = requests, 4 = archived
    val searchFocusRequester = remember { FocusRequester() }

    val partitioned = remember(conversations, myPubkey, savedContacts, nicknames) {
        com.flectos.domain.chat.MessageRequestPolicy.partitionConversations(
            conversations = conversations,
            myPubkey = myPubkey,
            savedContacts = savedContacts,
            nicknames = nicknames,
            pubkeyOf = { it.contactPubkey },
            hasOwnMessageOf = { it.hasOwnMessage || it.isOwn || it.hasOwnCall },
        )
    }
    val acceptedConversations = partitioned.accepted
    val requestConversations = partitioned.requests
    val activeAccepted = remember(acceptedConversations, archivedIds) {
        acceptedConversations.filter { it.contactPubkey !in archivedIds }
    }
    val activeRequests = remember(requestConversations, archivedIds) {
        requestConversations.filter { it.contactPubkey !in archivedIds }
    }
    val activeGroups = remember(groups, archivedIds) {
        groups.filter { it.groupId !in archivedIds }
    }
    val archivedConversations = remember(conversations, archivedIds) {
        conversations.filter { it.contactPubkey in archivedIds }
    }
    val archivedGroups = remember(groups, archivedIds) {
        groups.filter { it.groupId in archivedIds }
    }
    val archivedCount = archivedConversations.size + archivedGroups.size

    val unreadChatsCount by remember(activeAccepted, activeGroups, manualUnreadIds) {
        derivedStateOf {
            activeAccepted.count { it.unreadCount > 0 || it.contactPubkey in manualUnreadIds } +
                activeGroups.count { it.unreadCount > 0 || it.groupId in manualUnreadIds }
        }
    }

    val filteredConversations by remember(
        conversations,
        activeAccepted,
        activeRequests,
        archivedConversations,
        savedMessagesTitle,
        myPubkey,
        pinnedIds,
        manualUnreadIds,
        activeFilter,
        searchActive,
    ) {
        derivedStateOf {
            val source = when {
                searchActive -> conversations
                activeFilter == 4 -> archivedConversations
                activeFilter == 3 -> activeRequests
                else -> activeAccepted
            }
            val base = if (searchQuery.isBlank()) source
            else source.filter { conv ->
                val isSelf = myPubkey != null && conv.contactPubkey == myPubkey
                val name = if (isSelf) savedMessagesTitle
                else DisplayNameResolver.resolve(nicknames[conv.contactPubkey], profiles[conv.contactPubkey], conv.contactPubkey)
                name.contains(searchQuery, ignoreCase = true) ||
                conv.lastMessage.contains(searchQuery, ignoreCase = true)
            }
            val scoped = when {
                searchActive -> base
                activeFilter == 4 -> base
                activeFilter == 1 -> base.filter { it.unreadCount > 0 || it.contactPubkey in manualUnreadIds }
                activeFilter == 2 -> emptyList()
                else -> base
            }
            com.flectos.data.local.RelayRepository.sortPinnedFirst(scoped, pinnedIds) { it.contactPubkey }
        }
    }
    val sortedGroups = remember(groups, activeGroups, archivedGroups, pinnedIds, manualUnreadIds, activeFilter, searchActive, searchQuery) {
        val scoped = when {
            searchActive -> {
                if (searchQuery.isBlank()) groups
                else groups.filter { g -> g.name.contains(searchQuery, ignoreCase = true) }
            }
            activeFilter == 4 -> archivedGroups
            activeFilter == 3 -> emptyList()
            activeFilter == 1 -> activeGroups.filter { it.unreadCount > 0 || it.groupId in manualUnreadIds }
            else -> activeGroups
        }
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

    LaunchedEffect(activeGroups.isEmpty(), activeFilter) {
        if (activeGroups.isEmpty() && activeFilter == 2) activeFilter = 0
    }

    LaunchedEffect(activeRequests.isEmpty(), activeFilter) {
        if (activeRequests.isEmpty() && activeFilter == 3) activeFilter = 0
    }

    LaunchedEffect(archivedCount == 0, activeFilter) {
        if (archivedCount == 0 && activeFilter == 4) activeFilter = 0
    }

    BackHandler(enabled = searchActive) {
        searchActive = false
        searchQuery = ""
        viewModel.clearMessageSearch()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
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
        val hasResults = filteredConversations.isNotEmpty() || messageSearchResults.isNotEmpty() || sortedGroups.isNotEmpty() || (pendingInvites.isNotEmpty() && !searchActive && activeFilter == 0) || (activeRequests.isNotEmpty() && !searchActive && activeFilter == 0)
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
            if (!searchActive &&
                BatteryBannerPolicy.shouldShowInChatList(
                    mode = pushMode,
                    isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                    dismissed = batteryBannerDismissed,
                    onboardingDialogVisible = showOnboardingBatteryDialog,
                )
            ) {
                BatteryOptimizationBanner(
                    canRequestDirectExemption = BatteryOptimizationHelper.canRequestDirectExemption(),
                    onEnable = { BatteryOptimizationHelper.openExemptionFlow(context) },
                    onDismiss = { viewModel.dismissBatteryBanner() },
                )
            }
            if (!searchActive && (conversations.isNotEmpty() || groups.isNotEmpty())) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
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
                    if (activeGroups.isNotEmpty()) {
                        FilterChip(
                            selected = activeFilter == 2,
                            onClick = { activeFilter = 2 },
                            label = { Text(stringResource(R.string.conv_filter_groups)) },
                        )
                    }
                    if (activeRequests.isNotEmpty()) {
                        FilterChip(
                            selected = activeFilter == 3,
                            onClick = { activeFilter = 3 },
                            label = {
                                val base = stringResource(R.string.conv_filter_requests)
                                Text("$base (${activeRequests.size})")
                            },
                        )
                    }
                    if (archivedCount > 0) {
                        FilterChip(
                            selected = activeFilter == 4,
                            onClick = { activeFilter = 4 },
                            label = {
                                val base = stringResource(R.string.conv_filter_archived)
                                Text("$base ($archivedCount)")
                            },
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
                    if (!searchActive && activeFilter == 0 && archivedCount > 0) {
                        Text(
                            stringResource(R.string.conv_filter_all_archived),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = { activeFilter = 4 }) {
                            Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("${stringResource(R.string.conv_filter_archived)} ($archivedCount)")
                        }
                    } else if (!searchActive && activeFilter == 1 && (activeAccepted.isNotEmpty() || activeGroups.isNotEmpty())) {
                        Text(
                            stringResource(R.string.conv_filter_empty_unread),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (searchActive && (conversations.isNotEmpty() || groups.isNotEmpty())) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(stringResource(R.string.conv_no_results), style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.conv_no_results_query, searchQuery),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(stringResource(R.string.conv_empty_title), style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.conv_empty_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 88.dp),
            ) {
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
                if (pendingInvites.isNotEmpty() && !searchActive && activeFilter != 3) {
                    item(key = "invites_header") {
                        Text(
                            stringResource(R.string.conv_invites_header),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    items(pendingInvites, key = { "invite_${it.groupId}_${it.senderPubkey}" }, contentType = { "invite" }) { invite ->
                        PendingInviteItem(
                            invite = invite,
                            inviterName = DisplayNameResolver.resolve(
                                nicknames[invite.senderPubkey],
                                profiles[invite.senderPubkey],
                                invite.senderPubkey,
                            ),
                            onAccept = { viewModel.acceptPendingInvite(invite.groupId, invite.senderPubkey) },
                            onDecline = { viewModel.declinePendingInvite(invite.groupId, invite.senderPubkey) },
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                            thickness = 0.5.dp, modifier = Modifier.padding(start = 72.dp)
                        )
                    }
                }
                if (!searchActive && activeFilter == 0 && activeRequests.isNotEmpty()) {
                    item(key = "requests_banner") {
                        MessageRequestsBannerRow(
                            count = activeRequests.size,
                            onClick = { activeFilter = 3 },
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                            thickness = 0.5.dp,
                        )
                    }
                }
                if (!searchActive && activeFilter == 3 && activeRequests.isNotEmpty()) {
                    item(key = "requests_hint") {
                        Text(
                            text = stringResource(R.string.conv_requests_list_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                                .padding(horizontal = 16.dp, vertical = 10.dp),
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
                    items(messageSearchResults, key = { "msg_${it.messageId}" }, contentType = { "search_msg" }) { result ->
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
                items(filteredConversations, key = { it.contactPubkey }, contentType = { "conversation" }) { conv ->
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
                            draftText = drafts[conv.contactPubkey],
                            isPinned = conv.contactPubkey in pinnedIds,
                            isMuted = conv.contactPubkey in mutedIds,
                            isManualUnread = conv.contactPubkey in manualUnreadIds,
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
                if (sortedGroups.isNotEmpty()) {
                    item(key = "groups_header") {
                        Text(
                            stringResource(R.string.conv_groups_header),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    items(sortedGroups, key = { "group_${it.groupId}" }, contentType = { "group" }) { group ->
                        val haptic = LocalHapticFeedback.current
                        GroupConversationItem(
                            group = group,
                            memberCount = groupMemberCounts[group.groupId] ?: 0,
                            showExternalAvatars = showExternalAvatars,
                            showConversationPreview = showConversationPreview,
                            draftText = drafts[group.groupId],
                            isPinned = group.groupId in pinnedIds,
                            isMuted = group.groupId in mutedIds,
                            isManualUnread = group.groupId in manualUnreadIds,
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

    if (showOnboardingBatteryDialog) {
        AlertDialog(
            onDismissRequest = { showOnboardingBatteryDialog = false },
            title = { Text(stringResource(R.string.notif_battery_title)) },
            text = { Text(stringResource(R.string.notif_battery_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showOnboardingBatteryDialog = false
                    BatteryOptimizationHelper.openExemptionFlow(context)
                }) {
                    Text(stringResource(R.string.notif_battery_enable_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showOnboardingBatteryDialog = false }) {
                    Text(stringResource(R.string.common_not_now))
                }
            },
        )
    }

    actionMenuChatPubkey?.let { pubkey ->
        val isSelf = myPubkey != null && pubkey == myPubkey
        val isPinned = pubkey in pinnedIds
        val isMuted = pubkey in mutedIds
        val isArchived = pubkey in archivedIds
        val hasUnread = (conversations.find { it.contactPubkey == pubkey }?.unreadCount ?: 0) > 0 || pubkey in manualUnreadIds
        val title = if (isSelf) savedMessagesTitle
        else DisplayNameResolver.resolve(nicknames[pubkey], profiles[pubkey], pubkey)
        AlertDialog(
            onDismissRequest = { actionMenuChatPubkey = null },
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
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
                    TextButton(
                        onClick = {
                            viewModel.setManualUnread(pubkey, unread = !hasUnread, isGroup = false)
                            actionMenuChatPubkey = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (hasUnread) Icons.Default.MarkChatRead else Icons.Default.MarkChatUnread,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(if (hasUnread) R.string.conv_mark_read else R.string.conv_mark_unread))
                        }
                    }
                    TextButton(
                        onClick = {
                            viewModel.toggleArchiveConversation(pubkey)
                            actionMenuChatPubkey = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (isArchived) Icons.Default.Unarchive else Icons.Default.Archive,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(if (isArchived) R.string.conv_unarchive else R.string.conv_archive))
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
                        TextButton(
                            onClick = {
                                actionMenuChatPubkey = null
                                blockConfirmChatPubkey = pubkey
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.Block,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    stringResource(R.string.profile_block_user),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                    TextButton(
                        onClick = {
                            actionMenuChatPubkey = null
                            deleteConfirmChatPubkey = pubkey
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                stringResource(R.string.conv_remove_chat_title),
                                color = MaterialTheme.colorScheme.error,
                            )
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

    deleteConfirmChatPubkey?.let { pubkey ->
        AlertDialog(
            onDismissRequest = { deleteConfirmChatPubkey = null },
            title = { Text(stringResource(R.string.conv_remove_chat_title)) },
            text = { Text(stringResource(R.string.conv_remove_chat_body)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteConfirmChatPubkey = null
                    viewModel.deleteConversation(pubkey)
                }) {
                    Text(stringResource(R.string.common_remove), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmChatPubkey = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    blockConfirmChatPubkey?.let { pubkey ->
        AlertDialog(
            onDismissRequest = { blockConfirmChatPubkey = null },
            title = { Text(stringResource(R.string.profile_block_user)) },
            text = { Text(stringResource(R.string.conv_block_user_body)) },
            confirmButton = {
                TextButton(onClick = {
                    blockConfirmChatPubkey = null
                    viewModel.blockConversation(pubkey)
                }) {
                    Text(stringResource(R.string.profile_block_user), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { blockConfirmChatPubkey = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    actionMenuGroup?.let { group ->
        val isPinned = group.groupId in pinnedIds
        val isMuted = group.groupId in mutedIds
        val isArchived = group.groupId in archivedIds
        val hasUnread = group.unreadCount > 0 || group.groupId in manualUnreadIds
        val title = group.name.ifBlank { stringResource(R.string.conv_group_fallback) }
        AlertDialog(
            onDismissRequest = { actionMenuGroup = null },
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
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
                            if (hasUnread) {
                                viewModel.setManualUnread(group.groupId, unread = false, isGroup = true)
                                groupViewModel.markGroupRead(group.groupId)
                            } else {
                                viewModel.setManualUnread(group.groupId, unread = true, isGroup = true)
                            }
                            actionMenuGroup = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (hasUnread) Icons.Default.MarkChatRead else Icons.Default.MarkChatUnread,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(if (hasUnread) R.string.conv_mark_read else R.string.conv_mark_unread))
                        }
                    }
                    TextButton(
                        onClick = {
                            viewModel.toggleArchiveConversation(group.groupId)
                            actionMenuGroup = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (isArchived) Icons.Default.Unarchive else Icons.Default.Archive,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(if (isArchived) R.string.conv_unarchive else R.string.conv_archive))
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
                            convScope.launch {
                                snackbarHostState.showSnackbar(
                                    message = stringResources.getString(R.string.conv_request_sent, res.name),
                                    duration = SnackbarDuration.Long,
                                )
                            }
                        is GroupRepository.JoinResult.Error ->
                            convScope.launch {
                                snackbarHostState.showSnackbar(
                                    message = stringResources.getString(res.messageRes),
                                    duration = SnackbarDuration.Long,
                                )
                            }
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
            onPickDrive = (payload as? IncomingShare.SharedPayload.Files)?.let { filesPayload ->
                {
                    IncomingShare.dispatchToDrive(filesPayload.items)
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
                        if (payload is IncomingShare.SharedPayload.Files) {
                            Icon(
                                Icons.Default.Description,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when (payload) {
                                    is IncomingShare.SharedPayload.Text -> payload.text
                                    is IncomingShare.SharedPayload.Files -> if (payload.items.size == 1) {
                                        payload.items.first().displayName
                                    } else {
                                        stringResource(
                                            R.string.share_target_multiple_files,
                                            payload.items.size,
                                            payload.items.first().displayName,
                                        )
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val caption = (payload as? IncomingShare.SharedPayload.Files)?.caption
                            if (!caption.isNullOrBlank()) {
                                Text(
                                    text = caption,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                )
                            }
                        }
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
                        items(groups, key = { "share_grp_${it.groupId}" }, contentType = { "share_group" }) { group ->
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
                        items(conversations, key = { "share_dm_${it.contactPubkey}" }, contentType = { "share_dm" }) { conv ->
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
    memberCount: Int = 0,
    showExternalAvatars: Boolean = false,
    showConversationPreview: Boolean = true,
    draftText: String? = null,
    isPinned: Boolean = false,
    isMuted: Boolean = false,
    isManualUnread: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    // Il nome di ripiego NON sta piu' nel database: un gruppo senza nome ci
    // finiva come «Gruppo», e da li' restava italiano per sempre, anche in
    // un'app in inglese. Ora il database conserva la stringa vuota e la frase
    // si risolve qui, dove la lingua e' quella corrente.
    val nome = group.name.ifBlank { stringResource(R.string.conv_group_fallback) }
    var imageFailed by remember(group.picture) { mutableStateOf(false) }
    val showPicture = showExternalAvatars && !group.picture.isNullOrBlank() && !imageFailed
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center
        ) {
            if (showPicture) {
                AsyncImage(
                    model = group.picture,
                    contentDescription = stringResource(R.string.conv_avatar_of, nome),
                    contentScale = ContentScale.Crop,
                    onError = { imageFailed = true },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    nome.take(1).uppercase(),
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            }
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant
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
                val cleanDraft = if (showConversationPreview) draftText?.trim()?.replace(Regex("\\s+"), " ") else null
                if (!cleanDraft.isNullOrEmpty()) {
                    val draftPrefix = stringResource(R.string.conv_draft_prefix)
                    val primaryColor = MaterialTheme.colorScheme.primary
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = primaryColor, fontWeight = FontWeight.Medium)) {
                                append(draftPrefix)
                            }
                            append(" ")
                            append(cleanDraft)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    val accessLabel = if (group.access == "open") {
                        stringResource(R.string.group_open)
                    } else {
                        stringResource(R.string.group_closed)
                    }
                    val subtitle = if (memberCount > 0) {
                        "${pluralStringResource(R.plurals.group_members_count, memberCount, memberCount)} · $accessLabel"
                    } else {
                        accessLabel
                    }
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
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
                } else if (isManualUnread) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                if (isMuted) MaterialTheme.colorScheme.outline
                                else MaterialTheme.colorScheme.primary
                            ),
                    )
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

    val context = LocalContext.current
    val reducedMotion = remember(context) {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }
    val pulseAlpha = if (reducedMotion || allOk) {
        1f
    } else {
        val infiniteTransition = rememberInfiniteTransition(label = "relay_pulse")
        infiniteTransition.animateFloat(
            initialValue = 1f, targetValue = 0.3f,
            animationSpec = infiniteRepeatable(
                animation = tween(800, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "relay_alpha"
        ).value
    }

    var expanded by remember { mutableStateOf(false) }
    val statusCd = if (allDown) {
        stringResource(R.string.conv_relay_offline_cd)
    } else {
        stringResource(R.string.conv_relay_status_cd, connected, total)
    }

    Box(modifier = Modifier.padding(end = 4.dp)) {
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = { expanded = true })
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = statusCd
                },
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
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
                    val statusColor = when (status) {
                        RelayStatus.CONNECTED  -> FlectosSemanticColors.successText()
                        RelayStatus.CONNECTING -> FlectosSemanticColors.warningText()
                        RelayStatus.ERROR      -> FlectosSemanticColors.errorText()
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
                                    color = statusColor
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
    draftText: String? = null,
    isPinned: Boolean = false,
    isMuted: Boolean = false,
    isManualUnread: Boolean = false,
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                val cleanDraft = if (showConversationPreview) draftText?.trim()?.replace(Regex("\\s+"), " ") else null
                if (!cleanDraft.isNullOrEmpty()) {
                    val draftPrefix = stringResource(R.string.conv_draft_prefix)
                    val primaryColor = MaterialTheme.colorScheme.primary
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = primaryColor, fontWeight = FontWeight.Medium)) {
                                append(draftPrefix)
                            }
                            append(" ")
                            append(cleanDraft)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else if (item.showCallPreview && item.lastCall != null) {
                    if (showConversationPreview) {
                        val isVideo = item.lastCall.media == com.flectos.data.local.entities.CallRecordEntity.MEDIA_VIDEO
                        val isMissedIn = com.flectos.domain.calls.CallConversationPolicy.isIncomingMissed(item.lastCall)
                        val callTint = if (isMissedIn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (isVideo) Icons.Default.Videocam else Icons.Default.Call,
                                contentDescription = null,
                                tint = callTint,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = com.flectos.ui.chat.callHistoryLabel(item.lastCall),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isMissedIn) FontWeight.Medium else FontWeight.Normal,
                                color = callTint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                } else {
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
                }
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
                } else if (isManualUnread) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                if (isMuted) MaterialTheme.colorScheme.outline
                                else MaterialTheme.colorScheme.primary
                            ),
                    )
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(2.dp))
            val displayText = com.flectos.domain.chat.SearchSnippetPolicy.searchResultText(
                content = result.content,
                mediaName = result.mediaName,
                query = query,
            )
            val snippet = highlightedSnippet(
                content = displayText,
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
internal fun formatTimestamp(epochSeconds: Long): String {
    val locale = LocalLocale.current.platformLocale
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
}

@Composable
private fun GuidedBackupRestoreCard(
    createdAtSec: Long,
    restoring: Boolean,
    failed: Boolean,
    onRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val dateStr = remember(createdAtSec, locale) {
        java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.MEDIUM,
            java.text.DateFormat.SHORT,
            locale,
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

@Composable
private fun MessageRequestsBannerRow(
    count: Int,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.Inbox,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.conv_requests_entry_title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pluralStringResource(R.plurals.conv_requests_entry_subtitle, count, count),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
private fun BatteryOptimizationBanner(
    canRequestDirectExemption: Boolean,
    onEnable: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 4.dp, end = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Default.BatteryAlert,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.conv_battery_banner_text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onEnable) {
                Text(
                    stringResource(
                        if (canRequestDirectExemption) R.string.notif_battery_enable_action
                        else R.string.nav_settings
                    )
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.common_close),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
