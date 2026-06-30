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

/** Pannello "I miei nomi": lista delle entry possedute + azioni (Fase 3a). */
@Composable
fun MyNamesSection(ui: Nip05UiState, viewModel: Nip05ViewModel) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "I miei nomi",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (ui.namesLoaded) {
                IconButton(onClick = viewModel::loadMyNames, enabled = !ui.namesLoading) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Aggiorna")
                }
            }
        }

        when {
            ui.namesLoading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(10.dp))
                Text("Carico…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            !ui.namesLoaded -> OutlinedButton(
                onClick = viewModel::loadMyNames,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Carica i miei nomi") }

            ui.myNames.isEmpty() -> Text(
                "Non hai ancora registrato nomi.",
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
            Text(ui.rowError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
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
                    "● È il tuo NIP-05 attuale",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else if (isActive) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { viewModel.useAsMyNip05(n.name) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Usa come mio NIP-05") }
            }

            if (canRenew || isActive || canRestore) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (canRenew) {
                        Button(onClick = { viewModel.renew(n.name, n.tier ?: Tier.ONE_YEAR) }, enabled = !busy) {
                            Text("Rinnova")
                        }
                    }
                    if (isActive) {
                        OutlinedButton(onClick = { confirmRevoke = true }, enabled = !busy) { Text("Revoca") }
                    }
                    if (canRestore) {
                        Button(onClick = { viewModel.restore(n.name) }, enabled = !busy) { Text("Ripristina") }
                    }
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }
        }
    }

    if (confirmRevoke) {
        AlertDialog(
            onDismissRequest = { confirmRevoke = false },
            title = { Text("Revocare ${n.name}@flectos.com?") },
            text = { Text("Smetterà di risolvere. Potrai ripristinarlo gratis entro 7 giorni, poi tornerà libero.") },
            confirmButton = {
                TextButton(onClick = { confirmRevoke = false; viewModel.revoke(n.name) }) { Text("Revoca") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRevoke = false }) { Text("Annulla") }
            },
        )
    }
}

private fun statusLine(n: MyName, now: Long): String {
    val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
    fun fmt(ts: Long?): String = ts?.let { sdf.format(Date(it * 1000)) } ?: ""
    return when (n.status) {
        EntryStatus.ACTIVE ->
            if (n.expiresAt == null) "Attivo · a vita" else "Attivo · scade il ${fmt(n.expiresAt)}"
        EntryStatus.GRACE -> "In scadenza · rinnova entro il ${fmt(n.graceUntil)}"
        EntryStatus.PENDING -> "In attesa di pagamento"
        EntryStatus.REVOKED ->
            if (n.graceUntil != null && n.graceUntil > now) "Revocato · ripristinabile fino al ${fmt(n.graceUntil)}"
            else "Revocato"
        EntryStatus.FREE -> "Libero"
    }
}
