package com.flectos.ui.chat

import com.flectos.util.copiaSegretoNegliAppunti
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.flectos.R
import com.flectos.domain.crypto.NpubUtils
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupInfoScreen(
    groupId: String,
    onBack: () -> Unit,
    onLeftGroup: () -> Unit = onBack,
    groupViewModel: GroupViewModel = hiltViewModel()
) {
    val groupActionError by groupViewModel.groupActionError.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    GroupActionErrorToast(groupActionError, snackbarHostState, groupViewModel::clearGroupActionError)
    val activeGroup by groupViewModel.activeGroup.collectAsStateWithLifecycle()
    val members by groupViewModel.members.collectAsStateWithLifecycle()
    val memberNames by groupViewModel.memberNames.collectAsStateWithLifecycle()
    val joinRequests by groupViewModel.joinRequests.collectAsStateWithLifecycle()
    val candidateContacts by groupViewModel.candidateContactsForGroup.collectAsStateWithLifecycle()
    val metadataUpdateError by groupViewModel.metadataUpdateError.collectAsStateWithLifecycle()

    metadataUpdateError?.let { error ->
        AlertDialog(
            onDismissRequest = groupViewModel::clearMetadataUpdateError,
            title = { Text(stringResource(R.string.group_metadata_update_failed_title)) },
            text = { Text(stringResource(error.messaggio)) },
            confirmButton = {
                TextButton(onClick = groupViewModel::clearMetadataUpdateError) {
                    Text(stringResource(R.string.common_ok))
                }
            },
        )
    }

    val myPubkey = groupViewModel.publicKey
    val myRole = members.firstOrNull { it.pubkey == myPubkey }?.role ?: "member"
    val isAdmin = myRole == "admin"

    var showLeaveConfirm by remember { mutableStateOf(false) }
    var showAddMemberDialog by remember { mutableStateOf(false) }
    var memberToRemove by remember { mutableStateOf<Pair<String, String>?>(null) }
    var editingMeta by remember { mutableStateOf(false) }
    var editName by remember { mutableStateOf("") }
    var editPicture by remember { mutableStateOf<String?>(null) }
    val uploadingPicture by groupViewModel.uploadingPicture.collectAsStateWithLifecycle()
    val showExternalAvatars by groupViewModel.showExternalAvatars.collectAsStateWithLifecycle()

    // Se openGroup non è già stato chiamato (navigazione diretta), lo chiama qui
    LaunchedEffect(groupId) {
        if (activeGroup == null || activeGroup?.groupId != groupId) {
            groupViewModel.openGroup(groupId)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.group_info)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Intestazione con nome e metadati
            activeGroup?.let { group ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (editingMeta) {
                        GroupPicturePicker(
                            picture = editPicture,
                            name = editName,
                            uploading = uploadingPicture,
                            showExternalAvatars = showExternalAvatars,
                            onPick = { b, m, f ->
                                groupViewModel.uploadGroupPicture(b, m, f) { url -> if (url != null) editPicture = url }
                            },
                            onRemove = { editPicture = null }
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = editName,
                            onValueChange = { editName = it },
                            label = { Text(stringResource(R.string.group_name_label)) },
                            singleLine = true
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { editingMeta = false }) { Text(stringResource(R.string.common_cancel)) }
                            Button(
                                onClick = {
                                    groupViewModel.updateGroupMetadata(editName, editPicture)
                                    editingMeta = false
                                },
                                enabled = editName.isNotBlank() && !uploadingPicture
                            ) { Text(stringResource(R.string.common_save)) }
                        }
                    } else {
                        // Avatar gruppo (foto o iniziale)
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            if (group.picture != null && showExternalAvatars) {
                                AsyncImage(
                                    model = group.picture,
                                    contentDescription = stringResource(R.string.group_picture),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Text(
                                    group.name.take(1).uppercase(),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 28.sp
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                group.name,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            if (isAdmin) {
                                Spacer(Modifier.width(6.dp))
                                TextButton(onClick = {
                                    editName = group.name
                                    editPicture = group.picture
                                    editingMeta = true
                                }) { Text(stringResource(R.string.common_edit)) }
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    val tipoLabel = if (group.groupType == "small") stringResource(R.string.group_kind_small)
                        else stringResource(R.string.group_kind_large)
                    val accessoLabel = if (group.access == "open") stringResource(R.string.group_open)
                        else stringResource(R.string.group_closed)
                    Text(
                        "$tipoLabel · $accessoLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // Link d'invito: l'admin invita a qualsiasi gruppo; nei gruppi aperti
                    // Tipo B il link porta la chiave, quindi chiunque ce l'abbia può entrare.
                    val canInvite = isAdmin || (group.access == "open" && group.groupType == "large")
                    if (canInvite) {
                        val context = LocalContext.current
                        val stringResources = LocalResources.current
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        Spacer(Modifier.height(14.dp))
                        OutlinedButton(onClick = {
                            groupViewModel.buildInviteLink(group.groupId) { link ->
                                if (link != null) {
                                    // L'invito fa entrare nel gruppo: stesso trattamento
                                    // dei segreti negli appunti (A-SEC-8).
                                    copiaSegretoNegliAppunti(context, stringResources.getString(R.string.clip_label_invite), link)
                                    scope.launch {
                                        snackbarHostState.showSnackbar(
                                            stringResources.getString(R.string.group_invite_link_copied)
                                        )
                                    }
                                } else {
                                    scope.launch {
                                        snackbarHostState.showSnackbar(
                                            stringResources.getString(R.string.group_invite_link_failed)
                                        )
                                    }
                                }
                            }
                        }) {
                            Text(stringResource(R.string.group_copy_invite_link))
                        }
                    }
                }
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                // Sezione richieste in attesa (solo admin)
                if (isAdmin && joinRequests.isNotEmpty()) {
                    item(key = "req_header") {
                        Text(
                            stringResource(R.string.group_pending_requests, joinRequests.size),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    items(joinRequests, key = { "req_$it" }, contentType = { "request" }) { pubkey ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(avatarColorFromPubkey(pubkey)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    pubkey.take(1).uppercase(),
                                    color = Color.White, // sfondo della palette avatar: vedi ProfileAvatar (A-UX-5)
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                NpubUtils.npubShort(pubkey),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { groupViewModel.approveJoinRequest(pubkey) }) {
                                Text(stringResource(R.string.group_approve), color = MaterialTheme.colorScheme.primary)
                            }
                            TextButton(onClick = { groupViewModel.rejectJoinRequest(pubkey) }) {
                                Text(stringResource(R.string.common_decline), color = MaterialTheme.colorScheme.error)
                            }
                        }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                            thickness = 0.5.dp,
                            modifier = Modifier.padding(start = 68.dp)
                        )
                    }
                    item(key = "req_footer_divider") { HorizontalDivider() }
                }

                // Sezione membri
                item(key = "members_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.group_members_header, members.size),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (isAdmin && activeGroup?.removed != true && activeGroup?.unconfirmed != true) {
                            TextButton(onClick = { showAddMemberDialog = true }) {
                                Icon(
                                    Icons.Default.PersonAdd,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.group_add_member))
                            }
                        }
                    }
                }

                items(members, key = { it.pubkey }, contentType = { "member" }) { member ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Avatar membro (prima lettera della pubkey)
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(avatarColorFromPubkey(member.pubkey)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                member.pubkey.take(1).uppercase(),
                                color = Color.White, // sfondo della palette avatar: vedi ProfileAvatar (A-UX-5)
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                memberNames[member.pubkey] ?: NpubUtils.npubShort(member.pubkey),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (member.pubkey == myPubkey) {
                                Text(
                                    stringResource(R.string.chat_you),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        if (member.role == "admin") {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    stringResource(R.string.group_admin),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        // Gli admin possono rimuovere i non-admin (esclusi se stessi)
                        if (isAdmin && member.role != "admin" && member.pubkey != myPubkey) {
                            val memberLabel = memberNames[member.pubkey] ?: NpubUtils.npubShort(member.pubkey)
                            IconButton(
                                onClick = { memberToRemove = member.pubkey to memberLabel },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.group_remove_member),
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                        thickness = 0.5.dp,
                        modifier = Modifier.padding(start = 68.dp)
                    )
                }
            }

            // Bottone "Esci dal gruppo" (Scaffold gestisce già il padding inferiore)
            Button(
                onClick = { showLeaveConfirm = true },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp)
            ) {
                Text(stringResource(R.string.conv_leave_group_title))
            }
        }
    }

    memberToRemove?.let { (pubkey, memberLabel) ->
        AlertDialog(
            onDismissRequest = { memberToRemove = null },
            title = { Text(stringResource(R.string.group_remove_member)) },
            text = { Text(memberLabel) },
            confirmButton = {
                TextButton(onClick = {
                    memberToRemove = null
                    groupViewModel.removeMember(pubkey)
                }) {
                    Text(stringResource(R.string.common_remove), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { memberToRemove = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showAddMemberDialog) {
        val existingPubkeys = remember(members) { members.map { it.pubkey.lowercase() }.toSet() }
        AddGroupMemberDialog(
            candidateContacts = candidateContacts.filter { (pk, _) -> pk.lowercase() !in existingPubkeys },
            existingMemberPubkeys = existingPubkeys,
            onResolve = { input, cb -> groupViewModel.resolveMember(input, cb) },
            onAdd = { pubkey ->
                showAddMemberDialog = false
                groupViewModel.addMember(pubkey)
            },
            onDismiss = { showAddMemberDialog = false },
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
                    groupViewModel.leaveGroup(onLeftGroup)
                }) {
                    Text(stringResource(R.string.conv_leave), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveConfirm = false }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }
}

@Composable
private fun AddGroupMemberDialog(
    candidateContacts: List<Pair<String, String>>,
    existingMemberPubkeys: Set<String>,
    onResolve: (String, (String?) -> Unit) -> Unit,
    onAdd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var resolving by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.group_add_member)) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        errorRes = null
                    },
                    label = { Text(stringResource(R.string.drive_recipient_hint)) },
                    singleLine = true,
                    isError = errorRes != null,
                    supportingText = errorRes?.let { res -> { Text(stringResource(res)) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (candidateContacts.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.group_add_member_contacts_header),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                    ) {
                        items(candidateContacts, key = { it.first }, contentType = { "contact" }) { (pubkey, displayName) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .clickable { onAdd(pubkey) }
                                    .padding(horizontal = 4.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(avatarColorFromPubkey(pubkey)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        displayName.take(1).uppercase(),
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(displayName, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                    Text(
                                        NpubUtils.npubShort(pubkey),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = input.isNotBlank() && !resolving,
                onClick = {
                    resolving = true
                    errorRes = null
                    onResolve(input.trim()) { hex ->
                        resolving = false
                        when {
                            hex == null -> errorRes = R.string.conv_input_invalid
                            hex.lowercase() in existingMemberPubkeys -> errorRes = R.string.group_member_already_added
                            else -> onAdd(hex)
                        }
                    }
                },
            ) {
                Text(
                    stringResource(
                        if (resolving) R.string.conv_resolving else R.string.group_add_member_confirm
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

// Stesso algoritmo deterministico di avatarColor in ConversationListScreen
private fun avatarColorFromPubkey(pubkey: String): androidx.compose.ui.graphics.Color {
    val colors = listOf(0xFF6B21A8L, 0xFF7C3AEDL, 0xFF2563EBL, 0xFF059669L,
        0xFFD97706L, 0xFFDC2626L, 0xFF0891B2L, 0xFF7C2D12L)
    val index = (pubkey.take(8).toLongOrNull(16) ?: 0L).mod(colors.size.toLong()).toInt()
    return androidx.compose.ui.graphics.Color(colors[index])
}
