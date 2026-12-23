package com.flectos.ui.nip05

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flectos.domain.model.EntryStatus
import com.flectos.domain.model.MyName
import com.flectos.domain.model.Tier
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.res.stringResource
import com.flectos.R

/** Pannello "I miei nomi": lista delle entry possedute + azioni (Fase 3a). */
@Composable
fun MyNamesSection(ui: Nip05UiState, viewModel: Nip05ViewModel) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.nip05_my_names),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (ui.namesLoaded) {
                IconButton(onClick = viewModel::loadMyNames, enabled = !ui.namesLoading) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.nip05_refresh)
                    )
                }
            }
        }

        when {
            ui.namesLoading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(10.dp))
                Text(
                    stringResource(R.string.nip05_loading),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            !ui.namesLoaded -> OutlinedButton(
                onClick = viewModel::loadMyNames,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.nip05_load_names)) }

            ui.myNames.isEmpty() -> Text(
                stringResource(R.string.nip05_no_names),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            else -> ui.myNames.forEach { entry ->
                MyNameRow(
                    n = entry,
                    busy = ui.busyName == entry.name,
                    currentNip05 = ui.currentNip05,
                    viewModel = viewModel,
                )
                Spacer(Modifier.height(8.dp))
            }
        }

        if (ui.rowError != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(ui.rowError),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun MyNameRow(n: MyName, busy: Boolean, currentNip05: String?, viewModel: Nip05ViewModel) {
    var confirmRevoke by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis() / 1000

    val isActive = n.status == EntryStatus.ACTIVE || n.status == EntryStatus.GRACE
    val canRenew = isActive && n.tier != Tier.LIFETIME
    val canRestore = n.status == EntryStatus.REVOKED && n.graceUntil != null && n.graceUntil > now
    val isCurrent = "${n.name}@flectos.com".equals(currentNip05, ignoreCase = true)

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Text("${n.name}@flectos.com", fontWeight = FontWeight.SemiBold)
            Text(
                statusLine(n, now),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // "Usa come mio NIP-05" / marcatore di quello attuale.
            if (isCurrent) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.nip05_current),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else if (isActive) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { viewModel.useAsMyNip05(n.name) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.nip05_use_as_mine)) }
            }

            if (canRenew || isActive || canRestore) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (canRenew) {
                        Button(onClick = { viewModel.renew(n.name, n.tier ?: Tier.ONE_YEAR) }, enabled = !busy) {
                            Text(stringResource(R.string.nip05_renew))
                        }
                    }
                    if (isActive) {
                        OutlinedButton(onClick = { confirmRevoke = true }, enabled = !busy) {
                            Text(stringResource(R.string.nip05_revoke))
                        }
                    }
                    if (canRestore) {
                        Button(onClick = { viewModel.restore(n.name) }, enabled = !busy) {
                            Text(stringResource(R.string.nip05_restore))
                        }
                    }
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }
        }
    }

    if (confirmRevoke) {
        AlertDialog(
            onDismissRequest = { confirmRevoke = false },
            title = {
                Text(stringResource(R.string.nip05_revoke_title, "${n.name}@flectos.com"))
            },
            text = { Text(stringResource(R.string.nip05_revoke_body)) },
            confirmButton = {
                TextButton(onClick = { confirmRevoke = false; viewModel.revoke(n.name) }) {
                    Text(stringResource(R.string.nip05_revoke))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRevoke = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

/**
 * La riga di stato di un nome.
 *
 * La data la formatta il sistema per la lingua in uso (GLOSSARIO §4.4):
 * `dd/MM/yyyy` e' un formato italiano, e in inglese avrebbe comunque scritto
 * giorno-prima-del-mese.
 */
@Composable
private fun statusLine(n: MyName, now: Long): String {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val sdf = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT, locale)
    fun fmt(ts: Long?): String = ts?.let { sdf.format(Date(it * 1000)) } ?: ""
    return when (n.status) {
        EntryStatus.ACTIVE ->
            if (n.expiresAt == null) stringResource(R.string.nip05_state_lifetime)
            else stringResource(R.string.nip05_state_expires, fmt(n.expiresAt))
        EntryStatus.GRACE ->
            stringResource(R.string.nip05_state_grace, fmt(n.graceUntil))
        EntryStatus.PENDING -> stringResource(R.string.nip05_state_pending)
        EntryStatus.REVOKED ->
            if (n.graceUntil != null && n.graceUntil > now) {
                stringResource(R.string.nip05_state_revoked_until, fmt(n.graceUntil))
            } else {
                stringResource(R.string.nip05_state_revoked)
            }
        EntryStatus.FREE -> stringResource(R.string.nip05_state_free)
    }
}
