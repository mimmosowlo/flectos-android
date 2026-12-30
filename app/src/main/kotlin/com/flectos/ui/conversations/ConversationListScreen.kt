package com.flectos.ui.conversations

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flectos.BuildConfig
import com.flectos.data.push.BatteryBannerPolicy
import com.flectos.data.push.BatteryOptimizationHelper
import com.flectos.data.push.OnboardingNotificationPromptPolicy
import com.flectos.data.push.OnboardingPromptAction
import com.flectos.ui.navigation.IncomingContact
import com.flectos.ui.navigation.IncomingShare
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MarkChatRead
import androidx.compose.material.icons.filled.MarkChatUnread
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.activity.compose.BackHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.R
import com.flectos.data.local.entities.GroupEntity
import com.flectos.domain.DisplayNameResolver
import com.flectos.data.repository.GroupRepository
import com.flectos.ui.theme.BrandGradientButton
import com.flectos.ui.theme.FlectosBrand
import com.flectos.ui.theme.FlectosLogoChip
import com.flectos.ui.theme.FloatingHeroImage
import com.flectos.ui.theme.pressScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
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
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val relayStatuses by viewModel.relayStatuses.collectAsStateWithLifecycle()
    val nicknames by viewModel.nicknames.collectAsStateWithLifecycle()
    val savedContacts by viewModel.savedContactPubkeys.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val messageSearchResults by viewModel.messageSearchResults.collectAsStateWithLifecycle()
    val groups by groupViewModel.groups.collectAsStateWithLifecycle()
    val groupMemberCounts by groupViewModel.groupMemberCounts.collectAsStateWithLifecycle()
    val pendingInvites by viewModel.pendingGroupInvites.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val inviteError by viewModel.groupActionError.collectAsStateWithLifecycle()
    val groupActionError by groupViewModel.groupActionError.collectAsStateWithLifecycle()
    GroupActionErrorToast(inviteError, snackbarHostState, viewModel::clearGroupActionError)
    GroupActionErrorToast(groupActionError, snackbarHostState, groupViewModel::clearGroupActionError)
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsStateWithLifecycle()
    val showConversationPreview by viewModel.showConversationPreview.collectAsStateWithLifecycle()
    val pinnedIds by viewModel.pinnedConversations.collectAsStateWithLifecycle()
    val mutedIds by viewModel.mutedConversations.collectAsStateWithLifecycle()
    val manualUnreadIds by viewModel.manualUnreadConversations.collectAsStateWithLifecycle()
    val archivedIds by viewModel.archivedConversations.collectAsStateWithLifecycle()
    val drafts by viewModel.drafts.collectAsStateWithLifecycle()
    val availableBackup by viewModel.availableBackup.collectAsStateWithLifecycle()
    val restoringBackup by viewModel.restoringBackup.collectAsStateWithLifecycle()
    val backupRestoreFailed by viewModel.backupRestoreFailed.collectAsStateWithLifecycle()
    val isConnectingRelays by viewModel.isConnectingRelays.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val pushMode by viewModel.pushMode.collectAsStateWithLifecycle()
    val isIgnoringBatteryOptimizations by viewModel.isIgnoringBatteryOptimizations.collectAsStateWithLifecycle()
    val batteryBannerDismissed by viewModel.batteryBannerDismissed.collectAsStateWithLifecycle()
    val onboardingPromptCompleted by viewModel.onboardingPromptCompleted.collectAsStateWithLifecycle()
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
    val incomingContact by IncomingContact.pending.collectAsStateWithLifecycle()
    LaunchedEffect(incomingContact) {
        IncomingContact.consume()?.let { text ->
            newChatInitial = text
            showNewChatDialog = true
        }
    }
    val incomingShare by IncomingShare.pendingPick.collectAsStateWithLifecycle()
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
                val fabInteraction = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .pressScale(fabInteraction)
                        .shadow(10.dp, fabShape)
                        .clip(fabShape)
                        .background(FlectosBrand.gradient())
                        .clickable(
                            interactionSource = fabInteraction,
                            indication = LocalIndication.current,
                            onClick = { newChatInitial = ""; showNewChatDialog = true },
                        )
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
                        FloatingHeroImage(
                            drawableRes = R.drawable.empty_chat_3d,
                            size = 132.dp,
                        )
                        Spacer(Modifier.height(12.dp))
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
                        BrandGradientButton(onClick = { newChatInitial = ""; showNewChatDialog = true }) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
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
                        Column(Modifier.animateItem()) {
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

                    Column(Modifier.animateItem()) {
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
                    }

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
                        Column(Modifier.animateItem()) {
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
