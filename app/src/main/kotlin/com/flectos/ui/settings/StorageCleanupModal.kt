package com.flectos.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.data.repository.BlossomBlob
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.flectos.R

private enum class SortMode { SIZE, DATE }

/**
 * "Libera spazio": elenca i blob ORFANI (non referenziati dal manifest corrente),
 * ordinabili per dimensione o data, con selezione per-elemento. I file in uso e
 * l'indice corrente non compaiono (sono protetti per definizione). Parità web:
 * ordinamento + "Elimina tutto".
 */
@Composable
fun StorageCleanupModal(
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
    viewModel: StorageCleanupViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()

    var sort by remember { mutableStateOf(SortMode.SIZE) }
    val selected = remember { mutableStateListOf<String>() }
    var pendingDeleteBlobs by remember { mutableStateOf<List<BlossomBlob>?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp).widthIn(max = 400.dp)) {
                Text(
                    stringResource(R.string.settings_storage_free),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(10.dp))
                when (val s = state) {
                    is StorageCleanupState.Loading -> PurchaseLoading()
                    is StorageCleanupState.Error ->
                        Text(
                            stringResource(s.errore.messaggio, s.errore.dettaglio.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    is StorageCleanupState.Ready -> {
                        if (s.orphans.isEmpty()) {
                            Text(
                                stringResource(R.string.settings_cleanup_nothing),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                "${s.orphans.size} " +
                                    stringResource(R.string.settings_cleanup_orphans) +
                                    " (${fmtBytes(s.reclaimable)})",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(R.string.settings_cleanup_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    stringResource(R.string.settings_cleanup_sort),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                FilterChip(selected = sort == SortMode.SIZE, onClick = { sort = SortMode.SIZE }, label = { Text(stringResource(R.string.settings_cleanup_size)) })
                                FilterChip(selected = sort == SortMode.DATE, onClick = { sort = SortMode.DATE }, label = { Text(stringResource(R.string.settings_cleanup_date)) })
                            }
                            Spacer(Modifier.height(8.dp))
                            val sorted = remember(s.orphans, sort) {
                                if (sort == SortMode.SIZE) s.orphans.sortedByDescending { it.size }
                                else s.orphans.sortedByDescending { it.uploaded }
                            }
                            Box(Modifier.heightIn(max = 320.dp)) {
                                LazyColumn(Modifier.fillMaxWidth()) {
                                    items(sorted, key = { it.sha256 }) { b ->
                                        BlobRow(
                                            blob = b,
                                            checked = b.sha256 in selected,
                                            onToggle = {
                                                if (b.sha256 in selected) selected.remove(b.sha256) else selected.add(b.sha256)
                                            },
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                            val selBlobs = s.orphans.filter { it.sha256 in selected }
                            val selSize = selBlobs.sumOf { it.size }
                            Button(
                                onClick = { pendingDeleteBlobs = selBlobs },
                                enabled = !busy && selBlobs.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    when {
                                        busy -> stringResource(R.string.settings_cleanup_deleting)
                                        selBlobs.isEmpty() ->
                                            stringResource(R.string.settings_cleanup_select)
                                        else -> stringResource(
                                            R.string.settings_cleanup_delete,
                                            fmtBytes(selSize)
                                        )
                                    }
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            OutlinedButton(
                                onClick = { pendingDeleteBlobs = s.orphans },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    stringResource(
                                        R.string.settings_cleanup_delete_all,
                                        fmtBytes(s.reclaimable)
                                    )
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.common_close))
                    }
                }
            }
        }
    }

    pendingDeleteBlobs?.let { targets ->
        val totalBytes = targets.sumOf { it.size }
        AlertDialog(
            onDismissRequest = { pendingDeleteBlobs = null },
            title = { Text(stringResource(R.string.confirm_cleanup_title)) },
            text = { Text(stringResource(R.string.confirm_cleanup_body, targets.size, fmtBytes(totalBytes))) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteBlobs = null
                    viewModel.deleteBlobs(targets) { selected.clear(); onChanged() }
                }) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteBlobs = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun BlobRow(blob: BlossomBlob, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(typeLabel(blob.type), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val locale = androidx.compose.ui.platform.LocalLocale.current.platformLocale
            Text(
                blob.sha256.take(10) + "… · " + (if (blob.uploaded > 0) dataBlob(blob.uploaded, locale) else "—"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(fmtBytes(blob.size), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// Formato di sistema per la lingua in uso (GLOSSARIO §4.4).
private fun dataBlob(secondi: Long, locale: Locale): String =
    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale)
        .format(Date(secondi * 1000))

@Composable
private fun typeLabel(type: String?): String = when (type) {
    "application/vnd.flectos.backup" -> stringResource(R.string.settings_backup)
    "application/vnd.flectos.drive-manifest" -> stringResource(R.string.settings_cleanup_drive_index)
    "application/vnd.flectos.drive-share" -> stringResource(R.string.settings_cleanup_share)
    else -> stringResource(R.string.settings_cleanup_file)
}

private fun fmtBytes(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024L * 1024 -> "${n / 1024} KB"
    n < 1024L * 1024 * 1024 -> "%.1f MB".format(n / (1024.0 * 1024))
    else -> "%.2f GB".format(n / (1024.0 * 1024 * 1024))
}
