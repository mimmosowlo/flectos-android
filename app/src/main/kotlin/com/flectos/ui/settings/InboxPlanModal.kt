package com.flectos.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.data.repository.EntitlementTier

/**
 * Dialog d'acquisto del piano Inbox: lista piani → invoice Lightning (pannello
 * condiviso [InvoicePane]) → attesa pagamento (polling) → attivo. `onActivated`
 * scatta quando l'entitlement diventa attivo: il chiamante riallinea e accende l'inbox.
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
                    is InboxPlanState.Loading -> PurchaseLoading()
                    is InboxPlanState.Plans -> PlansContent(s.tiers, onPick = { viewModel.purchase(it) }, onDismiss = onDismiss)
                    is InboxPlanState.Invoice -> InvoicePane(s.bolt11, s.amountSat, context, onDismiss)
                    is InboxPlanState.Success -> PurchaseSuccess("Inbox attivata!")
                    is InboxPlanState.Error -> PurchaseError(s.message, onRetry = { viewModel.loadPlans() }, onDismiss = onDismiss)
                }
            }
        }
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
