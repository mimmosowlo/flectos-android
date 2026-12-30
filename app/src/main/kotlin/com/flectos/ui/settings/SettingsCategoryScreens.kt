package com.flectos.ui.settings

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flectos.R
import com.flectos.data.repository.AccountsRepository
import com.flectos.data.repository.StorageUsage
import com.flectos.domain.crypto.NpubUtils
import com.flectos.domain.settings.PrivacyPosture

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
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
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
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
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
