package com.flectos.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.data.local.CallSettings
import com.flectos.data.local.CallsAllowFrom
import com.flectos.data.repository.IceServersRepository

@Composable
internal fun CallsSettingsContent(
    padding: PaddingValues,
    viewModel: SettingsViewModel,
    callSettings: CallSettings,
    relayDisponibile: Boolean?,
    relaySource: IceServersRepository.Source?,
    relayReason: IceServersRepository.Reason?,
    onOpenCallsPlanModal: () -> Unit,
) {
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
            SettingsSectionHeader(stringResource(R.string.settings_calls_reachability), Icons.Default.Call)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SettingToggleRow(
                        title = stringResource(R.string.settings_calls_enabled),
                        description = if (callSettings.callsEnabled) {
                            stringResource(R.string.settings_calls_enabled_on)
                        } else {
                            stringResource(R.string.settings_calls_enabled_off)
                        },
                        checked = callSettings.callsEnabled,
                        onCheckedChange = { viewModel.setCallsEnabled(it) },
                    )
                    SettingToggleRow(
                        title = stringResource(R.string.settings_video_calls),
                        description = if (callSettings.videoCallsEnabled) {
                            stringResource(R.string.settings_video_calls_on)
                        } else {
                            stringResource(R.string.settings_video_calls_off)
                        },
                        checked = callSettings.videoCallsEnabled,
                        onCheckedChange = { viewModel.setVideoCallsEnabled(it) },
                        enabled = callSettings.callsEnabled,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingToggleRow(
                        title = stringResource(R.string.settings_calls_contacts_only),
                        description = if (callSettings.allowFrom == CallsAllowFrom.CONTACTS) {
                            stringResource(R.string.settings_calls_contacts_only_on)
                        } else {
                            stringResource(R.string.settings_calls_contacts_only_off)
                        },
                        checked = callSettings.allowFrom == CallsAllowFrom.CONTACTS,
                        onCheckedChange = {
                            viewModel.setCallsAllowFrom(
                                if (it) CallsAllowFrom.CONTACTS else CallsAllowFrom.EVERYONE,
                            )
                        },
                        enabled = callSettings.callsEnabled,
                        exposes = callSettings.callsEnabled && callSettings.allowFrom == CallsAllowFrom.EVERYONE,
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            SettingsSectionHeader(stringResource(R.string.settings_calls_network_address), Icons.Default.Lock)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SettingGroupCaption(stringResource(R.string.settings_calls_caption))
                    val senzaRelay = relayDisponibile == false
                    SettingToggleRow(
                        title = stringResource(R.string.settings_calls_hide_strangers),
                        description = when {
                            senzaRelay -> stringResource(R.string.settings_calls_no_relay)
                            callSettings.relayStrangers || callSettings.forceRelay ->
                                stringResource(R.string.settings_calls_relay_contacts)
                            else -> stringResource(R.string.settings_calls_all_direct)
                        },
                        checked = !senzaRelay && (callSettings.relayStrangers || callSettings.forceRelay),
                        onCheckedChange = { viewModel.setCallsRelayStrangers(it) },
                        enabled = callSettings.callsEnabled && !callSettings.forceRelay && !senzaRelay,
                        exposes = callSettings.callsEnabled &&
                            (senzaRelay || (!callSettings.forceRelay && !callSettings.relayStrangers)),
                    )
                    SettingToggleRow(
                        title = stringResource(R.string.settings_calls_hide_always),
                        description = if (callSettings.forceRelay) {
                            stringResource(R.string.settings_calls_force_relay)
                        } else {
                            stringResource(R.string.settings_calls_force_relay_off)
                        },
                        checked = callSettings.forceRelay,
                        onCheckedChange = { viewModel.setCallsForceRelay(it) },
                        enabled = callSettings.callsEnabled && !senzaRelay,
                    )
                    if (senzaRelay && relayReason == IceServersRepository.Reason.NOT_ENTITLED) {
                        Text(
                            stringResource(R.string.settings_calls_upgrade_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = onOpenCallsPlanModal,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.settings_calls_see_plans))
                        }
                    } else if (senzaRelay) {
                        Text(
                            stringResource(
                                if (relayReason == IceServersRepository.Reason.OFFLINE ||
                                    relayReason == IceServersRepository.Reason.UPSTREAM_ERROR
                                ) R.string.settings_calls_reason_offline
                                else R.string.settings_calls_turn_required,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = PostureColors.bar(),
                        )
                    } else if (relaySource == IceServersRepository.Source.FLECTOS) {
                        Text(
                            stringResource(R.string.settings_calls_relay_flectos),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        OutlinedButton(
                            onClick = onOpenCallsPlanModal,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.settings_calls_renew_plan))
                        }
                    } else if (relaySource == IceServersRepository.Source.OVERRIDE) {
                        Text(
                            stringResource(R.string.settings_calls_relay_override),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    var showTurnForm by remember { mutableStateOf(false) }
                    var turnUrlInput by remember(callSettings.turnUrl) { mutableStateOf(callSettings.turnUrl) }
                    var turnUserInput by remember(callSettings.turnUsername) { mutableStateOf(callSettings.turnUsername) }
                    val turnCredState = rememberTextFieldState(callSettings.turnCredential)
                    LaunchedEffect(callSettings.turnCredential) {
                        if (turnCredState.text.toString() != callSettings.turnCredential) {
                            turnCredState.setTextAndPlaceCursorAtEnd(callSettings.turnCredential)
                        }
                    }
                    var turnError by remember { mutableStateOf(false) }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showTurnForm = !showTurnForm }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.settings_calls_turn_title),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                callSettings.turnUrl.ifBlank { stringResource(R.string.settings_calls_turn_none) },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = if (showTurnForm) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (showTurnForm) {
                        OutlinedTextField(
                            value = turnUrlInput,
                            onValueChange = { turnUrlInput = it; turnError = false },
                            label = { Text(stringResource(R.string.settings_calls_turn_url_label)) },
                            placeholder = { Text("turns:turn.example.com:5349") },
                            singleLine = true,
                            isError = turnError,
                            supportingText = if (turnError) {
                                { Text(stringResource(R.string.settings_calls_turn_invalid)) }
                            } else null,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = turnUserInput,
                            onValueChange = { turnUserInput = it },
                            label = { Text(stringResource(R.string.settings_calls_turn_user_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedSecureTextField(
                            state = turnCredState,
                            label = { Text(stringResource(R.string.settings_calls_turn_pass_label)) },
                            textObfuscationMode = TextObfuscationMode.Hidden,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            stringResource(R.string.settings_calls_turn_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (callSettings.turnUrl.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        turnUrlInput = ""
                                        turnUserInput = ""
                                        turnCredState.clearText()
                                        turnError = false
                                        viewModel.saveCustomTurn("", "", "")
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(R.string.common_remove))
                                }
                            }
                            Button(
                                onClick = {
                                    val clean = turnUrlInput.trim()
                                    if (clean.isNotEmpty() && !IceServersRepository.isRelayUrl(clean)) {
                                        turnError = true
                                    } else {
                                        turnError = false
                                        viewModel.saveCustomTurn(clean, turnUserInput, turnCredState.text.toString())
                                        showTurnForm = false
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.common_save))
                            }
                        }
                    }
                }
            }
        }
    }
}
