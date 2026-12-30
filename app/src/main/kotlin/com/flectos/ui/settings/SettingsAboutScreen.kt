package com.flectos.ui.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flectos.R
import com.flectos.data.local.ThemePreference
import com.flectos.ui.update.UpdateSettingsSection
import com.flectos.util.Lingua
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
