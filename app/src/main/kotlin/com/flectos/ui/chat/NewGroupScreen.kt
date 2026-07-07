package com.flectos.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewGroupScreen(
    onBack: () -> Unit,
    onCreated: (groupId: String) -> Unit,
    groupViewModel: GroupViewModel = hiltViewModel()
) {
    var name by remember { mutableStateOf("") }
    var memberInput by remember { mutableStateOf("") }
    var memberPubkeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var isLarge by remember { mutableStateOf(false) }
    var isOpen by remember { mutableStateOf(false) }
    var memberError by remember { mutableStateOf<String?>(null) }
    var resolving by remember { mutableStateOf(false) }
    var picture by remember { mutableStateOf<String?>(null) }
    val uploadingPicture by groupViewModel.uploadingPicture.collectAsState()

    val groupType = if (isLarge) "large" else "small"
    val access = if (isOpen) "open" else "closed"
    val canCreate = name.isNotBlank() && memberPubkeys.isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Crea gruppo") },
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
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            // Foto del gruppo (opzionale)
            GroupPicturePicker(
                picture = picture,
                name = name,
                uploading = uploadingPicture,
                onPick = { bytes, mime, fileName ->
                    groupViewModel.uploadGroupPicture(bytes, mime, fileName) { url -> if (url != null) picture = url }
                },
                onRemove = { picture = null },
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Nome gruppo") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Tipo: piccolo / grande
            Text(
                "Tipo",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FilterChip(
                    selected = !isLarge,
                    onClick = { isLarge = false },
                    label = { Text("Piccolo (≤10, NIP-17)") },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = isLarge,
                    onClick = { isLarge = true },
                    label = { Text("Grande (>10, chiave simmetrica)") },
                    modifier = Modifier.weight(1f)
                )
            }

            // Accesso: chiuso / aperto
            Text(
                "Accesso",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FilterChip(
                    selected = !isOpen,
                    onClick = { isOpen = false },
                    label = { Text("Chiuso") },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = isOpen,
                    onClick = { isOpen = true },
                    label = { Text("Aperto") },
                    modifier = Modifier.weight(1f)
                )
            }

            // Campo aggiunta membri
            Text(
                "Membri (${memberPubkeys.size})",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = memberInput,
                    onValueChange = { memberInput = it; memberError = null },
                    label = { Text("npub, hex o nome@dominio") },
                    isError = memberError != null,
                    supportingText = memberError?.let { { Text(it) } },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    enabled = !resolving,
                    onClick = {
                        val trimmed = memberInput.trim()
                        if (trimmed.isNotEmpty() && !resolving) {
                            resolving = true
                            memberError = null
                            groupViewModel.resolveMember(trimmed) { hex ->
                                resolving = false
                                when {
                                    hex == null -> memberError = "npub, hex o NIP-05 (nome@dominio) non valido"
                                    hex in memberPubkeys -> memberError = "Membro già aggiunto"
                                    else -> {
                                        memberPubkeys = memberPubkeys + hex
                                        memberInput = ""
                                    }
                                }
                            }
                        }
                    }
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = "Aggiungi membro",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Lista membri aggiunti
            if (memberPubkeys.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(memberPubkeys) { pubkey ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    com.flectos.domain.crypto.NpubUtils.npubShort(pubkey),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                IconButton(
                                    onClick = { memberPubkeys = memberPubkeys - pubkey },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Rimuovi",
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                Spacer(Modifier.weight(1f))
            }

            Button(
                onClick = {
                    groupViewModel.createGroup(name, picture, memberPubkeys, groupType, access)
                    onCreated("")
                },
                enabled = canCreate,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
            ) {
                Text("Crea")
            }
        }
    }
}
