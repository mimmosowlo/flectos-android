package com.flectos.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.BuildConfig
import com.flectos.R
import com.flectos.domain.update.UpdateState

private fun formatUpdateMb(bytes: Long): String =
    "%.1f MB".format(bytes / (1024.0 * 1024.0))

/**
 * Banner non invasivo in cima alla Home (solo varianti `directPlay` / `directFoss`).
 * Avvia il controllo automatico con throttle 12h all'apertura e mostra stato/download/installazione.
 */
@Composable
fun UpdateBanner(
    viewModel: UpdateViewModel = hiltViewModel(),
) {
    if (!viewModel.isSupported) return

    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.maybeAutoCheck()
    }

    val visible = when (val s = state) {
        is UpdateState.Available -> !s.dismissed
        is UpdateState.Downloading,
        is UpdateState.Verifying,
        is UpdateState.ReadyToInstall,
        is UpdateState.PermissionRequired -> true
        else -> false
    }
    if (!visible) return

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (val s = state) {
                is UpdateState.Available -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Default.SystemUpdate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = stringResource(
                                    if (s.update.required) R.string.update_banner_required_title
                                    else R.string.update_banner_title,
                                    "v${s.update.versionName}",
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            s.update.notes?.let { notes ->
                                Text(
                                    text = notes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (!s.update.required) {
                            IconButton(
                                onClick = { viewModel.dismissBanner() },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = stringResource(R.string.common_close),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                    Button(
                        onClick = { viewModel.download() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.update_action_download, formatUpdateMb(s.update.sizeBytes)))
                    }
                }

                is UpdateState.Downloading -> {
                    Text(
                        text = stringResource(
                            R.string.update_downloading_pct,
                            "v${s.update.versionName}",
                            (s.progress * 100).toInt(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    LinearProgressIndicator(
                        progress = { s.progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                is UpdateState.Verifying -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.update_verifying),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }

                is UpdateState.ReadyToInstall -> {
                    Text(
                        text = stringResource(R.string.update_ready_title, "v${s.update.versionName}"),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Button(
                        onClick = { viewModel.install(context) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.update_action_install))
                    }
                }

                is UpdateState.PermissionRequired -> {
                    Text(
                        text = stringResource(R.string.update_permission_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.openPermissionSettings(context) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.update_action_open_permission))
                        }
                        Button(
                            onClick = { viewModel.install(context) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.update_action_install))
                        }
                    }
                }

                else -> Unit
            }
        }
    }
}

/**
 * Sezione Impostazioni "Aggiornamenti (Beta)": resa SOLO nelle varianti direct
 * (`directPlay` / `directFoss`). Completamente assente su `play` e `foss`.
 */
@Composable
fun UpdateSettingsSection(
    viewModel: UpdateViewModel = hiltViewModel(),
) {
    if (!viewModel.isSupported) return

    val state by viewModel.state.collectAsStateWithLifecycle()
    val autoCheck by viewModel.autoCheckEnabled.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Spacer(Modifier.height(8.dp))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
    ) {
        Icon(
            Icons.Default.SystemUpdate,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            stringResource(R.string.update_section_title).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            color = MaterialTheme.colorScheme.primary,
        )
    }

    Text(
        text = stringResource(
            R.string.update_current_version,
            "v${BuildConfig.VERSION_NAME}",
            viewModel.variantLabel,
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                stringResource(R.string.update_auto_check_title),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                stringResource(R.string.update_auto_check_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = autoCheck,
            onCheckedChange = { viewModel.setAutoCheck(it) },
        )
    }

    Spacer(Modifier.height(10.dp))

    when (val s = state) {
        is UpdateState.Checking -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                    stringResource(R.string.update_checking),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        is UpdateState.UpToDate -> {
            Text(
                stringResource(R.string.update_up_to_date),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { viewModel.checkNow() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.update_action_check_now))
            }
        }

        is UpdateState.Available -> {
            Text(
                stringResource(R.string.update_banner_title, "v${s.update.versionName}"),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            s.update.notes?.let { notes ->
                Spacer(Modifier.height(4.dp))
                Text(
                    notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { viewModel.download() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.update_action_download, formatUpdateMb(s.update.sizeBytes)))
            }
        }

        is UpdateState.Downloading -> {
            Text(
                stringResource(
                    R.string.update_downloading_pct,
                    "v${s.update.versionName}",
                    (s.progress * 100).toInt(),
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { s.progress },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        is UpdateState.Verifying -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.update_verifying), style = MaterialTheme.typography.bodySmall)
            }
        }

        is UpdateState.ReadyToInstall -> {
            Button(
                onClick = { viewModel.install(context) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.update_action_install))
            }
        }

        is UpdateState.PermissionRequired -> {
            Text(
                stringResource(R.string.update_permission_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { viewModel.openPermissionSettings(context) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.update_action_open_permission))
                }
                Button(
                    onClick = { viewModel.install(context) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.update_action_install))
                }
            }
        }

        is UpdateState.Error -> {
            Text(
                text = buildString {
                    append(stringResource(s.messageRes))
                    if (!s.detail.isNullOrBlank()) append(" (${s.detail})")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { viewModel.checkNow() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.update_action_check_now))
            }
        }

        UpdateState.Idle -> {
            OutlinedButton(
                onClick = { viewModel.checkNow() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.update_action_check_now))
            }
        }
    }
    Spacer(Modifier.height(12.dp))
}
