package com.flectos.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.flectos.domain.crypto.NpubUtils
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupInfoScreen(
    groupId: String,
    onBack: () -> Unit,
    groupViewModel: GroupViewModel = hiltViewModel()
) {
    val activeGroup by groupViewModel.activeGroup.collectAsState()
    val members by groupViewModel.members.collectAsState()
    val memberNames by groupViewModel.memberNames.collectAsState()
    val joinRequests by groupViewModel.joinRequests.collectAsState()

    val myPubkey = groupViewModel.publicKey
    val myRole = members.firstOrNull { it.pubkey == myPubkey }?.role ?: "member"
    val isAdmin = myRole == "admin"

    var showLeaveConfirm by remember { mutableStateOf(false) }
    var editingMeta by remember { mutableStateOf(false) }
    var editName by remember { mutableStateOf("") }
    var editPicture by remember { mutableStateOf<String?>(null) }
    val uploadingPicture by groupViewModel.uploadingPicture.collectAsState()

    // Se openGroup non è già stato chiamato (navigazione diretta), lo chiama qui
    LaunchedEffect(groupId) {
        if (activeGroup == null || activeGroup?.groupId != groupId) {
            groupViewModel.openGroup(groupId)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Info gruppo") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Indietro")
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
                            onPick = { b, m, f ->
                                groupViewModel.uploadGroupPicture(b, m, f) { url -> if (url != null) editPicture = url }
                            },
                            onRemove = { editPicture = null }
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = editName,
                            onValueChange = { editName = it },
                            label = { Text("Nome gruppo") },
                            singleLine = true
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { editingMeta = false }) { Text("Annulla") }
                            Button(
                                onClick = {
                                    groupViewModel.updateGroupMetadata(editName, editPicture)
                                    editingMeta = false
                                },
                                enabled = editName.isNotBlank() && !uploadingPicture
                            ) { Text("Salva") }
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
                            if (group.picture != null) {
                                AsyncImage(
                                    model = group.picture,
                                    contentDescription = "Foto del gruppo",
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
                                }) { Text("Modifica") }
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    val tipoLabel = if (group.groupType == "small") "Piccolo (NIP-17)" else "Grande (chiave simmetrica)"
                    val accessoLabel = if (group.access == "open") "Aperto" else "Chiuso"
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
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        Spacer(Modifier.height(14.dp))
                        OutlinedButton(onClick = {
                            groupViewModel.buildInviteLink(group.groupId) { link ->
                                if (link != null) {
                                    clipboard.setPrimaryClip(ClipData.newPlainText("invito", link))
                                    Toast.makeText(context, "Link invito copiato", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "Impossibile generare il link", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }) {
                            Text("Copia link invito")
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
                            "Richieste in attesa (${joinRequests.size})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                    items(joinRequests, key = { "req_$it" }) { pubkey ->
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
                                    color = MaterialTheme.colorScheme.onPrimary,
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
                                Text("Approva", color = MaterialTheme.colorScheme.primary)
                            }
                            TextButton(onClick = { groupViewModel.rejectJoinRequest(pubkey) }) {
                                Text("Rifiuta", color = MaterialTheme.colorScheme.error)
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
                    Text(
                        "Membri (${members.size})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }

                items(members, key = { it.pubkey }) { member ->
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
                                color = MaterialTheme.colorScheme.onPrimary,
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
                                    "Tu",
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
                                    "admin",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        // Gli admin possono rimuovere i non-admin (esclusi se stessi)
                        if (isAdmin && member.role != "admin" && member.pubkey != myPubkey) {
                            IconButton(
                                onClick = { groupViewModel.removeMember(member.pubkey) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Rimuovi membro",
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

            // Bottone "Esci dal gruppo"
            Button(
                onClick = { showLeaveConfirm = true },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp)
            ) {
                Text("Esci dal gruppo")
            }
        }
    }

    if (showLeaveConfirm) {
        AlertDialog(
            onDismissRequest = { showLeaveConfirm = false },
            title = { Text("Esci dal gruppo") },
            text = { Text("Vuoi davvero uscire da questo gruppo? Non potrai più leggere i messaggi futuri.") },
            confirmButton = {
                TextButton(onClick = {
                    showLeaveConfirm = false
                    groupViewModel.leaveGroup()
                    onBack()
                }) {
                    Text("Esci", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLeaveConfirm = false }) { Text("Annulla") }
            }
        )
    }
}

// Stesso algoritmo deterministico di avatarColor in ConversationListScreen
private fun avatarColorFromPubkey(pubkey: String): androidx.compose.ui.graphics.Color {
    val colors = listOf(0xFF6B21A8L, 0xFF7C3AEDL, 0xFF2563EBL, 0xFF059669L,
        0xFFD97706L, 0xFFDC2626L, 0xFF0891B2L, 0xFF7C2D12L)
    val index = (pubkey.take(8).toLongOrNull(16) ?: 0L).mod(colors.size.toLong()).toInt()
    return androidx.compose.ui.graphics.Color(colors[index])
}
