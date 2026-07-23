package com.flectos.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.data.repository.BlossomPricing

/**
 * Dialog d'acquisto dello storage Blossom: scelta periodo (annuale/mensile) + GB
 * (preset) con prezzo lineare → invoice (pannello condiviso) → polling → attivo.
 */
@Composable
fun BlossomPlanModal(
    onDismiss: () -> Unit,
    onActivated: () -> Unit,
    viewModel: BlossomPlanViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(state) {
        if (state is BlossomPlanState.Success) onActivated()
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(20.dp).widthIn(max = 360.dp)) {
                when (val s = state) {
                    is BlossomPlanState.Loading -> PurchaseLoading()
                    is BlossomPlanState.Choose -> ChoosePane(s.pricing, onBuy = { gb, period -> viewModel.purchase(gb, period) }, onDismiss = onDismiss)
                    is BlossomPlanState.Invoice -> InvoicePane(s.bolt11, s.amountSat, context, onDismiss)
                    is BlossomPlanState.Success -> PurchaseSuccess("Spazio attivato!")
                    is BlossomPlanState.Error -> PurchaseError(s.message, onRetry = { viewModel.load() }, onDismiss = onDismiss)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoosePane(pricing: BlossomPricing, onBuy: (Int, String) -> Unit, onDismiss: () -> Unit) {
    var period by remember { mutableStateOf("1y") }
    val presets = pricing.presets.ifEmpty { listOf(1, 2, 5, 10) }
    var gb by remember { mutableIntStateOf(presets.first()) }
    val rate = if (period == "1y") pricing.satPerGbYear else pricing.satPerGbMonth
    val price = gb * rate

    Text("Aumenta lo spazio", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(6.dp))
    Text(
        "Storage cifrato per Drive e allegati. Prezzo lineare per GB.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(14.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = period == "1y", onClick = { period = "1y" }, label = { Text("Annuale") })
        FilterChip(selected = period == "1m", onClick = { period = "1m" }, label = { Text("Mensile") })
    }
    Spacer(Modifier.height(12.dp))

    Text("Spazio", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.forEach { p ->
            FilterChip(selected = gb == p, onClick = { gb = p }, label = { Text("$p GB") })
        }
    }
    Spacer(Modifier.height(14.dp))

    Text(
        "$price sat / ${if (period == "1y") "anno" else "mese"}",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.height(12.dp))
    Button(onClick = { onBuy(gb, period) }, modifier = Modifier.fillMaxWidth()) {
        Text("Acquista $gb GB")
    }
    Spacer(Modifier.height(4.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onDismiss) { Text("Annulla") }
    }
}
