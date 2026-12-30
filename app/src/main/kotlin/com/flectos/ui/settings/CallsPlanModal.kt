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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.R
import com.flectos.data.repository.EntitlementTier

/**
 * Dialog for purchasing or renewing the Flectos Calls TURN relay plan
 * (`calls` service): duration tier list, Lightning invoice QR/copy/wallet
 * pane, and polling until activated.
 */
@Composable
fun CallsPlanModal(
    onDismiss: () -> Unit,
    onActivated: () -> Unit,
    viewModel: CallsPlanViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(state) {
        if (state is CallsPlanState.Success) onActivated()
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp).widthIn(max = 360.dp)) {
                when (val s = state) {
                    is CallsPlanState.Loading -> PurchaseLoading()
                    is CallsPlanState.Plans -> CallsPlansContent(
                        tiers = s.tiers,
                        onPick = { viewModel.purchase(it) },
                        onDismiss = onDismiss,
                    )
                    is CallsPlanState.Invoice -> InvoicePane(s.bolt11, s.amountSat, context, onDismiss)
                    is CallsPlanState.Success -> PurchaseSuccess(R.string.settings_calls_plan_activated)
                    is CallsPlanState.Error ->
                        PurchaseError(s.messageRes, onRetry = { viewModel.loadPlans() }, onDismiss = onDismiss)
                }
            }
        }
    }
}

@Composable
private fun CallsPlansContent(
    tiers: List<EntitlementTier>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Text(
        stringResource(R.string.settings_calls_plan_title),
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        stringResource(R.string.settings_calls_plan_pitch),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(14.dp))
    tiers.sortedBy { it.priceSat }.forEach { tier ->
        val perDay = callsPerDaySat(tier)
        Card(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onPick(tier.id) },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(callsPeriodLabel(tier), fontWeight = FontWeight.SemiBold)
                    if (perDay != null) {
                        Text(
                            stringResource(R.string.settings_calls_per_day, perDay),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.sat_amount, tier.priceSat),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        stringResource(R.string.settings_calls_no_plan_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
    }
}

@Composable
private fun callsPeriodLabel(tier: EntitlementTier): String = when (tier.id) {
    "1d" -> stringResource(R.string.settings_calls_period_1d)
    "1w" -> stringResource(R.string.settings_calls_period_1w)
    "1m" -> stringResource(R.string.settings_calls_period_1m)
    "1y" -> stringResource(R.string.settings_calls_period_1y)
    else -> tier.durationSec?.let { stringResource(R.string.settings_inbox_days_count, (it / 86400).toInt()) } ?: tier.id
}
