package com.flectos.ui.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flectos.R
import com.flectos.data.local.CallSettings
import com.flectos.data.local.CallsAllowFrom
import com.flectos.data.local.ThemePreference
import com.flectos.data.remote.RelayStatus
import com.flectos.data.repository.AccountsRepository
import com.flectos.data.repository.EntitlementStatus
import com.flectos.data.repository.IceServersRepository
import com.flectos.data.repository.StorageUsage
import com.flectos.domain.crypto.NpubUtils
import com.flectos.domain.settings.PrivacyPosture
import com.flectos.ui.update.UpdateSettingsSection
import com.flectos.util.ErroreUi
import com.flectos.util.Lingua
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun categoryTitleRes(category: PrivacyPosture.SettingsCategory): Int = when (category) {
    PrivacyPosture.SettingsCategory.PRIVACY -> R.string.settings_privacy
    PrivacyPosture.SettingsCategory.CALLS -> R.string.settings_calls
    PrivacyPosture.SettingsCategory.NETWORK -> R.string.settings_cat_network
    PrivacyPosture.SettingsCategory.STORAGE -> R.string.settings_section_storage
    PrivacyPosture.SettingsCategory.INFO -> R.string.settings_cat_about
}

internal fun categoryIcon(category: PrivacyPosture.SettingsCategory): ImageVector = when (category) {
    PrivacyPosture.SettingsCategory.PRIVACY -> Icons.Default.Lock
    PrivacyPosture.SettingsCategory.CALLS -> Icons.Default.Call
    PrivacyPosture.SettingsCategory.NETWORK -> Icons.Default.Hub
    PrivacyPosture.SettingsCategory.STORAGE -> Icons.Default.Storage
    PrivacyPosture.SettingsCategory.INFO -> Icons.Default.Info
}

@Composable
internal fun SettingsHubContent(
    padding: PaddingValues,
    accounts: List<AccountsRepository.Account>,
    activePubkey: String?,
    npub: String,
    myNip05: String?,
    exposures: List<PrivacyPosture.Exposure>,
    callsEnabled: Boolean,
    relaysConnected: Int,
    relaysTotal: Int,
    storageUsage: StorageUsage?,
    onSwitchAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onRequestLogout: () -> Unit,
    onOpenProfileEdit: () -> Unit,
    onOpenNip05: () -> Unit,
    onSelectCategory: (PrivacyPosture.SettingsCategory) -> Unit,
) {
    val activeShortNpub = activePubkey?.let { NpubUtils.npubShort(it) }
        ?: npub.take(18).let { if (npub.length > 18) "$it…" else it }
    val exposuresByCategory = remember(exposures) { exposures.groupBy { it.category } }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .imePadding()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
    ) {
        item(key = "hub-account") {
            SettingsSectionHeader(stringResource(R.string.settings_account), Icons.Default.ManageAccounts)
            Spacer(Modifier.height(6.dp))
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.ManageAccounts,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeShortNpub,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (!myNip05.isNullOrBlank()) {
                                    stringResource(R.string.settings_my_nip05, myNip05)
                                } else {
                                    stringResource(R.string.settings_register_nip05)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onOpenProfileEdit,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(R.string.settings_edit_profile),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenNip05,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(R.string.profile_field_nip05),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (accounts.size > 1) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        accounts.forEach { acc ->
                            val isActive = acc.pubkeyHex == activePubkey
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isActive) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                                } else {
                                    MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isActive) { onSwitchAccount(acc.pubkeyHex) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            NpubUtils.npubShort(acc.pubkeyHex),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                        )
                                        Text(
                                            acc.method.lowercase(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (isActive) {
                                        Text(
                                            stringResource(R.string.settings_active),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onAddAccount,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(R.string.settings_add_account),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Button(
                            onClick = onRequestLogout,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(R.string.settings_sign_out),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        item(key = "hub-posture") {
            PostureBanner(
                exposures = exposures,
                onSelectCategory = onSelectCategory,
            )
        }

        items(
            items = PrivacyPosture.SettingsCategory.entries,
            key = { it.name },
            contentType = { "category" },
        ) { category ->
            val catCount = exposuresByCategory[category]?.size ?: 0
            val defaultSubtitle = when (category) {
                PrivacyPosture.SettingsCategory.PRIVACY ->
                    stringResource(R.string.settings_cat_privacy_desc)
                PrivacyPosture.SettingsCategory.CALLS ->
                    stringResource(
                        if (callsEnabled) R.string.settings_cat_calls_on
                        else R.string.settings_cat_calls_off,
                    )
                PrivacyPosture.SettingsCategory.NETWORK ->
                    stringResource(R.string.settings_cat_network_desc, relaysConnected, relaysTotal)
                PrivacyPosture.SettingsCategory.STORAGE ->
                    if (storageUsage != null && storageUsage.quotaBytes > 0) {
                        stringResource(
                            R.string.settings_storage_used,
                            formatSettingsBytes(storageUsage.usedBytes),
                            formatSettingsBytes(storageUsage.quotaBytes),
                        )
                    } else {
                        stringResource(R.string.settings_cat_storage_desc)
                    }
                PrivacyPosture.SettingsCategory.INFO ->
                    stringResource(R.string.settings_cat_about_desc)
            }
            val subtitle = if (catCount > 0) {
                pluralStringResource(R.plurals.settings_posture_exposed, catCount, catCount)
            } else {
                defaultSubtitle
            }
            SettingsCategoryCard(
                title = stringResource(categoryTitleRes(category)),
                subtitle = subtitle,
                icon = categoryIcon(category),
                hasExposure = catCount > 0,
                onClick = { onSelectCategory(category) },
            )
        }
    }
}

@Composable
private fun SettingsCategoryCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    hasExposure: Boolean,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (hasExposure) PostureColors.bar() else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasExposure) PostureColors.bar() else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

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
                        val passkeyBusy by viewModel.passkeyBusy.collectAsState()
                        val passkeyStatusRes by viewModel.passkeyStatusRes.collectAsState()
                        val passkeyErrorRes by viewModel.passkeyErrorRes.collectAsState()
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

@Composable
internal fun StorageSettingsContent(
    padding: PaddingValues,
    viewModel: SettingsViewModel,
    storageUsage: StorageUsage?,
    attachmentRetentionDays: Int,
    compressPhotos: Boolean,
    uploadServer: String,
    blossomServer: String,
    onOpenDrive: () -> Unit,
    onOpenBlossomPlanModal: () -> Unit,
    onOpenStorageCleanupModal: () -> Unit,
) {
    val ownHost = remember(blossomServer) { PrivacyPosture.hostOf(blossomServer).orEmpty() }
    val uploadExposes = remember(uploadServer, ownHost) {
        PrivacyPosture.isThirdPartyUpload(uploadServer, ownHost)
    }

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
            SettingsSectionHeader(stringResource(R.string.settings_section_storage), Icons.Default.Storage)
        }
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenDrive() },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_drive_title), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.settings_drive_files),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            Column {
                val usage = storageUsage
                if (usage != null && usage.quotaBytes > 0) {
                    val pct = (usage.usedBytes.toFloat() / usage.quotaBytes).coerceIn(0f, 1f)
                    Text(
                        stringResource(
                            R.string.settings_storage_used,
                            formatSettingsBytes(usage.usedBytes),
                            formatSettingsBytes(usage.quotaBytes),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.settings_storage_plan, usage.tier),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        stringResource(R.string.settings_storage_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Button(onClick = onOpenBlossomPlanModal, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_storage_expand))
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onOpenStorageCleanupModal, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_storage_free))
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            SettingsSectionHeader(stringResource(R.string.settings_backup), Icons.Default.CloudUpload)
        }
        item {
            val lastBackup by viewModel.lastBackup.collectAsState()
            val backupBusy by viewModel.backupBusy.collectAsState()
            val backupError by viewModel.backupError.collectAsState()
            val backupRestored by viewModel.backupRestored.collectAsState()
            var confermaRipristino by remember { mutableStateOf(false) }
            val contesto = LocalContext.current
            if (confermaRipristino) {
                AlertDialog(
                    onDismissRequest = { confermaRipristino = false },
                    title = { Text(stringResource(R.string.settings_backup_restore_confirm_title)) },
                    text = { Text(stringResource(R.string.settings_backup_restore_confirm_body)) },
                    confirmButton = {
                        TextButton(onClick = { confermaRipristino = false; viewModel.doRestore() }) {
                            Text(stringResource(R.string.settings_backup_restore))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { confermaRipristino = false }) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    },
                )
            }
            val autoBackupOn by viewModel.autoBackupOn.collectAsState()
            LaunchedEffect(Unit) { viewModel.refreshLastBackup() }
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    if (lastBackup != null) {
                        val agoSec = (System.currentTimeMillis() / 1000) - lastBackup!!.createdAt
                        val timeStr = if (agoSec < 600) {
                            stringResource(
                                R.string.settings_backup_minutes_ago,
                                java.util.concurrent.TimeUnit.SECONDS.toMinutes(agoSec).toInt(),
                            )
                        } else {
                            java.text.DateFormat.getDateTimeInstance(
                                java.text.DateFormat.SHORT,
                                java.text.DateFormat.SHORT,
                                LocalConfiguration.current.locales[0],
                            ).format(java.util.Date(lastBackup!!.createdAt * 1000))
                        }
                        stringResource(
                            R.string.settings_backup_last,
                            timeStr,
                            lastBackup!!.sha256.take(8),
                        )
                    } else stringResource(R.string.settings_backup_none),
                    style = MaterialTheme.typography.bodyMedium,
                )
                backupError?.let { errore ->
                    Text(
                        stringResource(errore.messaggio, errore.dettaglio.orEmpty()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (backupRestored) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.settings_backup_restore_done),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { com.flectos.AppRestart.restart(contesto) }) {
                            Text(stringResource(R.string.settings_backup_restart_now))
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !backupBusy,
                        onClick = { viewModel.doBackup() },
                    ) {
                        Text(
                            if (backupBusy) "…"
                            else stringResource(R.string.settings_backup_now),
                        )
                    }
                    OutlinedButton(
                        enabled = !backupBusy && lastBackup != null,
                        onClick = { confermaRipristino = true },
                    ) { Text(stringResource(R.string.settings_backup_restore)) }
                }
                Text(
                    stringResource(R.string.settings_backup_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            stringResource(R.string.settings_backup_auto),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            stringResource(R.string.settings_backup_auto_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = autoBackupOn,
                        onCheckedChange = { viewModel.setAutoBackupOn(it) },
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            SettingsSectionHeader(stringResource(R.string.settings_media), Icons.Default.PermMedia)
        }
        item {
            SettingToggleRow(
                title = stringResource(R.string.settings_media_compress_title),
                description = if (compressPhotos) {
                    stringResource(R.string.settings_media_compress_on)
                } else {
                    stringResource(R.string.settings_media_compress_off)
                },
                checked = compressPhotos,
                onCheckedChange = { viewModel.setCompressPhotos(it) },
            )
        }
        item {
            var serverInput by remember(uploadServer) { mutableStateOf(uploadServer) }
            var serverError by remember { mutableStateOf<Int?>(null) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (uploadExposes) {
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(PostureColors.tint(), Color.Transparent),
                                    ),
                                )
                                .border(1.dp, PostureColors.bar().copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                .padding(10.dp)
                        } else Modifier,
                    ),
            ) {
                if (uploadExposes) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(bottom = 6.dp),
                    ) {
                        Icon(
                            Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = PostureColors.bar(),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            stringResource(R.string.settings_posture_third_party),
                            style = MaterialTheme.typography.labelSmall,
                            color = PostureColors.bar(),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                OutlinedTextField(
                    value = serverInput,
                    onValueChange = { serverInput = it; serverError = null },
                    label = { Text(stringResource(R.string.settings_media_nip96)) },
                    isError = serverError != null,
                    supportingText = serverError?.let { id -> { Text(stringResource(id)) } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val url = serverInput.trim()
                            if (!com.flectos.data.local.RelayRepository.isValidUploadServerUrl(url)) {
                                serverError = R.string.settings_media_url_invalid
                            } else {
                                viewModel.setUploadServer(url)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.common_save)) }
                    OutlinedButton(
                        onClick = { viewModel.resetUploadServer() },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.settings_reset)) }
                }
                Text(
                    stringResource(R.string.settings_media_public_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            var blossomInput by remember(blossomServer) { mutableStateOf(blossomServer) }
            var blossomError by remember { mutableStateOf<Int?>(null) }
            Column {
                OutlinedTextField(
                    value = blossomInput,
                    onValueChange = { blossomInput = it; blossomError = null },
                    label = { Text(stringResource(R.string.settings_media_blossom)) },
                    isError = blossomError != null,
                    supportingText = blossomError?.let { id -> { Text(stringResource(id)) } },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val url = blossomInput.trim()
                            if (!url.startsWith("https://")) {
                                blossomError = R.string.settings_media_url_invalid
                            } else {
                                viewModel.setBlossomServer(url)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.common_save)) }
                    OutlinedButton(
                        onClick = { viewModel.resetBlossomServer() },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.settings_reset)) }
                }
                Text(
                    stringResource(R.string.settings_media_encrypted_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            Column(Modifier.padding(top = 8.dp)) {
                Text(
                    stringResource(R.string.settings_retention_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    stringResource(R.string.settings_retention_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                @Suppress("OPT_IN_USAGE")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(90, 180, 360, 0).forEach { days ->
                        FilterChip(
                            selected = attachmentRetentionDays == days,
                            onClick = { viewModel.setAttachmentRetentionDays(days) },
                            label = {
                                Text(
                                    if (days == 0) stringResource(R.string.settings_retention_never)
                                    else stringResource(R.string.settings_retention_days, days),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AboutSettingsContent(
    padding: PaddingValues,
    viewModel: SettingsViewModel,
    scope: CoroutineScope,
    clipboard: ClipboardManager,
    themePreference: ThemePreference,
    linguaScelta: String?,
    onLanguageChange: (String?) -> Unit,
    npub: String,
    myNip05: String?,
    lastCrash: String?,
    onOpenProfileEdit: () -> Unit,
    onOpenNip05: () -> Unit,
    onOpenCrashLog: () -> Unit,
) {
    val context = LocalContext.current
    val stringResources = LocalResources.current
    var copiedFeedback by remember { mutableStateOf(false) }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(npub) {
        qrBitmap = withContext(Dispatchers.Default) {
            if (npub.isNotBlank()) generateQrBitmap(npub) else null
        }
    }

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
            SettingsSectionHeader(stringResource(R.string.settings_section_appearance), Icons.Default.Palette)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        stringResource(R.string.settings_theme),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    val largeFont = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f
                    if (largeFont) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = themePreference == ThemePreference.SYSTEM,
                                onClick = { viewModel.setTheme(ThemePreference.SYSTEM) },
                                label = { Text(stringResource(R.string.settings_theme_system)) },
                            )
                            FilterChip(
                                selected = themePreference == ThemePreference.LIGHT,
                                onClick = { viewModel.setTheme(ThemePreference.LIGHT) },
                                label = { Text(stringResource(R.string.settings_theme_light)) },
                            )
                            FilterChip(
                                selected = themePreference == ThemePreference.DARK,
                                onClick = { viewModel.setTheme(ThemePreference.DARK) },
                                label = { Text(stringResource(R.string.settings_theme_dark)) },
                            )
                        }
                    } else {
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = themePreference == ThemePreference.SYSTEM,
                                onClick = { viewModel.setTheme(ThemePreference.SYSTEM) },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                            ) { Text(stringResource(R.string.settings_theme_system), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            SegmentedButton(
                                selected = themePreference == ThemePreference.LIGHT,
                                onClick = { viewModel.setTheme(ThemePreference.LIGHT) },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                            ) { Text(stringResource(R.string.settings_theme_light), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            SegmentedButton(
                                selected = themePreference == ThemePreference.DARK,
                                onClick = { viewModel.setTheme(ThemePreference.DARK) },
                                shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                            ) { Text(stringResource(R.string.settings_theme_dark), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        stringResource(R.string.settings_language),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    val largeFont = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.5f
                    if (largeFont) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = linguaScelta == null,
                                onClick = {
                                    onLanguageChange(null)
                                    Lingua.applica(null)
                                },
                                label = { Text(stringResource(R.string.settings_language_system)) },
                            )
                            FilterChip(
                                selected = linguaScelta == Lingua.INGLESE,
                                onClick = {
                                    onLanguageChange(Lingua.INGLESE)
                                    Lingua.applica(Lingua.INGLESE)
                                },
                                label = { Text(stringResource(R.string.settings_language_en)) },
                            )
                            FilterChip(
                                selected = linguaScelta == Lingua.ITALIANO,
                                onClick = {
                                    onLanguageChange(Lingua.ITALIANO)
                                    Lingua.applica(Lingua.ITALIANO)
                                },
                                label = { Text(stringResource(R.string.settings_language_it)) },
                            )
                        }
                    } else {
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = linguaScelta == null,
                                onClick = {
                                    onLanguageChange(null)
                                    Lingua.applica(null)
                                },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                            ) { Text(stringResource(R.string.settings_language_system), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            SegmentedButton(
                                selected = linguaScelta == Lingua.INGLESE,
                                onClick = {
                                    onLanguageChange(Lingua.INGLESE)
                                    Lingua.applica(Lingua.INGLESE)
                                },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                            ) { Text(stringResource(R.string.settings_language_en), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            SegmentedButton(
                                selected = linguaScelta == Lingua.ITALIANO,
                                onClick = {
                                    onLanguageChange(Lingua.ITALIANO)
                                    Lingua.applica(Lingua.ITALIANO)
                                },
                                shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                            ) { Text(stringResource(R.string.settings_language_it), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.settings_language_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            SettingsSectionHeader(stringResource(R.string.settings_identity), Icons.Default.Person)
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (qrBitmap != null) {
                        Text(
                            stringResource(R.string.settings_qr_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Box(
                            modifier = Modifier
                                .size(200.dp)
                                .background(Color.White, RoundedCornerShape(12.dp))
                                .border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant,
                                    RoundedCornerShape(12.dp),
                                )
                                .combinedClickable(
                                    onClick = {},
                                    onLongClick = {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            putExtra(Intent.EXTRA_TEXT, npub)
                                            type = "text/plain"
                                        }
                                        context.startActivity(
                                            Intent.createChooser(
                                                shareIntent,
                                                stringResources.getString(R.string.settings_share_npub),
                                            ),
                                        )
                                    },
                                )
                                .padding(8.dp),
                        ) {
                            Image(
                                bitmap = qrBitmap!!.asImageBitmap(),
                                contentDescription = stringResource(R.string.settings_qr_content_description),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            stringResource(R.string.settings_public_key),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            npub,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                clipboard.setPrimaryClip(ClipData.newPlainText("npub", npub))
                                copiedFeedback = true
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                if (copiedFeedback) stringResource(R.string.settings_copied)
                                else stringResource(R.string.settings_copy_npub),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    putExtra(Intent.EXTRA_TEXT, npub)
                                    type = "text/plain"
                                }
                                context.startActivity(
                                    Intent.createChooser(
                                        shareIntent,
                                        stringResources.getString(R.string.settings_share_npub),
                                    ),
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.settings_share_npub))
                        }
                        Spacer(Modifier.height(6.dp))
                        Button(
                            onClick = {
                                val inviteUrl = "https://flectos.com/c/$npub"
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    putExtra(Intent.EXTRA_TEXT, inviteUrl)
                                    type = "text/plain"
                                }
                                context.startActivity(
                                    Intent.createChooser(
                                        shareIntent,
                                        stringResources.getString(R.string.settings_share_invite_link),
                                    ),
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.settings_share_invite_link))
                        }
                        LaunchedEffect(copiedFeedback) {
                            if (copiedFeedback) {
                                delay(2000)
                                copiedFeedback = false
                            }
                        }
                    }
                }
            }
        }
        item {
            OutlinedButton(
                onClick = onOpenProfileEdit,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.settings_edit_profile))
            }
        }
        item {
            val hasNip05 = !myNip05.isNullOrBlank()
            OutlinedButton(
                onClick = onOpenNip05,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (hasNip05) stringResource(R.string.settings_my_nip05, myNip05.orEmpty())
                    else stringResource(R.string.settings_register_nip05),
                )
            }
        }

        item { UpdateSettingsSection() }

        if (lastCrash != null) {
            item {
                Spacer(Modifier.height(4.dp))
                SettingsSectionHeader(stringResource(R.string.settings_diagnostics), Icons.Default.Info)
                TextButton(
                    onClick = onOpenCrashLog,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(R.string.settings_show_last_crash),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        item { NoteLegaliSezione() }
    }
}

@Composable
internal fun DatiAccountSezione(
    stato: SettingsViewModel.DatiAccount,
    viewModel: SettingsViewModel,
    onChiediEliminazione: () -> Unit,
) {
    val daSalvare = stato as? SettingsViewModel.DatiAccount.DaSalvare
    val salva = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri != null) viewModel.salvaDatiAccount(uri)
    }

    Spacer(Modifier.height(8.dp))
    SettingsSectionHeader(stringResource(R.string.settings_data_title), Icons.Default.CloudUpload)
    Text(
        stringResource(R.string.settings_data_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(12.dp))

    val occupato = stato is SettingsViewModel.DatiAccount.InCorso
    OutlinedButton(
        onClick = { viewModel.esportaDatiAccount() },
        enabled = !occupato,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.settings_data_export)) }
    Text(
        stringResource(R.string.settings_data_export_hint),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Spacer(Modifier.height(12.dp))
    OutlinedButton(
        onClick = onChiediEliminazione,
        enabled = !occupato,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.settings_data_delete)) }
    Text(
        stringResource(R.string.settings_data_delete_hint),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    if (occupato) {
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.settings_data_working), style = MaterialTheme.typography.bodySmall)
    }

    if (daSalvare != null) {
        Spacer(Modifier.height(12.dp))
        Text(stringResource(daSalvare.messaggio), style = MaterialTheme.typography.bodyMedium)
        daSalvare.riepilogo?.forEach { (voce, quante) ->
            Text(
                "$voce: $quante",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { salva.launch(daSalvare.nomeFile) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.settings_data_save_file)) }
    }

    if (stato is SettingsViewModel.DatiAccount.Errore) {
        Spacer(Modifier.height(12.dp))
        Text(
            stato.motivo,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        TextButton(onClick = { viewModel.chiudiDatiAccount() }) {
            Text(stringResource(R.string.common_close))
        }
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
internal fun NoteLegaliSezione() {
    val context = LocalContext.current
    var senzaBrowser by remember { mutableStateOf(false) }

    fun apri(percorso: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://flectos.com/#/$percorso"))
        try {
            context.startActivity(intent)
            senzaBrowser = false
        } catch (e: ActivityNotFoundException) {
            android.util.Log.w("Settings", "No browser for $percorso", e)
            senzaBrowser = true
        }
    }

    Spacer(Modifier.height(8.dp))
    SettingsSectionHeader(stringResource(R.string.settings_legal), Icons.Default.Lock)
    Text(
        stringResource(R.string.settings_legal_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = { apri("privacy") }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.settings_legal_privacy), modifier = Modifier.weight(1f))
    }
    TextButton(onClick = { apri("terms") }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.settings_legal_terms), modifier = Modifier.weight(1f))
    }
    TextButton(onClick = { apri("security") }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.settings_legal_security), modifier = Modifier.weight(1f))
    }
    if (senzaBrowser) {
        Text(
            stringResource(R.string.settings_legal_no_browser),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
internal fun SettingsSectionHeader(title: String, icon: ImageVector) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp).semantics { heading() },
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}
