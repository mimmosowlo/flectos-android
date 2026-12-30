package com.flectos.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flectos.R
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
        title = { Text(stringResource(R.string.chat_delivery_details)) },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                if (isOwn) {
                    item {
                        Section(stringResource(R.string.chat_delivery_recipient_relays))
                        // Estratto in una val: `trace` è nullable e Kotlin non fa
                        // smart cast su una proprietà di un altro modulo.
                        val discovered = trace?.discovery
                        when {
                            discovered == null -> Muted(stringResource(R.string.chat_delivery_no_data))
                            discovered.isEmpty() -> Text(
                                stringResource(
                                    R.string.chat_delivery_none_found,
                                    trace.discoverySource
                                        ?: stringResource(R.string.chat_delivery_reason_unknown)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            else -> discovered.forEach { RelayLine(short(it)) }
                        }
                        Spacer(Modifier.height(14.dp))

                        val sent = trace?.sent.orEmpty()
                        val ok = sent.count { it.ok }
                        Section(
                            if (sent.isEmpty()) {
                                stringResource(R.string.chat_delivery_published_to)
                            } else {
                                stringResource(
                                    R.string.chat_delivery_published_accepted,
                                    ok,
                                    sent.size
                                )
                            }
                        )
                        if (sent.isEmpty()) {
                            Muted(stringResource(R.string.chat_delivery_no_data_yet))
                        } else {
                            sent.forEach { o ->
                                Row(Modifier.padding(vertical = 2.dp)) {
                                    Icon(
                                        imageVector = if (o.ok) Icons.Default.Check else Icons.Default.Close,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = if (o.ok) Color(0xFF22C55E) else MaterialTheme.colorScheme.error,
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
                    Section(stringResource(R.string.chat_delivery_received_from))
                    val seen = trace?.seen.orEmpty()
                    if (seen.isEmpty()) {
                        Muted(
                            if (isOwn) stringResource(R.string.chat_delivery_own_copy_pending)
                            else stringResource(R.string.chat_delivery_from_archive)
                        )
                    } else {
                        seen.forEach { RelayLine(short(it)) }
                    }
                    Spacer(Modifier.height(10.dp))
                    Muted(stringResource(R.string.chat_delivery_traces_in_memory))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        }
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
