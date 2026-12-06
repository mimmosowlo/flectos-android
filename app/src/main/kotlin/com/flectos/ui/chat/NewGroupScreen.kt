package com.flectos.ui.chat

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.R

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
    // Id di risorsa, non frase: vedi `LoginUiState.Error`.
    var memberError by remember { mutableStateOf<Int?>(null) }
    var resolving by remember { mutableStateOf(false) }
    var picture by remember { mutableStateOf<String?>(null) }
    val uploadingPicture by groupViewModel.uploadingPicture.collectAsState()
    val creating by groupViewModel.creating.collectAsState()
    val createError by groupViewModel.createError.collectAsState()
    val createdGroupId by groupViewModel.createdGroupId.collectAsState()
    val showExternalAvatars by groupViewModel.showExternalAvatars.collectAsState()

    LaunchedEffect(createdGroupId) {
        createdGroupId?.let { id ->
            groupViewModel.consumeCreatedGroup()
            onCreated(id)
        }
    }
    // Uscire adesso distruggerebbe il ViewModel e troncherebbe la creazione fra il
    // database e gli inviti: è la stessa corsa di A-UX-2, dal tasto Indietro.
    BackHandler(enabled = creating) {}

    val groupType = if (isLarge) "large" else "small"
    val access = if (isOpen) "open" else "closed"
    val canCreate = name.isNotBlank() && memberPubkeys.isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.group_create_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !creating) {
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
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            // Foto del gruppo (opzionale)
            GroupPicturePicker(
                picture = picture,
                name = name,
                uploading = uploadingPicture,
                showExternalAvatars = showExternalAvatars,
                onPick = { bytes, mime, fileName ->
                    groupViewModel.uploadGroupPicture(bytes, mime, fileName) { url -> if (url != null) picture = url }
                },
                onRemove = { picture = null },
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.group_name_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Tipo: piccolo / grande
            Text(
                stringResource(R.string.group_type),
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
                    label = { Text(stringResource(R.string.group_kind_small_hint)) },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = isLarge,
                    onClick = { isLarge = true },
                    label = { Text(stringResource(R.string.group_kind_large_hint)) },
                    modifier = Modifier.weight(1f)
                )
            }

            // Accesso: chiuso / aperto
            Text(
                stringResource(R.string.group_access),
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
                    label = { Text(stringResource(R.string.group_closed)) },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = isOpen,
                    onClick = { isOpen = true },
                    label = { Text(stringResource(R.string.group_open)) },
                    modifier = Modifier.weight(1f)
                )
            }

            // Campo aggiunta membri
            Text(
                stringResource(R.string.group_members_header, memberPubkeys.size),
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
                    label = { Text(stringResource(R.string.contacts_add_hint)) },
                    isError = memberError != null,
                    supportingText = memberError?.let { id -> { Text(stringResource(id)) } },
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
                                    hex == null -> memberError = R.string.conv_input_invalid
                                    hex in memberPubkeys -> memberError = R.string.group_member_already_added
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
                        contentDescription = stringResource(R.string.group_add_member),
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
                                        contentDescription = stringResource(R.string.common_remove),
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

            if (createError) {
                Text(
                    stringResource(R.string.group_create_failed),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            Button(
                // Si esce dalla schermata solo a gruppo creato: uscendo prima, il
                // ViewModel veniva distrutto e la creazione troncata (A-UX-2).
                onClick = {
                    groupViewModel.createGroup(name, picture, memberPubkeys, groupType, access)
                },
                enabled = canCreate && !creating && !uploadingPicture,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
            ) {
                if (creating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        // Il colore del testo accanto: il pulsante qui è disabilitato.
                        color = LocalContentColor.current,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.group_create_in_progress))
                } else {
                    Text(stringResource(R.string.group_create_action))
                }
            }
        }
    }
}
