package com.flectos.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.data.remote.RelayStatus
import com.flectos.data.repository.EntitlementStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun NetworkSettingsContent(
    padding: PaddingValues,
    viewModel: SettingsViewModel,
    scope: CoroutineScope,
    clipboard: ClipboardManager,
    relays: List<String>,
    relayStatuses: Map<String, RelayStatus>,
    inboxEnabled: Boolean,
    inboxUrl: String?,
    inboxStatus: EntitlementStatus?,
    inboxCheckFailed: Boolean,
    inboxRetentionDays: Int?,
    onOpenResetRelaysConfirm: () -> Unit,
    onOpenRelayLog: () -> Unit,
    onOpenInboxPlanModal: () -> Unit,
) {
    var newRelayInput by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf<Int?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .imePadding()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        item {
            SettingsSectionHeader(stringResource(R.string.conv_relay), Icons.Default.Hub)
        }
        items(relays, key = { it }, contentType = { "relay" }) { url ->
            val status = relayStatuses[url]
            val dotColor = when (status) {
                RelayStatus.CONNECTED -> Color(0xFF22C55E)
                RelayStatus.CONNECTING -> Color(0xFFFACC15)
                RelayStatus.ERROR -> Color(0xFFEF4444)
                null -> MaterialTheme.colorScheme.outline
            }
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        url,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(
                        onClick = { viewModel.removeRelay(url) },
                        enabled = relays.size > 1,
                    ) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = stringResource(R.string.settings_remove_relay),
                            tint = if (relays.size > 1) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                        )
                    }
                }
            }
        }
        item(key = "discovery-relays") {
            Text(
                stringResource(R.string.settings_relays_discovery_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
        if (inboxEnabled) inboxUrl?.let { iurl ->
            item(key = "inbox-relay") {
                val status = relayStatuses[iurl]
                val dotColor = when (status) {
                    RelayStatus.CONNECTED -> Color(0xFF22C55E)
                    RelayStatus.CONNECTING -> Color(0xFFFACC15)
                    RelayStatus.ERROR -> Color(0xFFEF4444)
                    null -> MaterialTheme.colorScheme.outline
                }
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.settings_inbox_name) +
                                    (inboxRetentionDays?.let {
                                        " " + stringResource(R.string.settings_inbox_days, it)
                                    } ?: ""),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                iurl.removePrefix("wss://"),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = stringResource(R.string.settings_relay_managed),
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        item {
            Column {
                OutlinedTextField(
                    value = newRelayInput,
                    onValueChange = { newRelayInput = it; inputError = null },
                    label = { Text(stringResource(R.string.settings_add_relay_hint)) },
                    isError = inputError != null,
                    supportingText = inputError?.let { id -> { Text(stringResource(id)) } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val url = newRelayInput.trim()
                            when {
                                !com.flectos.data.local.RelayRepository.isValidRelayUrl(url) ->
                                    inputError = R.string.settings_relay_url_invalid
                                relays.contains(url) ->
                                    inputError = R.string.settings_relay_duplicate
                                else -> {
                                    viewModel.addRelay(url)
                                    newRelayInput = ""
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.contacts_add)) }
                    OutlinedButton(
                        onClick = onOpenResetRelaysConfirm,
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.settings_reset)) }
                }
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = onOpenRelayLog,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.settings_relay_diagnostics)) }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            SettingsSectionHeader(stringResource(R.string.settings_notifications), Icons.Default.Notifications)
        }
        item { NotificationSettingsCard() }

        item {
            Spacer(Modifier.height(4.dp))
            SettingsSectionHeader(stringResource(R.string.settings_inbox), Icons.Default.Inbox)
        }
        item {
            var inboxCopied by remember { mutableStateOf(false) }
            val entitled = inboxStatus?.active == true
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_inbox_name), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.settings_inbox_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val giorni = inboxRetentionDays
                        val planLine = when {
                            entitled && giorni != null ->
                                stringResource(R.string.settings_inbox_plan_active_days, giorni)
                            entitled -> stringResource(R.string.settings_inbox_plan_active)
                            inboxCheckFailed -> stringResource(R.string.settings_inbox_plan_unknown)
                            else -> stringResource(R.string.settings_inbox_plan_none)
                        }
                        Text(
                            planLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                entitled -> MaterialTheme.colorScheme.primary
                                inboxCheckFailed -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.clickable(enabled = inboxCheckFailed) {
                                viewModel.refreshInboxPlan()
                            },
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = inboxEnabled,
                        onCheckedChange = { want ->
                            when {
                                want && !entitled && inboxCheckFailed -> viewModel.refreshInboxPlan()
                                want && !entitled -> onOpenInboxPlanModal()
                                else -> viewModel.setInboxEnabled(want)
                            }
                        },
                    )
                }
                if (!entitled) {
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onOpenInboxPlanModal,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.settings_inbox_activate_plan)) }
                }
                if (inboxEnabled) inboxUrl?.let { url ->
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            clipboard.setPrimaryClip(ClipData.newPlainText("inbox", url))
                            inboxCopied = true
                            scope.launch { delay(2000); inboxCopied = false }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (inboxCopied) stringResource(R.string.settings_url_copied)
                            else stringResource(R.string.settings_copy_url),
                        )
                    }
                }
            }
        }
    }
}
