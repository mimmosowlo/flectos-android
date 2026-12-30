package com.flectos.ui.drive

import com.flectos.util.copiaSegretoNegliAppunti
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import com.flectos.ui.navigation.IncomingShare
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.domain.drive.DriveEntry
import androidx.compose.ui.res.stringResource
import com.flectos.R
import com.flectos.ui.theme.FlectosBrand
import com.flectos.ui.theme.FloatingHeroImage
import com.flectos.ui.theme.ShimmerBox
import com.flectos.ui.theme.pressScale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveScreen(
    onBack: () -> Unit,
    viewModel: DriveViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val stringResources = LocalResources.current
    val resolver = context.contentResolver
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val selection by viewModel.selection.collectAsStateWithLifecycle()
    val shareContacts by viewModel.shareContacts.collectAsStateWithLifecycle()
    val selectionMode = selection.isNotEmpty()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    var searchActive by remember { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(searchActive) {
        if (searchActive) searchFocusRequester.requestFocus()
    }
    val currentFolder = (state as? DriveUiState.Ready)?.folder ?: "/"
    BackHandler(enabled = selectionMode || searchActive || currentFolder != "/") {
        when {
            selectionMode -> viewModel.clearSelection()
            searchActive -> {
                searchActive = false
                viewModel.setSearchQuery("")
            }
            else -> viewModel.goUp()
        }
    }

    var pendingDownload by remember { mutableStateOf<DriveEntry?>(null) }
    var confirmDelete by remember { mutableStateOf<DriveEntry?>(null) }
    var renameTarget by remember { mutableStateOf<DriveEntry?>(null) }
    var moveTarget by remember { mutableStateOf<DriveEntry?>(null) }
    var showNewFolder by remember { mutableStateOf(false) }
    var shareUrl by remember { mutableStateOf<String?>(null) }
    var sendTarget by remember { mutableStateOf<DriveEntry?>(null) }
    var bulkDeleteConfirm by remember { mutableStateOf(false) }
    var bulkMoveOpen by remember { mutableStateOf(false) }

    val pendingDriveShare by IncomingShare.pendingForDrive.collectAsStateWithLifecycle()
    LaunchedEffect(pendingDriveShare, state) {
        if (pendingDriveShare != null && state is DriveUiState.Ready) {
            val sharedList = IncomingShare.consumeForDrive() ?: return@LaunchedEffect
            val batch = mutableListOf<PendingDriveUpload>()
            for (shared in sharedList) {
                val uri = shared.uri
                var name = shared.displayName
                var size = 0L
                runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            if (!c.isNull(0)) name = IncomingShare.sanitizeFileName(c.getString(0), shared.mimeType)
                            if (!c.isNull(1)) size = c.getLong(1)
                        }
                    }
                }
                var lastModified = 0L
                runCatching {
                    resolver.query(uri, arrayOf(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                        if (c.moveToFirst() && !c.isNull(0)) lastModified = c.getLong(0)
                    }
                }
                val mime = com.flectos.util.SafeMime.normalizeDeclared(resolver.getType(uri) ?: shared.mimeType)
                val input = runCatching { resolver.openInputStream(uri) }.getOrNull()
                if (input != null) {
                    batch.add(PendingDriveUpload(input, size, name, mime, lastModified))
                }
            }
            if (batch.isEmpty()) {
                scope.launch {
                    snackbarHostState.showSnackbar(stringResources.getString(R.string.drive_file_unreadable))
                }
            } else if (batch.size == 1) {
                val single = batch.first()
                viewModel.upload(single.input, single.size, single.name, single.mime, single.lastModified)
            } else {
                viewModel.uploadBatch(batch)
            }
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            var name = "file"
            var size = 0L
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    if (!c.isNull(0)) name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
            // Data di modifica: entra nell'impronta della RIPRESA, e serve a
            // distinguere due file con lo stesso nome e la stessa dimensione.
            // Non tutti i provider la espongono: senza, l'impronta resta
            // nome+dimensione, che è quello che c'era prima di questo campo.
            var lastModified = 0L
            runCatching {
                resolver.query(uri, arrayOf(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) lastModified = c.getLong(0)
                }
            }
            val mime = resolver.getType(uri) ?: "application/octet-stream"
            val input = resolver.openInputStream(uri)
            if (input != null) viewModel.upload(input, size, name, mime, lastModified)
            else scope.launch {
                snackbarHostState.showSnackbar(stringResources.getString(R.string.drive_file_unreadable))
            }
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val entry = pendingDownload
        pendingDownload = null
        if (uri != null && entry != null) {
            val out = resolver.openOutputStream(uri)
            if (out != null) viewModel.download(entry, out) { ok ->
                scope.launch {
                    snackbarHostState.showSnackbar(
                        if (ok) stringResources.getString(R.string.drive_downloaded, entry.name)
                        else stringResources.getString(R.string.drive_download_failed)
                    )
                }
            } else scope.launch {
                snackbarHostState.showSnackbar(stringResources.getString(R.string.drive_create_file_failed))
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (selectionMode) {
                TopAppBar(
                    title = { Text(stringResource(R.string.drive_selected_count, selection.size)) },
                    navigationIcon = {
                        IconButton(onClick = { viewModel.clearSelection() }) { Icon(Icons.Default.Close, stringResource(R.string.chat_clear_selection)) }
                    },
                    actions = {
                        IconButton(onClick = { bulkMoveOpen = true }) { Icon(Icons.AutoMirrored.Filled.DriveFileMove, stringResource(R.string.drive_move)) }
                        IconButton(onClick = { bulkDeleteConfirm = true }) { Icon(Icons.Default.Delete, stringResource(R.string.common_delete)) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            } else if (searchActive) {
                TopAppBar(
                    title = {
                        TextField(
                            value = searchQuery,
                            onValueChange = viewModel::setSearchQuery,
                            placeholder = { Text(stringResource(R.string.drive_search_placeholder)) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocusRequester),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            searchActive = false
                            viewModel.setSearchQuery("")
                        }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
                        }
                    },
                    actions = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.setSearchQuery("") }) {
                                Icon(Icons.Default.Close, stringResource(R.string.conv_close_search))
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            } else {
                TopAppBar(
                    title = { Text(stringResource(R.string.drive_title)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back)) }
                    },
                    actions = {
                        if (state is DriveUiState.Ready) {
                            IconButton(onClick = { searchActive = true }) { Icon(Icons.Default.Search, stringResource(R.string.drive_search)) }
                            IconButton(onClick = { showNewFolder = true }) { Icon(Icons.Default.CreateNewFolder, stringResource(R.string.drive_new_folder)) }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            }
        },
        floatingActionButton = {
            if (state is DriveUiState.Ready && busy == null && !selectionMode && !searchActive) {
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
                            onClick = { pickLauncher.launch(arrayOf("*/*")) },
                        )
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = FlectosBrand.onGradient())
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(R.string.drive_upload),
                        color = FlectosBrand.onGradient(),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val s = state) {
                is DriveUiState.Loading -> DriveLoadingSkeleton()
                is DriveUiState.Error -> Centered {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                        Text(
                            stringResource(s.errore.messaggio, s.errore.dettaglio.orEmpty()),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.size(12.dp))
                        TextButton(onClick = { viewModel.load() }) {
                            Text(stringResource(R.string.common_retry))
                        }
                    }
                }
                is DriveUiState.Ready -> Column(Modifier.fillMaxSize()) {
                    if (!s.isSearching && s.folder != "/") {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { viewModel.goUp() }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                            Text(s.folder, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (s.subfolders.isEmpty() && s.files.isEmpty()) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                                if (s.isSearching) {
                                    Text(
                                        stringResource(R.string.drive_search_empty, searchQuery.trim()),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    FloatingHeroImage(
                                        drawableRes = R.drawable.empty_drive_3d,
                                        size = 128.dp,
                                    )
                                    Spacer(Modifier.size(10.dp))
                                    Text(
                                        stringResource(R.string.drive_empty_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(Modifier.size(6.dp))
                                    Text(
                                        stringResource(R.string.drive_empty_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(bottom = 88.dp),
                        ) {
                            items(s.subfolders, key = { "d_$it" }, contentType = { "folder" }) { name ->
                                FolderRow(
                                    name = name,
                                    onClick = { viewModel.enterFolder(name) },
                                    modifier = Modifier.animateItem(),
                                )
                            }
                            items(s.files, key = { it.id }, contentType = { "file" }) { entry ->
                                FileRow(
                                    entry = entry,
                                    selected = entry.id in selection,
                                    selectionMode = selectionMode,
                                    showFolder = s.isSearching,
                                    onClick = { if (selectionMode) viewModel.toggleSelect(entry.id) else viewModel.openPreview(entry, context.cacheDir) },
                                    onLongClick = { viewModel.toggleSelect(entry.id) },
                                    onPreview = { viewModel.openPreview(entry, context.cacheDir) },
                                    onDownload = { pendingDownload = entry; saveLauncher.launch(entry.name) },
                                    onShare = { viewModel.createShare(entry) { url -> shareUrl = url } },
                                    onSendToContact = { sendTarget = entry },
                                    onRename = { renameTarget = entry },
                                    onMove = { moveTarget = entry },
                                    onDelete = { confirmDelete = entry },
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }
                    }
                }
            }

            busy?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.inverseSurface,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.inverseOnSurface)
                        Spacer(Modifier.width(12.dp))
                        val busyText = if (msg.args.isNotEmpty()) {
                            stringResource(msg.messaggio, *msg.args.toTypedArray())
                        } else {
                            stringResource(msg.messaggio, msg.argomento.orEmpty())
                        }
                        Text(
                            busyText,
                            color = MaterialTheme.colorScheme.inverseOnSurface
                        )
                    }
                }
            }
        }
    }

    confirmDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.drive_delete_file_title)) },
            text = { Text(stringResource(R.string.drive_delete_file_body, entry.name)) },
            confirmButton = {
                TextButton(onClick = { viewModel.delete(entry); confirmDelete = null }) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) {
                Text(stringResource(R.string.common_cancel))
            } },
        )
    }

    renameTarget?.let { entry ->
        TextInputDialog(
            title = stringResource(R.string.drive_rename),
            initial = entry.name,
            confirmLabel = stringResource(R.string.common_save),
            onConfirm = { viewModel.rename(entry, it); renameTarget = null },
            onDismiss = { renameTarget = null },
        )
    }

    if (showNewFolder) {
        TextInputDialog(
            title = stringResource(R.string.drive_new_folder),
            initial = "",
            confirmLabel = stringResource(R.string.group_create_action),
            onConfirm = { viewModel.newFolder(it); showNewFolder = false },
            onDismiss = { showNewFolder = false },
        )
    }

    shareUrl?.let { url ->
        AlertDialog(
            onDismissRequest = { shareUrl = null },
            title = { Text(stringResource(R.string.drive_share_link_title)) },
            text = {
                Column {
                    Text(
                        stringResource(R.string.drive_share_link_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(url, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, url) },
                            stringResources.getString(R.string.drive_share_link_chooser),
                        ),
                    )
                    shareUrl = null
                }) { Text(stringResource(R.string.drive_share)) }
            },
            dismissButton = {
                var linkCopied by remember(url) { mutableStateOf(false) }
                LaunchedEffect(linkCopied) {
                    if (linkCopied) {
                        kotlinx.coroutines.delay(2_000)
                        linkCopied = false
                    }
                }
                Row {
                    TextButton(onClick = {
                        // Il link porta la chiave del file dopo `#k=`: chi lo legge
                        // dagli appunti apre il file. Segnato sensibile e cancellato
                        // da solo, come la nsec (audit 2026-12-05, A-SEC-8).
                        copiaSegretoNegliAppunti(context, stringResources.getString(R.string.clip_label_drive_link), url)
                        linkCopied = true
                    }) {
                        Text(
                            stringResource(
                                if (linkCopied) R.string.settings_copied else R.string.common_copy
                            )
                        )
                    }
                    TextButton(onClick = { shareUrl = null }) {
                        Text(stringResource(R.string.common_close))
                    }
                }
            },
        )
    }

    sendTarget?.let { entry ->
        var selectedContact by remember(entry.id) { mutableStateOf<DriveShareContact?>(null) }
        var recipient by remember(entry.id) { mutableStateOf("") }
        var sending by remember(entry.id) { mutableStateOf(false) }
        val effectiveRecipient = selectedContact?.pubkey ?: recipient.trim()
        AlertDialog(
            onDismissRequest = { if (!sending) sendTarget = null },
            title = { Text(stringResource(R.string.drive_send_in_chat)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.drive_send_body, entry.name),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (shareContacts.isNotEmpty()) {
                        Text(
                            stringResource(R.string.drive_select_contact),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            shareContacts.forEach { contact ->
                                val isSelected = selectedContact?.pubkey == contact.pubkey
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                            else Color.Transparent
                                        )
                                        .clickable(enabled = !sending) {
                                            selectedContact = if (isSelected) null else contact
                                            if (!isSelected) recipient = ""
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            contact.displayName.take(1).uppercase(),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            contact.displayName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (contact.displayName != contact.shortNpub) {
                                            Text(
                                                contact.shortNpub,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = recipient,
                        onValueChange = {
                            recipient = it
                            if (it.isNotEmpty()) selectedContact = null
                        },
                        singleLine = true,
                        enabled = !sending,
                        label = { Text(stringResource(R.string.drive_recipient_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = effectiveRecipient.isNotBlank() && !sending,
                    onClick = {
                        sending = true
                        viewModel.shareToContact(entry, effectiveRecipient) { ok, errore ->
                            sending = false
                            val testo = when {
                                ok -> stringResources.getString(R.string.drive_sent)
                                errore != null -> stringResources.getString(
                                    errore.messaggio,
                                    errore.dettaglio.orEmpty()
                                )
                                else -> stringResources.getString(R.string.drive_send_failed)
                            }
                            if (ok) sendTarget = null
                            scope.launch { snackbarHostState.showSnackbar(testo) }
                        }
                    },
                ) {
                    Text(
                        if (sending) stringResource(R.string.drive_sending)
                        else stringResource(R.string.common_send)
                    )
                }
            },
            dismissButton = { TextButton(enabled = !sending, onClick = { sendTarget = null }) {
                Text(stringResource(R.string.common_cancel))
            } },
        )
    }

    moveTarget?.let { entry ->
        val folders = viewModel.folders()
        AlertDialog(
            onDismissRequest = { moveTarget = null },
            title = { Text(stringResource(R.string.drive_move_to)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    folders.forEach { f ->
                        Text(
                            if (f == "/") stringResource(R.string.drive_root) else f,
                            modifier = Modifier.fillMaxWidth().clickable { viewModel.move(entry, f); moveTarget = null }.padding(vertical = 12.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { moveTarget = null }) {
                Text(stringResource(R.string.common_cancel))
            } },
        )
    }

    if (bulkDeleteConfirm) {
        val count = selection.size
        AlertDialog(
            onDismissRequest = { bulkDeleteConfirm = false },
            title = { Text(stringResource(R.string.drive_delete_file_title)) },
            text = { Text(stringResource(R.string.drive_bulk_delete_body, count)) },
            confirmButton = {
                TextButton(onClick = { viewModel.bulkDelete(); bulkDeleteConfirm = false }) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { bulkDeleteConfirm = false }) {
                Text(stringResource(R.string.common_cancel))
            } },
        )
    }

    if (bulkMoveOpen) {
        val folders = viewModel.folders()
        AlertDialog(
            onDismissRequest = { bulkMoveOpen = false },
            title = { Text(stringResource(R.string.drive_move_selected_to)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    folders.forEach { f ->
                        Text(
                            if (f == "/") stringResource(R.string.drive_root) else f,
                            modifier = Modifier.fillMaxWidth().clickable { viewModel.bulkMove(f); bulkMoveOpen = false }.padding(vertical = 12.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { bulkMoveOpen = false }) {
                Text(stringResource(R.string.common_cancel))
            } },
        )
    }

    preview?.let { p ->
        DrivePreviewDialog(data = p, onDismiss = { viewModel.closePreview() })
    }
}

@Composable
private fun DriveLoadingSkeleton() {
    val widths = remember { listOf(0.70f, 0.56f, 0.78f, 0.62f, 0.68f, 0.55f) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        widths.forEach { w ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShimmerBox(modifier = Modifier.size(28.dp), shape = CircleShape)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ShimmerBox(modifier = Modifier.fillMaxWidth(w).height(14.dp))
                    ShimmerBox(modifier = Modifier.fillMaxWidth(0.30f).height(10.dp))
                }
            }
        }
    }
}

@Composable
private fun FolderRow(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    entry: DriveEntry,
    selected: Boolean,
    selectionMode: Boolean,
    showFolder: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onSendToContact: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    val folderLabel = if (entry.folder == "/") stringResource(R.string.drive_root) else entry.folder
    val subtitle = if (showFolder) "$folderLabel · ${fmtBytes(entry.size)}" else fmtBytes(entry.size)
    val rowBg by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f) else Color.Transparent,
        animationSpec = tween(160),
        label = "drive_row_bg",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .background(rowBg)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (selected) Icons.Default.CheckCircle else Icons.Default.Description,
            null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!selectionMode) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.drive_actions)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.drive_preview)) },
                        onClick = { menu = false; onPreview() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.drive_download)) },
                        onClick = { menu = false; onDownload() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.drive_send_in_chat)) },
                        onClick = { menu = false; onSendToContact() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.drive_public_link)) },
                        onClick = { menu = false; onShare() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.drive_move)) },
                        onClick = { menu = false; onMove() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.drive_rename)) },
                        onClick = { menu = false; onRename() }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.common_delete)) },
                        onClick = { menu = false; onDelete() }
                    )
                }
            }
        }
    }
}

@Composable
private fun TextInputDialog(
    title: String,
    initial: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { onConfirm(text) }) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

private fun fmtBytes(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024L * 1024 -> "${n / 1024} KB"
    n < 1024L * 1024 * 1024 -> "%.1f MB".format(n / (1024.0 * 1024))
    else -> "%.2f GB".format(n / (1024.0 * 1024 * 1024))
}
