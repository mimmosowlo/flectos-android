package com.flectos.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.data.repository.StorageUsage
import com.flectos.domain.settings.PrivacyPosture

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
            val lastBackup by viewModel.lastBackup.collectAsStateWithLifecycle()
            val backupBusy by viewModel.backupBusy.collectAsStateWithLifecycle()
            val backupError by viewModel.backupError.collectAsStateWithLifecycle()
            val backupRestored by viewModel.backupRestored.collectAsStateWithLifecycle()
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
            val autoBackupOn by viewModel.autoBackupOn.collectAsStateWithLifecycle()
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
