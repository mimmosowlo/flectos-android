package com.flectos.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.data.repository.EntitlementTier
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/**
 * Dialog d'acquisto del piano Inbox: lista piani → invoice Lightning (QR + apri
 * nel wallet + copia) → attesa pagamento (polling) → attivo. `onActivated` scatta
 * quando l'entitlement diventa attivo: il chiamante riallinea lo stato e accende
 * l'inbox.
 */
@Composable
fun InboxPlanModal(
    onDismiss: () -> Unit,
    onActivated: () -> Unit,
    viewModel: InboxPlanViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(state) {
        if (state is InboxPlanState.Success) onActivated()
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(20.dp).widthIn(max = 360.dp)) {
                when (val s = state) {
                    is InboxPlanState.Loading -> LoadingRow()
                    is InboxPlanState.Plans -> PlansContent(s.tiers, onPick = { viewModel.purchase(it) }, onDismiss = onDismiss)
                    is InboxPlanState.Invoice -> InvoiceContent(s, context, onDismiss = onDismiss)
                    is InboxPlanState.Success -> SuccessContent()
                    is InboxPlanState.Error -> ErrorContent(s.message, onRetry = { viewModel.loadPlans() }, onDismiss = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun LoadingRow() {
    Row(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(strokeWidth = 2.dp)
    }
}

@Composable
private fun PlansContent(tiers: List<EntitlementTier>, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    Text("Attiva Flectos Inbox", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Text(
        "Un relay personale che riceve i tuoi DM anche quando il mittente non conosce i tuoi relay. Scegli un piano:",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(14.dp))
    tiers.sortedBy { it.priceSat }.forEach { t ->
        Card(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onPick(t.id) },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${tierName(t.id)} · ${periodLabel(t.durationSec)}", fontWeight = FontWeight.SemiBold)
                    val ret = retentionDays(t)
                    Text(
                        if (ret != null) "Conserva i messaggi per $ret giorni" else "Relay inbox personale",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text("${t.priceSat} sat", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onDismiss) { Text("Annulla") }
    }
}

@Composable
private fun InvoiceContent(s: InboxPlanState.Invoice, context: Context, onDismiss: () -> Unit) {
    Text("Paga per attivare", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Text(
        if (s.amountSat != null) "${s.amountSat} sat · Lightning" else "Pagamento Lightning",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(14.dp))

    val qr = remember(s.bolt11) { generateQrBitmap("lightning:${s.bolt11}", 512) }
    if (qr != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Image(bitmap = qr.asImageBitmap(), contentDescription = "QR invoice", modifier = Modifier.size(220.dp))
        }
        Spacer(Modifier.height(14.dp))
    }

    Button(
        onClick = {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("lightning:${s.bolt11}"))) }
                .onFailure { Toast.makeText(context, "Nessun wallet Lightning trovato", Toast.LENGTH_SHORT).show() }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Apri nel wallet") }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        onClick = {
            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("bolt11", s.bolt11))
            Toast.makeText(context, "Invoice copiata", Toast.LENGTH_SHORT).show()
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("Copia invoice", maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

    Spacer(Modifier.height(14.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text("In attesa del pagamento…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onDismiss) { Text("Chiudi") }
    }
}

@Composable
private fun SuccessContent() {
    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.Center) {
        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
    }
    Text(
        "Inbox attivata!",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ErrorContent(message: String, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Text("Qualcosa è andato storto", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    Spacer(Modifier.height(12.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onDismiss) { Text("Chiudi") }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onRetry) { Text("Riprova") }
    }
}

// ─── Helpers ──────────────────────────────────────────────────────────────────

private fun tierName(id: String): String = when {
    id.startsWith("plus") -> "Plus"
    id.startsWith("base") -> "Base"
    else -> id
}

private fun periodLabel(durationSec: Long?): String = when {
    durationSec == null -> "a vita"
    durationSec >= 360L * 86400 -> "1 anno"
    durationSec >= 28L * 86400 -> "1 mese"
    else -> "${durationSec / 86400} giorni"
}

private fun retentionDays(t: EntitlementTier): Long? = t.quota?.retentionSec?.let { it / 86400 }

private fun generateQrBitmap(content: String, size: Int): Bitmap? = runCatching {
    val bits = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
    Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565).also { bmp ->
        for (x in 0 until size) for (y in 0 until size)
            bmp.setPixel(x, y, if (bits[x, y]) Color.BLACK else Color.WHITE)
    }
}.getOrNull()
