package com.flectos.ui.drive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.domain.drive.DriveEntry

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveScreen(
    onBack: () -> Unit,
    viewModel: DriveViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val preview by viewModel.preview.collectAsState()
    val context = LocalContext.current
    val resolver = context.contentResolver

    val selection by viewModel.selection.collectAsState()
    val selectionMode = selection.isNotEmpty()
    val currentFolder = (state as? DriveUiState.Ready)?.folder ?: "/"
    BackHandler(enabled = selectionMode || currentFolder != "/") {
        if (selectionMode) viewModel.clearSelection() else viewModel.goUp()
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
            val mime = resolver.getType(uri) ?: "application/octet-stream"
            val input = resolver.openInputStream(uri)
            if (input != null) viewModel.upload(input, size, name, mime)
            else Toast.makeText(context, "File non leggibile", Toast.LENGTH_SHORT).show()
        }
    }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val entry = pendingDownload
        pendingDownload = null
        if (uri != null && entry != null) {
            val out = resolver.openOutputStream(uri)
            if (out != null) viewModel.download(entry, out) { ok ->
                Toast.makeText(context, if (ok) "Scaricato: ${entry.name}" else "Download non riuscito", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(context, "Impossibile creare il file", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            if (selectionMode) {
                TopAppBar(
                    title = { Text("${selection.size} selezionati") },
                    navigationIcon = {
                        IconButton(onClick = { viewModel.clearSelection() }) { Icon(Icons.Default.Close, "Annulla") }
                    },
                    actions = {
                        IconButton(onClick = { bulkMoveOpen = true }) { Icon(Icons.AutoMirrored.Filled.DriveFileMove, "Sposta") }
                        IconButton(onClick = { bulkDeleteConfirm = true }) { Icon(Icons.Default.Delete, "Elimina") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            } else {
                TopAppBar(
                    title = { Text("Drive") },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Indietro") }
                    },
                    actions = {
                        if (state is DriveUiState.Ready) {
                            IconButton(onClick = { showNewFolder = true }) { Icon(Icons.Default.CreateNewFolder, "Nuova cartella") }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
            }
        },
        floatingActionButton = {
            if (state is DriveUiState.Ready && busy == null && !selectionMode) {
                ExtendedFloatingActionButton(
                    onClick = { pickLauncher.launch(arrayOf("*/*")) },
                    icon = { Icon(Icons.Default.Add, null) },
                    text = { Text("Carica") },
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val s = state) {
                is DriveUiState.Loading -> Centered { CircularProgressIndicator(strokeWidth = 2.dp) }
                is DriveUiState.Error -> Centered {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                        Text(s.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.size(12.dp))
                        TextButton(onClick = { viewModel.load() }) { Text("Riprova") }
                    }
                }
                is DriveUiState.Ready -> Column(Modifier.fillMaxSize()) {
                    if (s.folder != "/") {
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
                                Text("Cartella vuota", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.size(6.dp))
                                Text("Tocca “Carica” per aggiungere un file cifrato.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                            items(s.subfolders, key = { "d_$it" }) { name ->
                                FolderRow(name = name, onClick = { viewModel.enterFolder(name) })
                            }
                            items(s.files, key = { it.id }) { entry ->
                                FileRow(
                                    entry = entry,
                                    selected = entry.id in selection,
                                    selectionMode = selectionMode,
                                    onClick = { if (selectionMode) viewModel.toggleSelect(entry.id) else viewModel.openPreview(entry, context.cacheDir) },
                                    onLongClick = { viewModel.toggleSelect(entry.id) },
                                    onPreview = { viewModel.openPreview(entry, context.cacheDir) },
                                    onDownload = { pendingDownload = entry; saveLauncher.launch(entry.name) },
                                    onShare = { viewModel.createShare(entry) { url -> shareUrl = url } },
                                    onSendToContact = { sendTarget = entry },
                                    onRename = { renameTarget = entry },
                                    onMove = { moveTarget = entry },
                                    onDelete = { confirmDelete = entry },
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
                        Text(msg, color = MaterialTheme.colorScheme.inverseOnSurface)
                    }
                }
            }
        }
    }

    confirmDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Elimina file") },
            text = { Text("Rimuovere “${entry.name}” dal Drive?") },
            confirmButton = {
                TextButton(onClick = { viewModel.delete(entry); confirmDelete = null }) {
                    Text("Elimina", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Annulla") } },
        )
    }

    renameTarget?.let { entry ->
        TextInputDialog(
            title = "Rinomina",
            initial = entry.name,
            confirmLabel = "Salva",
            onConfirm = { viewModel.rename(entry, it); renameTarget = null },
            onDismiss = { renameTarget = null },
        )
    }

    if (showNewFolder) {
        TextInputDialog(
            title = "Nuova cartella",
            initial = "",
            confirmLabel = "Crea",
            onConfirm = { viewModel.newFolder(it); showNewFolder = false },
            onDismiss = { showNewFolder = false },
        )
    }

    shareUrl?.let { url ->
        AlertDialog(
            onDismissRequest = { shareUrl = null },
            title = { Text("Link di condivisione") },
            text = {
                Column {
                    Text(
                        "Chiunque abbia il link può scaricare il file. Il file resta cifrato; la chiave sta nel link.",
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
                            "Condividi link",
                        ),
                    )
                    shareUrl = null
                }) { Text("Condividi…") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cb.setPrimaryClip(ClipData.newPlainText("share", url))
                        Toast.makeText(context, "Link copiato", Toast.LENGTH_SHORT).show()
                    }) { Text("Copia") }
                    TextButton(onClick = { shareUrl = null }) { Text("Chiudi") }
                }
            },
        )
    }

    sendTarget?.let { entry ->
        var recipient by remember { mutableStateOf("") }
        var sending by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!sending) sendTarget = null },
            title = { Text("Invia in chat") },
            text = {
                Column {
                    Text(
                        "Invia “${entry.name}” a un contatto via messaggio cifrato (NIP-17). La chiave viaggia nel DM, non in un link pubblico.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.size(10.dp))
                    OutlinedTextField(
                        value = recipient,
                        onValueChange = { recipient = it },
                        singleLine = true,
                        enabled = !sending,
                        label = { Text("npub… o nome@dominio") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = recipient.isNotBlank() && !sending,
                    onClick = {
                        sending = true
                        viewModel.shareToContact(entry, recipient) { ok, err ->
                            sending = false
                            Toast.makeText(context, if (ok) "Inviato" else (err ?: "Invio non riuscito"), Toast.LENGTH_SHORT).show()
                            if (ok) sendTarget = null
                        }
                    },
                ) { Text(if (sending) "Invio…" else "Invia") }
            },
            dismissButton = { TextButton(enabled = !sending, onClick = { sendTarget = null }) { Text("Annulla") } },
        )
    }

    moveTarget?.let { entry ->
        val folders = viewModel.folders()
        AlertDialog(
            onDismissRequest = { moveTarget = null },
            title = { Text("Sposta in…") },
            text = {
                Column {
                    folders.forEach { f ->
                        Text(
                            if (f == "/") "/ (radice)" else f,
                            modifier = Modifier.fillMaxWidth().clickable { viewModel.move(entry, f); moveTarget = null }.padding(vertical = 12.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { moveTarget = null }) { Text("Annulla") } },
        )
    }

    if (bulkDeleteConfirm) {
        val count = selection.size
        AlertDialog(
            onDismissRequest = { bulkDeleteConfirm = false },
            title = { Text("Elimina file") },
            text = { Text("Rimuovere $count file dal Drive?") },
            confirmButton = {
                TextButton(onClick = { viewModel.bulkDelete(); bulkDeleteConfirm = false }) {
                    Text("Elimina", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { bulkDeleteConfirm = false }) { Text("Annulla") } },
        )
    }

    if (bulkMoveOpen) {
        val folders = viewModel.folders()
        AlertDialog(
            onDismissRequest = { bulkMoveOpen = false },
            title = { Text("Sposta i selezionati in…") },
            text = {
                Column {
                    folders.forEach { f ->
                        Text(
                            if (f == "/") "/ (radice)" else f,
                            modifier = Modifier.fillMaxWidth().clickable { viewModel.bulkMove(f); bulkMoveOpen = false }.padding(vertical = 12.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { bulkMoveOpen = false }) { Text("Annulla") } },
        )
    }

    preview?.let { p ->
        DrivePreviewDialog(data = p, onDismiss = { viewModel.closePreview() })
    }
}

@Composable
private fun FolderRow(name: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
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
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onSendToContact: () -> Unit,
    onRename: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f) else Color.Transparent)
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
            Text(fmtBytes(entry.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!selectionMode) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Azioni") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Anteprima") }, onClick = { menu = false; onPreview() })
                    DropdownMenuItem(text = { Text("Scarica") }, onClick = { menu = false; onDownload() })
                    DropdownMenuItem(text = { Text("Invia in chat") }, onClick = { menu = false; onSendToContact() })
                    DropdownMenuItem(text = { Text("Link pubblico") }, onClick = { menu = false; onShare() })
                    DropdownMenuItem(text = { Text("Sposta") }, onClick = { menu = false; onMove() })
                    DropdownMenuItem(text = { Text("Rinomina") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Elimina") }, onClick = { menu = false; onDelete() })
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
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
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
