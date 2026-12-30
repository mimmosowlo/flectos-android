package com.flectos.ui.settings

import android.content.Context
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.util.ErroreUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun PrivacySettingsContent(
    padding: PaddingValues,
    viewModel: SettingsViewModel,
    scope: CoroutineScope,
    showExternalAvatars: Boolean,
    relayDiscovery: Boolean,
    syncContacts: Boolean,
    syncNicknames: Boolean,
    syncBlocks: Boolean,
    showConversationPreview: Boolean,
    blockScreenshots: Boolean,
    biometricEnabled: Boolean,
    blockedUsers: List<SettingsViewModel.BlockedUserItem>,
    datiAccount: SettingsViewModel.DatiAccount,
    onRequestDeleteAccount: () -> Unit,
) {
    val context = LocalContext.current
    val stringResources = LocalResources.current
    var biometricOpError by remember { mutableStateOf<ErroreUi?>(null) }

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
            SettingsSectionHeader(stringResource(R.string.settings_privacy_others), Icons.Default.Lock)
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
                        title = stringResource(R.string.settings_privacy_avatars),
                        description = if (showExternalAvatars) {
                            stringResource(R.string.settings_privacy_avatars_on)
                        } else {
                            stringResource(R.string.settings_privacy_avatars_off)
                        },
                        checked = showExternalAvatars,
                        onCheckedChange = { viewModel.setShowExternalAvatars(it) },
                        exposes = showExternalAvatars,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingToggleRow(
                        title = stringResource(R.string.settings_privacy_discovery),
                        description = if (relayDiscovery) {
                            stringResource(R.string.settings_privacy_discovery_on)
                        } else {
                            stringResource(R.string.settings_privacy_discovery_off)
                        },
                        checked = relayDiscovery,
                        onCheckedChange = { viewModel.setRelayDiscovery(it) },
                        exposes = relayDiscovery,
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            SettingsSectionHeader(stringResource(R.string.settings_privacy_relays), Icons.Default.Hub)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SettingGroupCaption(stringResource(R.string.settings_privacy_relays_caption))
                    SettingToggleRow(
                        title = stringResource(R.string.settings_sync_contacts),
                        description = stringResource(R.string.settings_sync_contacts_hint),
                        checked = syncContacts,
                        onCheckedChange = { viewModel.setSyncContacts(it) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingToggleRow(
                        title = stringResource(R.string.settings_sync_nicknames),
                        description = stringResource(R.string.settings_sync_nicknames_hint),
                        checked = syncNicknames,
                        onCheckedChange = { viewModel.setSyncNicknames(it) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingToggleRow(
                        title = stringResource(R.string.settings_sync_blocks),
                        description = stringResource(R.string.settings_sync_blocks_hint),
                        checked = syncBlocks,
                        onCheckedChange = { viewModel.setSyncBlocks(it) },
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            SettingsSectionHeader(stringResource(R.string.settings_privacy_device), Icons.Default.Lock)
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
                        title = stringResource(R.string.settings_privacy_preview),
                        description = if (showConversationPreview) {
                            stringResource(R.string.settings_privacy_preview_on)
                        } else {
                            stringResource(R.string.settings_privacy_preview_off)
                        },
                        checked = showConversationPreview,
                        onCheckedChange = { viewModel.setShowConversationPreview(it) },
                        exposes = showConversationPreview,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingToggleRow(
                        title = stringResource(R.string.settings_privacy_block_screenshots),
                        description = if (blockScreenshots) {
                            stringResource(R.string.settings_privacy_block_screenshots_on)
                        } else {
                            stringResource(R.string.settings_privacy_block_screenshots_off)
                        },
                        checked = blockScreenshots,
                        onCheckedChange = { viewModel.setBlockScreenshots(it) },
                        exposes = !blockScreenshots,
                    )
                    if (viewModel.isBiometricAvailable) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    stringResource(R.string.settings_biometric_lock),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    stringResource(R.string.settings_biometric_lock_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = biometricEnabled,
                                onCheckedChange = { wantEnabled ->
                                    biometricOpError = null
                                    scope.launch {
                                        if (wantEnabled) {
                                            val cipher = runCatching {
                                                viewModel.prepareBiometricEnable()
                                            }.getOrElse { e ->
                                                biometricOpError = ErroreUi(R.string.settings_biometric_error, e.message)
                                                return@launch
                                            }
                                            showSettingsBiometricPrompt(
                                                context = context,
                                                cipher = cipher,
                                                title = stringResources.getString(R.string.settings_biometric_enable),
                                                onSuccess = { viewModel.completeBiometricEnable(it) },
                                                onError = { biometricOpError = it },
                                            )
                                        } else {
                                            val cipher = runCatching {
                                                viewModel.prepareDisableBiometric()
                                            }.getOrElse { e ->
                                                biometricOpError = ErroreUi(R.string.settings_biometric_error, e.message)
                                                return@launch
                                            }
                                            if (cipher == null) {
                                                viewModel.forceDisableBiometric()
                                                return@launch
                                            }
                                            showSettingsBiometricPrompt(
                                                context = context,
                                                cipher = cipher,
                                                title = stringResources.getString(R.string.settings_biometric_disable),
                                                onSuccess = { viewModel.completeDisableBiometric(it) },
                                                onError = { biometricOpError = it },
                                            )
                                        }
                                    }
                                },
                            )
                        }
                        biometricOpError?.let { errore ->
                            Text(
                                stringResource(errore.messaggio, errore.dettaglio.orEmpty()),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    if (viewModel.canEnrollPasskey) {
                        val passkeyBusy by viewModel.passkeyBusy.collectAsStateWithLifecycle()
                        val passkeyStatusRes by viewModel.passkeyStatusRes.collectAsStateWithLifecycle()
                        val passkeyErrorRes by viewModel.passkeyErrorRes.collectAsStateWithLifecycle()
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    stringResource(R.string.settings_passkey_title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    stringResource(R.string.settings_passkey_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(
                                enabled = !passkeyBusy,
                                onClick = {
                                    var c: Context = context
                                    while (c is android.content.ContextWrapper && c !is android.app.Activity) {
                                        c = c.baseContext
                                    }
                                    (c as? android.app.Activity)?.let { viewModel.enrollPasskey(it) }
                                },
                            ) {
                                Text(
                                    stringResource(
                                        if (passkeyBusy) R.string.settings_passkey_saving
                                        else R.string.settings_passkey_save,
                                    ),
                                )
                            }
                        }
                        passkeyStatusRes?.let { res ->
                            Text(
                                stringResource(res),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        passkeyErrorRes?.let { res ->
                            Text(
                                stringResource(res),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }

        item { DatiAccountSezione(datiAccount, viewModel, onRequestDeleteAccount) }

        if (blockedUsers.isNotEmpty()) {
            item {
                Spacer(Modifier.height(4.dp))
                SettingsSectionHeader(stringResource(R.string.settings_blocked_users), Icons.Default.Block)
            }
            items(blockedUsers, key = { it.pubkey }, contentType = { "blocked_user" }) { blocked ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            blocked.displayName,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (blocked.displayName != blocked.shortNpub) {
                            Text(
                                blocked.shortNpub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    TextButton(onClick = { viewModel.unblock(blocked.pubkey) }) {
                        Text(stringResource(R.string.settings_unblock))
                    }
                }
            }
        }
    }
}
