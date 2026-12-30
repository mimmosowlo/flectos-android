package com.flectos.ui.conversations

import com.flectos.ui.navigation.IncomingShare
import com.flectos.ui.contacts.QrScanDialog
import com.flectos.domain.contact.ContactInput
import com.flectos.domain.contact.ContactInputParser
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.data.local.entities.GroupEntity
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.domain.DisplayNameResolver
import java.util.*

@Composable
internal fun ShareTargetDialog(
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
internal fun NewChatDialog(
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
