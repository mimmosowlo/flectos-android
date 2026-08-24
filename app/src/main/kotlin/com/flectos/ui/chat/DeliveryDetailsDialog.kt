package com.flectos.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flectos.data.remote.DeliveryTrace

private fun short(url: String) = url.removePrefix("wss://").removeSuffix("/")

/**
 * Dove è passato un messaggio: su quali relay è stato pubblicato e con che esito, e
 * da quali è arrivato.
 *
 * Senza questo dato "il relay ha rifiutato" e "non ci abbiamo nemmeno provato" sono
 * indistinguibili — ed è la differenza che sul client web ha risolto in un test un
 * bug su cui si erano già sbagliate tre ipotesi.
 */
@Composable
fun DeliveryDetailsDialog(
    trace: DeliveryTrace?,
    isOwn: Boolean,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Dettagli consegna") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                if (isOwn) {
                    item {
                        Section("DM-relay del destinatario")
                        // Estratto in una val: `trace` è nullable e Kotlin non fa
                        // smart cast su una proprietà di un altro modulo.
                        val discovered = trace?.discovery
                        when {
                            discovered == null -> Muted("Nessun dato.")
                            discovered.isEmpty() -> Text(
                                "Nessuno trovato — ${trace?.discoverySource ?: "motivo ignoto"}. Il messaggio è " +
                                    "partito solo sui tuoi relay: se il destinatario ha un " +
                                    "inbox, non lo riceverà lì.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            else -> discovered.forEach { RelayLine(short(it)) }
                        }
                        Spacer(Modifier.height(14.dp))

                        val sent = trace?.sent.orEmpty()
                        val ok = sent.count { it.ok }
                        Section(if (sent.isEmpty()) "Pubblicato su" else "Pubblicato su — $ok/${sent.size} accettato")
                        if (sent.isEmpty()) {
                            Muted("Nessun dato: i relay non hanno ancora risposto, o il messaggio è stato inviato prima di aprire l'app.")
                        } else {
                            sent.forEach { o ->
                                Row(Modifier.padding(vertical = 2.dp)) {
                                    Text(
                                        if (o.ok) "✓" else "✗",
                                        color = if (o.ok) Color(0xFF22C55E) else MaterialTheme.colorScheme.error
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            short(o.relay),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                        o.reason?.let {
                                            Text(
                                                it,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }
                item {
                    Section("Ricevuto da")
                    val seen = trace?.seen.orEmpty()
                    if (seen.isEmpty()) {
                        Muted(
                            if (isOwn) "La copia per te non è ancora tornata indietro dai relay."
                            else "Nessun dato: il messaggio era già in archivio da una sessione precedente."
                        )
                    } else {
                        seen.forEach { RelayLine(short(it)) }
                    }
                    Spacer(Modifier.height(10.dp))
                    Muted("Le tracce vivono solo in memoria e si azzerano riavviando l'app.")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Chiudi") } }
    )
}

@Composable
private fun Section(title: String) {
    Text(
        title.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun Muted(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun RelayLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(vertical = 2.dp)
    )
}
