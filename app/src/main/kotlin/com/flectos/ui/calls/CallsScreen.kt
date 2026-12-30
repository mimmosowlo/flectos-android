package com.flectos.ui.calls

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.AddIcCall
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.R
import com.flectos.data.local.entities.CallRecordEntity
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.calls.CallConversationPolicy
import com.flectos.domain.crypto.NpubUtils
import com.flectos.ui.chat.callHistoryLabel
import com.flectos.ui.conversations.ProfileAvatar
import com.flectos.ui.conversations.formatTimestamp
import com.flectos.ui.theme.BrandGradientButton
import com.flectos.ui.theme.FlectosBrand
import com.flectos.ui.theme.pressScale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallsScreen(
    onOpenChat: (pubkey: String) -> Unit,
    viewModel: CallsViewModel = hiltViewModel(),
    callViewModel: CallViewModel = hiltViewModel(),
) {
    val calls by viewModel.calls.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val nicknames by viewModel.nicknames.collectAsStateWithLifecycle()
    val callableContacts by viewModel.callableContacts.collectAsStateWithLifecycle()
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsStateWithLifecycle()
    val settings by viewModel.callSettings.collectAsStateWithLifecycle()
    val callState by callViewModel.state.collectAsStateWithLifecycle()
    val myPubkey = viewModel.myPubkey

    var searchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    BackHandler(enabled = searchActive) {
        searchActive = false
        searchQuery = ""
    }
    var activeFilter by remember { mutableIntStateOf(0) } // 0 = all, 1 = missed
    var showNewCallDialog by remember { mutableStateOf(false) }
    var pendingCall by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val req = pendingCall
        pendingCall = null
        if (req != null && results[Manifest.permission.RECORD_AUDIO] == true) {
            callViewModel.startCall(req.first, req.second)
        }
    }

    val inCall = callState.peerPubkey != null
    val canCall = settings.callsEnabled && !inCall
    fun launchCall(pubkey: String, video: Boolean) {
        if (!canCall) return
        val effectiveVideo = video && settings.videoCallsEnabled
        pendingCall = pubkey to effectiveVideo
        permissionLauncher.launch(
            if (effectiveVideo) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
            else arrayOf(Manifest.permission.RECORD_AUDIO)
        )
    }

    LaunchedEffect(Unit) {
        viewModel.markCallsTabSeen()
    }
    LaunchedEffect(calls.size) {
        viewModel.markCallsTabSeen()
    }

    val missedCount = remember(calls) {
        calls.count { CallConversationPolicy.isIncomingMissed(it) }
    }

    val filteredCalls = remember(calls, activeFilter, searchQuery, nicknames, profiles) {
        val q = searchQuery.trim()
        calls.filter { call ->
            if (activeFilter == 1 && !CallConversationPolicy.isIncomingMissed(call)) return@filter false
            if (q.isEmpty()) return@filter true
            val peer = call.peerPubkey.lowercase()
            val name = DisplayNameResolver.resolve(nicknames[peer], profiles[peer], peer)
            val npub = NpubUtils.npubShort(peer)
            name.contains(q, ignoreCase = true) || npub.contains(q, ignoreCase = true) || peer.contains(q, ignoreCase = true)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    if (searchActive) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text(stringResource(R.string.calls_tab_search_placeholder)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(stringResource(R.string.nav_calls))
                    }
                },
                actions = {
                    if (searchActive) {
                        IconButton(onClick = {
                            searchActive = false
                            searchQuery = ""
                        }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.conv_close_search))
                        }
                    } else {
                        IconButton(onClick = { searchActive = true }) {
                            Icon(Icons.Default.Search, contentDescription = stringResource(R.string.conv_search))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        floatingActionButton = {
            if (canCall) {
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
                            onClick = { showNewCallDialog = true },
                        )
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.AddIcCall,
                        contentDescription = null,
                        tint = FlectosBrand.onGradient(),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(R.string.calls_tab_new_call),
                        color = FlectosBrand.onGradient(),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (!settings.callsEnabled) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.calls_tab_disabled_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = activeFilter == 0,
                    onClick = { activeFilter = 0 },
                    label = { Text(stringResource(R.string.calls_tab_filter_all)) },
                )
                FilterChip(
                    selected = activeFilter == 1,
                    onClick = { activeFilter = 1 },
                    label = {
                        val base = stringResource(R.string.calls_tab_filter_missed)
                        Text(if (missedCount > 0) "$base ($missedCount)" else base)
                    },
                )
            }

            if (filteredCalls.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.Call,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(48.dp),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(
                                when {
                                    searchActive && searchQuery.isNotBlank() -> R.string.conv_no_results
                                    activeFilter == 1 -> R.string.calls_tab_empty_missed
                                    else -> R.string.calls_tab_empty_title
                                }
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (activeFilter == 0 && !(searchActive && searchQuery.isNotBlank())) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = stringResource(R.string.calls_tab_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            if (canCall) {
                                Spacer(Modifier.height(18.dp))
                                BrandGradientButton(onClick = { showNewCallDialog = true }) {
                                    Icon(Icons.Default.AddIcCall, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text(stringResource(R.string.calls_tab_new_call))
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 88.dp),
                ) {
                    items(filteredCalls, key = { it.callId }, contentType = { "call" }) { call ->
                        val peer = call.peerPubkey.lowercase()
                        val isSelf = myPubkey != null && peer == myPubkey.lowercase()
                        val profile = profiles[peer]
                        val displayName = DisplayNameResolver.resolve(nicknames[peer], profile, peer)
                        val isMissedIn = CallConversationPolicy.isIncomingMissed(call)
                        val dirIcon = when {
                            isMissedIn -> Icons.AutoMirrored.Filled.CallMissed
                            call.direction == CallRecordEntity.DIR_IN -> Icons.AutoMirrored.Filled.CallReceived
                            else -> Icons.AutoMirrored.Filled.CallMade
                        }
                        val dirColor = when {
                            isMissedIn -> MaterialTheme.colorScheme.error
                            call.direction == CallRecordEntity.DIR_IN -> Color(0xFF16A34A)
                            else -> MaterialTheme.colorScheme.primary
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenChat(peer) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ProfileAvatar(
                                pubkey = peer,
                                pictureUrl = profile?.picture,
                                displayName = displayName,
                                size = 48.dp,
                                showExternalAvatars = showExternalAvatars,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isMissedIn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = dirIcon,
                                        contentDescription = null,
                                        tint = dirColor,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Text(
                                        text = "${callHistoryLabel(call)} · ${formatTimestamp(call.startedAt)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (settings.callsEnabled && !isSelf) {
                                IconButton(
                                    onClick = { launchCall(peer, false) },
                                    enabled = !inCall,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Call,
                                        contentDescription = stringResource(R.string.calls_tab_call_voice, displayName),
                                        tint = if (inCall) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
                                    )
                                }
                                if (settings.videoCallsEnabled) {
                                    IconButton(
                                        onClick = { launchCall(peer, true) },
                                        enabled = !inCall,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Videocam,
                                            contentDescription = stringResource(R.string.calls_tab_call_video, displayName),
                                            tint = if (inCall) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                }
            }
        }
    }

    if (showNewCallDialog) {
        NewCallDialog(
            contacts = callableContacts,
            profiles = profiles,
            nicknames = nicknames,
            showExternalAvatars = showExternalAvatars,
            videoEnabled = settings.videoCallsEnabled,
            resolveDirectTarget = viewModel::resolveDirectTarget,
            onCall = { pubkey, video ->
                showNewCallDialog = false
                launchCall(pubkey, video)
            },
            onDismiss = { showNewCallDialog = false },
        )
    }
}

@Composable
private fun NewCallDialog(
    contacts: List<CallableContactRow>,
    profiles: Map<String, com.flectos.data.local.entities.ProfileEntity>,
    nicknames: Map<String, String>,
    showExternalAvatars: Boolean,
    videoEnabled: Boolean,
    resolveDirectTarget: (String) -> String?,
    onCall: (pubkey: String, video: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(contacts, query) {
        val q = query.trim()
        if (q.isEmpty()) contacts
        else contacts.filter { c ->
            c.displayName.contains(q, ignoreCase = true) ||
                NpubUtils.npubShort(c.pubkey).contains(q, ignoreCase = true) ||
                c.pubkey.contains(q, ignoreCase = true)
        }
    }
    val directTarget = remember(query, filtered) {
        val pk = resolveDirectTarget(query) ?: return@remember null
        if (filtered.any { it.pubkey == pk }) null else pk
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.calls_new_dialog_title)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text(stringResource(R.string.calls_new_dialog_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                if (directTarget != null) {
                    val directName = DisplayNameResolver.resolve(nicknames[directTarget], profiles[directTarget], directTarget)
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ProfileAvatar(
                                pubkey = directTarget,
                                pictureUrl = profiles[directTarget]?.picture,
                                displayName = directName,
                                size = 36.dp,
                                showExternalAvatars = showExternalAvatars,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.calls_new_dialog_direct),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = NpubUtils.npubShort(directTarget),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { onCall(directTarget, false) }) {
                                Icon(
                                    Icons.Default.Call,
                                    contentDescription = stringResource(R.string.calls_tab_call_voice, directName),
                                )
                            }
                            if (videoEnabled) {
                                IconButton(onClick = { onCall(directTarget, true) }) {
                                    Icon(
                                        Icons.Default.Videocam,
                                        contentDescription = stringResource(R.string.calls_tab_call_video, directName),
                                    )
                                }
                            }
                        }
                    }
                }

                if (filtered.isEmpty() && directTarget == null) {
                    Text(
                        text = stringResource(R.string.calls_new_dialog_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                        items(filtered, key = { it.pubkey }, contentType = { "contact" }) { c ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ProfileAvatar(
                                    pubkey = c.pubkey,
                                    pictureUrl = c.pictureUrl,
                                    displayName = c.displayName,
                                    size = 36.dp,
                                    showExternalAvatars = showExternalAvatars,
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = c.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { onCall(c.pubkey, false) }) {
                                    Icon(
                                        Icons.Default.Call,
                                        contentDescription = stringResource(R.string.calls_tab_call_voice, c.displayName),
                                    )
                                }
                                if (videoEnabled) {
                                    IconButton(onClick = { onCall(c.pubkey, true) }) {
                                        Icon(
                                            Icons.Default.Videocam,
                                            contentDescription = stringResource(R.string.calls_tab_call_video, c.displayName),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
