package com.flectos.ui.settings

import com.flectos.util.copiaSegretoNegliAppunti
import android.content.ClipDescription
import android.os.Build
import android.os.PersistableBundle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Storage
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.R
import com.flectos.util.ErroreUi
import com.flectos.data.local.CallsAllowFrom
import com.flectos.data.local.ThemePreference
import com.flectos.data.remote.RelayStatus
import com.flectos.domain.crypto.NpubUtils
import com.flectos.util.Lingua
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.flectos.domain.settings.PrivacyPosture
import com.flectos.ui.update.UpdateSettingsSection

private fun showSettingsBiometricPrompt(
    context: Context,
    cipher: Cipher,
    title: String,
    onSuccess: (Cipher) -> Unit,
    // Un DESCRITTORE e non una frase: il dettaglio del sistema resta cosi' com'e',
    // la cornice si traduce. Vedi `ErroreUi`.
    onError: (ErroreUi) -> Unit,
) {
    var ctx = context
    while (ctx is ContextWrapper && ctx !is FragmentActivity) ctx = ctx.baseContext
    val activity = ctx as? FragmentActivity ?: run {
        onError(ErroreUi(R.string.lock_bad_context))
        return
    }
    val executor = ContextCompat.getMainExecutor(context)
    val prompt = BiometricPrompt(
        activity, executor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val c = result.cryptoObject?.cipher ?: run {
                    onError(ErroreUi(R.string.settings_biometric_cipher_missing))
                    return
                }
                onSuccess(c)
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                ) {
                    onError(ErroreUi(R.string.settings_biometric_error, errString.toString()))
                }
            }
        }
    )
    val promptInfo = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle(context.getString(R.string.settings_biometric_subtitle))
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        .setNegativeButtonText(context.getString(R.string.common_cancel))
        .build()
    prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
}

// Helper: genera Bitmap QR da stringa — sfondo bianco, moduli neri
private fun generateQrBitmap(content: String, size: Int = 512): Bitmap? {
    return try {
        val hints = mapOf(EncodeHintType.MARGIN to 2)
        val writer = QRCodeWriter()
        val matrix = writer.encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            }
        }
        bmp
    } catch (e: Exception) {
        null
    }
}

// Formatta byte in una taglia leggibile (KB/MB/GB) per la sezione Spazio.
private fun fmtBytes(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024L * 1024 -> "${n / 1024} KB"
    n < 1024L * 1024 * 1024 -> "%.1f MB".format(n / (1024.0 * 1024))
    else -> "%.2f GB".format(n / (1024.0 * 1024 * 1024))
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SettingsScreen(
    onLogout: () -> Unit,
    onOpenNip05: () -> Unit = {},
    onAddAccount: () -> Unit = {},
    onOpenProfileEdit: () -> Unit = {},
    onOpenDrive: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val accounts by viewModel.accounts.collectAsState()
    val datiAccount by viewModel.datiAccount.collectAsState()
    var mostraConfermaEliminazione by remember { mutableStateOf(false) }
    val relays by viewModel.relays.collectAsState()
    val relayStatuses by viewModel.relayStatuses.collectAsState()
    val themePreference by viewModel.themePreference.collectAsState()
    // La lingua NON passa dal ViewModel: il proprietario della preferenza e' il
    // sistema (vedi `Lingua`), e leggerla da li' evita una seconda copia che
    // puo' divergere da quella che il framework applica davvero.
    var linguaScelta by remember { mutableStateOf(Lingua.corrente()) }
    val biometricEnabled by viewModel.biometricEnabled.collectAsState()
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsState()
    val showConversationPreview by viewModel.showConversationPreview.collectAsState()
    val relayDiscovery by viewModel.relayDiscovery.collectAsState()
    val callSettings by viewModel.callSettings.collectAsState()
    val pushMode by viewModel.pushMode.collectAsState()
    val pushContent by viewModel.pushContent.collectAsState()
    val relayDisponibile by viewModel.relayDisponibile.collectAsState()
    val relaySource by viewModel.relaySource.collectAsState()
    val relayReason by viewModel.relayReason.collectAsState()
    // Si rilegge all'apertura: l'entitlement puo' essere cambiato altrove (o essere
    // appena stato comprato), e un valore vecchio farebbe promettere il falso.
    LaunchedEffect(Unit) { viewModel.refreshRelayAvailability() }
    // Serve alla postura: un server di upload di terzi carica i media pubblici
    // in chiaro fuori dalla nostra infrastruttura. `blossomServer` dà l'host
    // "proprio" con cui confrontarlo, senza doverlo cablare qui.
    val uploadServerTop by viewModel.uploadServer.collectAsState()
    val blossomServerTop by viewModel.blossomServer.collectAsState()
    val esposizioni = PrivacyPosture.list(
        PrivacyPosture.Input(
            showExternalAvatars = showExternalAvatars,
            showConversationPreview = showConversationPreview,
            relayDiscovery = relayDiscovery,
            uploadServer = uploadServerTop,
            ownHost = PrivacyPosture.hostOf(blossomServerTop).orEmpty(),
            notificationsEnabled = pushMode != com.flectos.data.push.PushMode.OFF,
            notificationShowsText = pushContent == com.flectos.data.push.NotificationContent.NAME_AND_TEXT,
            callsEnabled = callSettings.callsEnabled,
            callsAllowFrom = callSettings.allowFrom,
            callsForceRelay = callSettings.forceRelay,
            callsRelayStrangers = callSettings.relayStrangers,
            callsRelayAvailable = relayDisponibile,
        )
    )
    val syncBlocks by viewModel.syncBlocks.collectAsState()
    val syncContacts by viewModel.syncContacts.collectAsState()
    val syncNicknames by viewModel.syncNicknames.collectAsState()
    val attachmentRetentionDays by viewModel.attachmentRetentionDays.collectAsState()
    val compressPhotos by viewModel.compressPhotos.collectAsState()
    val inboxEnabled by viewModel.inboxEnabled.collectAsState()
    val inboxUrl by viewModel.inboxUrl.collectAsState()
    val inboxStatus by viewModel.inboxStatus.collectAsState()
    val inboxCheckFailed by viewModel.inboxCheckFailed.collectAsState()
    val inboxRetentionDays by viewModel.inboxRetentionDays.collectAsState()
    var showInboxPlanModal by remember { mutableStateOf(false) }
    var showCallsPlanModal by remember { mutableStateOf(false) }
    var showRelayLog by remember { mutableStateOf(false) }
    val relayLog by viewModel.relayLog.collectAsState()
    var showCrashLog by remember { mutableStateOf(false) }
    val storageUsage by viewModel.storageUsage.collectAsState()
    var showBlossomPlanModal by remember { mutableStateOf(false) }
    var showStorageCleanupModal by remember { mutableStateOf(false) }
    val myNip05 by viewModel.myNip05.collectAsState()
    val blockedUsers by viewModel.blockedUsers.collectAsState()
    val npub = viewModel.npub
    var newRelayInput by remember { mutableStateOf("") }
    // Id di risorsa, non frase: vedi `LoginUiState.Error`.
    var inputError by remember { mutableStateOf<Int?>(null) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showResetRelaysConfirm by remember { mutableStateOf(false) }
    // Descrittore, non frase: vedi `ErroreUi`.
    var biometricOpError by remember { mutableStateOf<ErroreUi?>(null) }
    val context = LocalContext.current
    val stringResources = LocalResources.current
    // Letto una volta sola: il file non cambia mentre la schermata è aperta, e
    // rileggerlo a ogni ricomposizione sarebbe I/O inutile sul thread di UI.
    val lastCrash = remember { com.flectos.CrashLog.read(context) }
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val scope = rememberCoroutineScope()
    var copiedFeedback by remember { mutableStateOf(false) }

    // Genera il QR in background (Default dispatcher): 512×512 setPixel
    // chiamati sul composition thread causano jank misurabile.
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(npub) {
        qrBitmap = withContext(Dispatchers.Default) {
            if (npub.isNotBlank()) generateQrBitmap(npub) else null
        }
    }

    // Stato del piano Inbox (gating switch + badge retention) + uso storage.
    LaunchedEffect(Unit) {
        viewModel.refreshInboxPlan()
        viewModel.refreshStorage()
    }

    Scaffold(
        topBar = {
            // windowInsets = 0: la status bar è già riservata dallo Scaffold
            // esterno di HomeShell, altrimenti il TopAppBar la conta due volte.
            TopAppBar(
                title = { Text(stringResource(R.string.nav_settings)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                windowInsets = WindowInsets(0, 0, 0, 0)
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {

            // Risponde a «sono esposto?» senza far leggere tutti i controlli.
            // Primo elemento della lista: è la sintesi di tutto quello che segue.
            item {
                Spacer(Modifier.height(8.dp))
                PostureBanner(esposizioni)
            }

            // ── Sezione Identità ────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader(stringResource(R.string.settings_identity), Icons.Default.Person)
            }
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // QR Code
                        if (qrBitmap != null) {
                            Text(
                                stringResource(R.string.settings_qr_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(12.dp))
                            Box(
                                modifier = Modifier
                                    .size(200.dp)
                                    .background(Color.White, RoundedCornerShape(12.dp))
                                    .border(
                                        1.dp,
                                        MaterialTheme.colorScheme.outlineVariant,
                                        RoundedCornerShape(12.dp)
                                    )
                                    .combinedClickable(
                                        onClick = {},
                                        onLongClick = {
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                putExtra(Intent.EXTRA_TEXT, npub)
                                                type = "text/plain"
                                            }
                                            context.startActivity(
                                                Intent.createChooser(shareIntent, stringResources.getString(R.string.settings_share_npub))
                                            )
                                        }
                                    )
                                    .padding(8.dp)
                            ) {
                                Image(
                                    bitmap = qrBitmap!!.asImageBitmap(),
                                    contentDescription = stringResource(R.string.settings_qr_content_description),
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                        }

                        // npub label e copia — allineati a sinistra
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(R.string.settings_public_key),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                npub,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    clipboard.setPrimaryClip(ClipData.newPlainText("npub", npub))
                                    copiedFeedback = true
                                    // SECURITY: auto-clear dopo 30s (la npub è pubblica,
                                    // ma limitare la finestra riduce il rischio clipboard history).
                                    scope.launch {
                                        delay(30_000)
                                        clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    if (copiedFeedback) stringResource(R.string.settings_copied)
                                    else stringResource(R.string.settings_copy_npub)
                                )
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
                                        )
                                    )
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.settings_share_invite_link))
                            }
                            LaunchedEffect(copiedFeedback) {
                                if (copiedFeedback) {
                                    kotlinx.coroutines.delay(2000)
                                    copiedFeedback = false
                                }
                            }
                        }
                    }
                }
            }

            // Modifica del proprio profilo Nostr (kind:0), come qualsiasi client.
            item {
                Spacer(Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onOpenProfileEdit,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.settings_edit_profile))
                }
            }

            // Voce: registra/gestisci il proprio NIP-05 @flectos.com.
            // Nudge: se non ne hai uno nel kind:0, invita a registrarlo.
            item {
                Spacer(Modifier.height(4.dp))
                val hasNip05 = !myNip05.isNullOrBlank()
                OutlinedButton(
                    onClick = onOpenNip05,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (hasNip05) stringResource(R.string.settings_my_nip05, myNip05.orEmpty())
                        else stringResource(R.string.settings_register_nip05)
                    )
                }
            }

            // ── Sezione Utenti bloccati (solo se non vuota) ──────────
            if (blockedUsers.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(8.dp))
                    SettingsSectionHeader(stringResource(R.string.settings_blocked_users), Icons.Default.Block)
                }
                items(blockedUsers, key = { it.pubkey }) { blocked ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                blocked.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                            if (blocked.displayName != blocked.shortNpub) {
                                Text(
                                    blocked.shortNpub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            }
                        }
                        TextButton(onClick = { viewModel.unblock(blocked.pubkey) }) {
                            Text(stringResource(R.string.settings_unblock))
                        }
                    }
                }
            }

            // ── Sezione Relay ───────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader(stringResource(R.string.conv_relay), Icons.Default.Hub)
            }

            items(relays, key = { it }) { url ->
                val status = relayStatuses[url]
                val dotColor = when (status) {
                    RelayStatus.CONNECTED  -> Color(0xFF22C55E)
                    RelayStatus.CONNECTING -> Color(0xFFFACC15)
                    RelayStatus.ERROR      -> Color(0xFFEF4444)
                    null                   -> MaterialTheme.colorScheme.outline
                }
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            url,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        IconButton(
                            onClick = { viewModel.removeRelay(url) },
                            enabled = relays.size > 1
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = stringResource(R.string.settings_remove_relay),
                                tint = if (relays.size > 1)
                                    MaterialTheme.colorScheme.error
                                else
                                    MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
            }

            // FL-43: i relay di scoperta non compaiono in questa lista (non sono
            // scelti dall'utente) ma ESISTONO, e da quando il fan-out è diviso per
            // ambito il loro ruolo è cambiato: prima ricevevano anche le
            // sottoscrizioni e le pubblicazioni personali. Dirlo qui è il modo per
            // non nascondere una scelta che riguarda i metadati dell'utente.
            item(key = "discovery-relays") {
                Text(
                    stringResource(R.string.settings_relays_discovery_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                )
            }

            // Riga gestita: inbox relay Flectos (non rimovibile), visibile se attivo.
            if (inboxEnabled) inboxUrl?.let { iurl ->
                item(key = "inbox-relay") {
                    val status = relayStatuses[iurl]
                    val dotColor = when (status) {
                        RelayStatus.CONNECTED  -> Color(0xFF22C55E)
                        RelayStatus.CONNECTING -> Color(0xFFFACC15)
                        RelayStatus.ERROR      -> Color(0xFFEF4444)
                        null                   -> MaterialTheme.colorScheme.outline
                    }
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.settings_inbox_name) +
                                        (inboxRetentionDays?.let {
                                            " " + stringResource(R.string.settings_inbox_days, it)
                                        } ?: ""),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    iurl.removePrefix("wss://"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                Icons.Default.Lock,
                                contentDescription = stringResource(R.string.settings_relay_managed),
                                tint = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.size(18.dp)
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
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val url = newRelayInput.trim()
                                when {
                                    // SECURITY: SOLO wss:// (cleartext rivela metadata
                                    // AUTH NIP-42 con la pubkey dell'utente + subscription
                                    // filters → un attaccante in rete locale identifica
                                    // l'utente e le sue conversazioni).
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
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.contacts_add)) }
                        OutlinedButton(
                            onClick = { showResetRelaysConfirm = true },
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.settings_reset)) }
                    }
                    Spacer(Modifier.height(8.dp))
                    // Diagnostica: il diario delle connessioni ai relay. Serve quando
                    // un relay resta in errore e logcat non è raggiungibile (niente
                    // cavo USB): mostra chi ha chiuso la connessione e con che codice.
                    TextButton(
                        onClick = { showRelayLog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.settings_relay_diagnostics)) }
                    // Compare solo se c'è davvero un crash da mostrare: una voce
                    // sempre presente inviterebbe a cercare problemi inesistenti.
                    if (lastCrash != null) {
                        TextButton(
                            onClick = { showCrashLog = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                stringResource(R.string.settings_show_last_crash),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            // ── Sezione Inbox (Fase 4 — relay personale) ─────────────
            item {
                Spacer(Modifier.height(8.dp))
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
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            // Estratto in una val: `inboxRetentionDays` e' una
                            // proprieta' delegata, e su quelle Kotlin non fa smart cast.
                            val giorni = inboxRetentionDays
                            val planLine = when {
                                entitled && giorni != null ->
                                    stringResource(R.string.settings_inbox_plan_active_days, giorni)
                                entitled -> stringResource(R.string.settings_inbox_plan_active)
                                // "Non sono riuscito a chiedere" non è "non hai un
                                // piano": dirlo com'è evita di far ricomprare a chi ha
                                // gia' pagato.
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
                                }
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = inboxEnabled,
                            onCheckedChange = { want ->
                                when {
                                    // Stato ignoto: NON si propone l'acquisto — chi ha
                                    // gia' il piano si vedrebbe chiedere di ricomprarlo.
                                    // Si riprova la verifica e si lascia decidere dopo.
                                    want && !entitled && inboxCheckFailed -> viewModel.refreshInboxPlan()
                                    want && !entitled -> showInboxPlanModal = true
                                    else -> viewModel.setInboxEnabled(want)
                                }
                            }
                        )
                    }
                    if (!entitled) {
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = { showInboxPlanModal = true },
                            modifier = Modifier.fillMaxWidth()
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
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (inboxCopied) stringResource(R.string.settings_url_copied)
                                else stringResource(R.string.settings_copy_url)
                            )
                        }
                    }
                }
            }

            // ── Sezione Spazio (storage Blossom) ─────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader(stringResource(R.string.settings_section_storage), Icons.Default.Storage)
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onOpenDrive() }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_drive_title), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(R.string.settings_drive_files), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            // ── Sezione Backup (snapshot cifrato del DB locale) ─────
            item {
                Spacer(Modifier.height(8.dp))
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
                    // Il ripristino partiva con un tocco solo (audit 2026-12-05, A-UX-7).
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
                            TextButton(onClick = { confermaRipristino = false }) { Text(stringResource(R.string.common_cancel)) }
                        },
                    )
                }
                val autoBackupOn by viewModel.autoBackupOn.collectAsState()
                // Refresh al primo render.
                LaunchedEffect(Unit) { viewModel.refreshLastBackup() }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        if (lastBackup != null) {
                            val agoSec = (System.currentTimeMillis() / 1000) - lastBackup!!.createdAt
                            // Data e ora le formatta il sistema per la lingua in uso
                            // (GLOSSARIO §4.4): `dd/MM/yyyy HH:mm` e' un formato
                            // italiano, e in inglese avrebbe comunque scritto 24 ore
                            // e giorno-prima-del-mese.
                            val timeStr = if (agoSec < 600) {
                                stringResource(
                                    R.string.settings_backup_minutes_ago,
                                    java.util.concurrent.TimeUnit.SECONDS.toMinutes(agoSec).toInt()
                                )
                            } else {
                                java.text.DateFormat.getDateTimeInstance(
                                    java.text.DateFormat.SHORT,
                                    java.text.DateFormat.SHORT,
                                    LocalConfiguration.current.locales[0]
                                ).format(java.util.Date(lastBackup!!.createdAt * 1000))
                            }
                            stringResource(
                                R.string.settings_backup_last,
                                timeStr,
                                lastBackup!!.sha256.take(8)
                            )
                        } else stringResource(R.string.settings_backup_none),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    backupError?.let { errore ->
                        Text(
                            stringResource(errore.messaggio, errore.dettaglio.orEmpty()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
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
                            onClick = { viewModel.doBackup() }
                        ) {
                            Text(
                                if (backupBusy) "…"
                                else stringResource(R.string.settings_backup_now)
                            )
                        }
                        OutlinedButton(
                            enabled = !backupBusy && lastBackup != null,
                            onClick = { confermaRipristino = true }
                        ) { Text(stringResource(R.string.settings_backup_restore)) }
                    }
                    Text(
                        stringResource(R.string.settings_backup_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                stringResource(R.string.settings_backup_auto),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                stringResource(R.string.settings_backup_auto_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = autoBackupOn,
                            onCheckedChange = { viewModel.setAutoBackupOn(it) }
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
                                fmtBytes(usage.usedBytes),
                                fmtBytes(usage.quotaBytes)
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(R.string.settings_storage_plan, usage.tier),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            stringResource(R.string.settings_storage_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { showBlossomPlanModal = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.settings_storage_expand))
                    }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = { showStorageCleanupModal = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.settings_storage_free))
                    }
                }
            }
            item {
                Column(Modifier.padding(top = 12.dp)) {
                    Text(
                        stringResource(R.string.settings_retention_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        stringResource(R.string.settings_retention_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    @Suppress("OPT_IN_USAGE")
                    androidx.compose.foundation.layout.FlowRow(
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
                                        else stringResource(R.string.settings_retention_days, days)
                                    )
                                },
                            )
                        }
                    }
                }
            }

            // ── Sezione Media ───────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader(stringResource(R.string.settings_media), Icons.Default.PermMedia)
            }
            item {
                SettingToggleRow(
                    title = stringResource(R.string.settings_media_compress_title),
                    description = if (compressPhotos)
                        stringResource(R.string.settings_media_compress_on)
                    else
                        stringResource(R.string.settings_media_compress_off),
                    checked = compressPhotos,
                    onCheckedChange = { viewModel.setCompressPhotos(it) },
                )
            }
            item {
                val uploadServer by viewModel.uploadServer.collectAsState()
                var serverInput by remember(uploadServer) { mutableStateOf(uploadServer) }
                var serverError by remember { mutableStateOf<Int?>(null) }
                Column {
                    OutlinedTextField(
                        value = serverInput,
                        onValueChange = { serverInput = it; serverError = null },
                        label = { Text(stringResource(R.string.settings_media_nip96)) },
                        isError = serverError != null,
                        supportingText = serverError?.let { id -> { Text(stringResource(id)) } },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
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
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.common_save)) }
                        OutlinedButton(
                            onClick = { viewModel.resetUploadServer() },
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.settings_reset)) }
                    }
                    Text(
                        stringResource(R.string.settings_media_public_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                val blossomServer by viewModel.blossomServer.collectAsState()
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
                        modifier = Modifier.fillMaxWidth()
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
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.common_save)) }
                        OutlinedButton(
                            onClick = { viewModel.resetBlossomServer() },
                            modifier = Modifier.weight(1f)
                        ) { Text(stringResource(R.string.settings_reset)) }
                    }
                    Text(
                        stringResource(R.string.settings_media_encrypted_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // ── Sezione Aspetto ─────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader(stringResource(R.string.settings_section_appearance), Icons.Default.Palette)
            }
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(
                            stringResource(R.string.settings_theme),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = themePreference == ThemePreference.SYSTEM,
                                onClick = { viewModel.setTheme(ThemePreference.SYSTEM) },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3)
                            ) { Text(stringResource(R.string.settings_theme_system)) }
                            SegmentedButton(
                                selected = themePreference == ThemePreference.LIGHT,
                                onClick = { viewModel.setTheme(ThemePreference.LIGHT) },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3)
                            ) { Text(stringResource(R.string.settings_theme_light)) }
                            SegmentedButton(
                                selected = themePreference == ThemePreference.DARK,
                                onClick = { viewModel.setTheme(ThemePreference.DARK) },
                                shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3)
                            ) { Text(stringResource(R.string.settings_theme_dark)) }
                        }
                    }
                }
            }
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(
                            stringResource(R.string.settings_language),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        // Tre voci, non due: senza "Sistema" la scelta sarebbe
                        // irreversibile, e chi ha il telefono in inglese e lo
                        // vuole in italiano non potrebbe piu' tornare a seguire
                        // il sistema senza passare dalle impostazioni di Android.
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = linguaScelta == null,
                                onClick = {
                                    linguaScelta = null
                                    Lingua.applica(null)
                                },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3)
                            ) { Text(stringResource(R.string.settings_language_system)) }
                            SegmentedButton(
                                selected = linguaScelta == Lingua.INGLESE,
                                onClick = {
                                    linguaScelta = Lingua.INGLESE
                                    Lingua.applica(Lingua.INGLESE)
                                },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3)
                            ) { Text(stringResource(R.string.settings_language_en)) }
                            SegmentedButton(
                                selected = linguaScelta == Lingua.ITALIANO,
                                onClick = {
                                    linguaScelta = Lingua.ITALIANO
                                    Lingua.applica(Lingua.ITALIANO)
                                },
                                shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3)
                            ) { Text(stringResource(R.string.settings_language_it)) }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.settings_language_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // ── Sezione Notifiche ───────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader(stringResource(R.string.settings_notifications), Icons.Default.Notifications)
            }
            item { NotificationSettingsCard() }

            // ── Sezione Chiamate ────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader(stringResource(R.string.settings_calls), Icons.Default.Call)
            }
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // SPENTE per default, ed e' una scelta di privacy non di
                        // prudenza: finche' e' spento nessuno puo' far squillare il
                        // telefono, quindi nessuno puo' usare una chiamata come sonda
                        // di presenza. Gli offer vengono ignorati senza nemmeno un
                        // rifiuto — un rifiuto confermerebbe che sei online.
                        SettingToggleRow(
                            title = stringResource(R.string.settings_calls_enabled),
                            description = if (callSettings.callsEnabled)
                                stringResource(R.string.settings_calls_enabled_on)
                            else
                                stringResource(R.string.settings_calls_enabled_off),
                            checked = callSettings.callsEnabled,
                            onCheckedChange = { viewModel.setCallsEnabled(it) },
                        )
                        SettingToggleRow(
                            title = stringResource(R.string.settings_video_calls),
                            description = if (callSettings.videoCallsEnabled)
                                stringResource(R.string.settings_video_calls_on)
                            else
                                stringResource(R.string.settings_video_calls_off),
                            checked = callSettings.videoCallsEnabled,
                            onCheckedChange = { viewModel.setVideoCallsEnabled(it) },
                            enabled = callSettings.callsEnabled,
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // Non esiste "nessuno": quello e' gia' spegnere le chiamate, e
                        // due interruttori per lo stesso stato mentono all'utente.
                        SettingToggleRow(
                            title = stringResource(R.string.settings_calls_contacts_only),
                            description = if (callSettings.allowFrom == CallsAllowFrom.CONTACTS)
                                stringResource(R.string.settings_calls_contacts_only_on)
                            else
                                stringResource(R.string.settings_calls_contacts_only_off),
                            checked = callSettings.allowFrom == CallsAllowFrom.CONTACTS,
                            onCheckedChange = {
                                viewModel.setCallsAllowFrom(
                                    if (it) CallsAllowFrom.CONTACTS else CallsAllowFrom.EVERYONE
                                )
                            },
                            enabled = callSettings.callsEnabled,
                            exposes = callSettings.callsEnabled && callSettings.allowFrom == CallsAllowFrom.EVERYONE,
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        SettingGroupCaption(
                            stringResource(R.string.settings_calls_caption)
                        )
                        // Le due opzioni qui sotto NON proteggono se un relay non
                        // esiste: senza, la chiamata parte comunque in diretta.
                        // Mostrarle accese sarebbe una promessa che non manteniamo —
                        // e' l'errore gia' corretto sul web, non lo si ripete qui.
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
                            description = if (callSettings.forceRelay)
                                stringResource(R.string.settings_calls_force_relay)
                            else
                                stringResource(R.string.settings_calls_force_relay_off),
                            checked = callSettings.forceRelay,
                            onCheckedChange = { viewModel.setCallsForceRelay(it) },
                            enabled = callSettings.callsEnabled && !senzaRelay,
                        )
                        if (senzaRelay && relayReason == com.flectos.data.repository.IceServersRepository.Reason.NOT_ENTITLED) {
                            Text(
                                stringResource(R.string.settings_calls_upgrade_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                onClick = { showCallsPlanModal = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.settings_calls_see_plans))
                            }
                        } else if (senzaRelay) {
                            Text(
                                stringResource(
                                    if (relayReason == com.flectos.data.repository.IceServersRepository.Reason.OFFLINE ||
                                        relayReason == com.flectos.data.repository.IceServersRepository.Reason.UPSTREAM_ERROR
                                    ) R.string.settings_calls_reason_offline
                                    else R.string.settings_calls_turn_required
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = PostureColors.bar(),
                            )
                        } else if (relaySource == com.flectos.data.repository.IceServersRepository.Source.FLECTOS) {
                            Text(
                                stringResource(R.string.settings_calls_relay_flectos),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            OutlinedButton(
                                onClick = { showCallsPlanModal = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.settings_calls_renew_plan))
                            }
                        } else if (relaySource == com.flectos.data.repository.IceServersRepository.Source.OVERRIDE) {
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
                                        if (clean.isNotEmpty() && !com.flectos.data.repository.IceServersRepository.isRelayUrl(clean)) {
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

            // ── Sezione Privacy ─────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader(stringResource(R.string.settings_privacy), Icons.Default.Lock)
            }
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SettingToggleRow(
                            title = stringResource(R.string.settings_privacy_avatars),
                            description = if (showExternalAvatars)
                                stringResource(R.string.settings_privacy_avatars_on)
                            else
                                stringResource(R.string.settings_privacy_avatars_off),
                            checked = showExternalAvatars,
                            onCheckedChange = { viewModel.setShowExternalAvatars(it) },
                            exposes = showExternalAvatars,
                        )
                        // Parità col web: preview dell'ultimo messaggio sotto il nome nella
                        // lista chat. Di default ON; chi vuole più privacy lo disattiva
                        // (es. chat visibile a qualcuno alle spalle).
                        SettingToggleRow(
                            title = stringResource(R.string.settings_privacy_preview),
                            description = if (showConversationPreview)
                                stringResource(R.string.settings_privacy_preview_on)
                            else
                                stringResource(R.string.settings_privacy_preview_off),
                            checked = showConversationPreview,
                            onCheckedChange = { viewModel.setShowConversationPreview(it) },
                            exposes = showConversationPreview,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        // Parità col web (settingsStore.relayDiscovery, default OFF): fan-out
                        // NIP-65 sui relay dichiarati dal target per recuperare kind:0/10002/10050.
                        // ON = migliore copertura ma un target malevolo può inserire nel suo
                        // NIP-65 un relay che controlla e ricavare il nostro IP zero-click.
                        SettingToggleRow(
                            title = stringResource(R.string.settings_privacy_discovery),
                            description = if (relayDiscovery)
                                stringResource(R.string.settings_privacy_discovery_on)
                            else
                                stringResource(R.string.settings_privacy_discovery_off),
                            checked = relayDiscovery,
                            onCheckedChange = { viewModel.setRelayDiscovery(it) },
                            exposes = relayDiscovery,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    stringResource(R.string.settings_sync_blocks),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    stringResource(R.string.settings_sync_blocks_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = syncBlocks,
                                onCheckedChange = { viewModel.setSyncBlocks(it) }
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    stringResource(R.string.settings_sync_contacts),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    stringResource(R.string.settings_sync_contacts_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = syncContacts,
                                onCheckedChange = { viewModel.setSyncContacts(it) }
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    stringResource(R.string.settings_sync_nicknames),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    stringResource(R.string.settings_sync_nicknames_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = syncNicknames,
                                onCheckedChange = { viewModel.setSyncNicknames(it) }
                            )
                        }
                        if (viewModel.isBiometricAvailable) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        stringResource(R.string.settings_biometric_lock),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        stringResource(R.string.settings_biometric_lock_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                                                    biometricOpError =
                                                        ErroreUi(R.string.settings_biometric_error, e.message)
                                                    return@launch
                                                }
                                                showSettingsBiometricPrompt(
                                                    context = context,
                                                    cipher = cipher,
                                                    title = stringResources.getString(R.string.settings_biometric_enable),
                                                    onSuccess = { viewModel.completeBiometricEnable(it) },
                                                    onError = { biometricOpError = it }
                                                )
                                            } else {
                                                val cipher = runCatching {
                                                    viewModel.prepareDisableBiometric()
                                                }.getOrElse { e ->
                                                    biometricOpError =
                                                        ErroreUi(R.string.settings_biometric_error, e.message)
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
                                                    onError = { biometricOpError = it }
                                                )
                                            }
                                        }
                                    }
                                )
                            }
                            biometricOpError?.let { errore ->
                                Text(
                                    stringResource(errore.messaggio, errore.dettaglio.orEmpty()),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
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
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        stringResource(R.string.settings_passkey_title),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        stringResource(R.string.settings_passkey_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                                    }
                                ) {
                                    Text(
                                        stringResource(
                                            if (passkeyBusy) R.string.settings_passkey_saving
                                            else R.string.settings_passkey_save
                                        )
                                    )
                                }
                            }
                            passkeyStatusRes?.let { res ->
                                Text(
                                    stringResource(res),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            passkeyErrorRes?.let { res ->
                                Text(
                                    stringResource(res),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }

            // ── Sezione Account ────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader(stringResource(R.string.settings_account), Icons.Default.ManageAccounts)
            }
            // Switcher multi-account: elenca le identità note; il tap su una diversa
            // la attiva e riavvia l'app sul suo DB. "Aggiungi account" apre il login.
            if (accounts.size > 1) {
                items(accounts, key = { it.pubkeyHex }) { acc ->
                    val isActive = acc.pubkeyHex == viewModel.activePubkey
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clickable(enabled = !isActive) {
                                viewModel.switchAccount(acc.pubkeyHex) {
                                    com.flectos.AppRestart.restart(context)
                                }
                            }
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    NpubUtils.npubShort(acc.pubkeyHex),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
                                )
                                Text(
                                    acc.method.lowercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isActive) Text(stringResource(R.string.settings_active), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            item {
                OutlinedButton(
                    onClick = onAddAccount,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.settings_add_account)) }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { showLogoutDialog = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.settings_sign_out)) }
                Spacer(Modifier.height(16.dp))
            }

            // ── I dati sui nostri server (GDPR art. 15, 17, 20) ────────────
            // Sono i dati dell'OPERATORE, non quelli locali: il backup sta
            // altrove ed e' un'altra cosa. L'informativa promette che si fanno
            // da qui, e fino a ieri era vero solo sul web.
            item { DatiAccountSezione(datiAccount, viewModel) { mostraConfermaEliminazione = true } }

            // ── Aggiornamenti in-app (solo varianti directPlay / directFoss) ─
            item { UpdateSettingsSection() }

            // ── Note legali ────────────────────────────────────────────────
            item { NoteLegaliSezione() }
        }
    }

    if (mostraConfermaEliminazione) {
        AlertDialog(
            onDismissRequest = { mostraConfermaEliminazione = false },
            title = { Text(stringResource(R.string.settings_data_delete_title)) },
            text = { Text(stringResource(R.string.settings_data_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    mostraConfermaEliminazione = false
                    viewModel.eliminaAccountSulServer()
                }) {
                    Text(
                        stringResource(R.string.settings_data_delete_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { mostraConfermaEliminazione = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (showCrashLog && lastCrash != null) {
        AlertDialog(
            onDismissRequest = { showCrashLog = false },
            title = { Text(stringResource(R.string.settings_crash_title)) },
            text = {
                Column {
                    LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                        item {
                            Text(
                                stringResource(R.string.settings_crash_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(lastCrash, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        TextButton(onClick = {
                            com.flectos.util.copiaSegretoNegliAppunti(
                                context,
                                stringResources.getString(R.string.clip_label_crash),
                                lastCrash,
                            )
                            showCrashLog = false
                        }) { Text(stringResource(R.string.settings_copy_all)) }
                        TextButton(onClick = {
                            com.flectos.CrashLog.clear(context)
                            showCrashLog = false
                        }) { Text(stringResource(R.string.settings_clear), color = MaterialTheme.colorScheme.error) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showCrashLog = false }) {
                    Text(stringResource(R.string.common_close))
                }
            }
        )
    }

    if (showRelayLog) {
        val fmt = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()) }
        AlertDialog(
            onDismissRequest = { showRelayLog = false },
            title = { Text(stringResource(R.string.settings_relay_log_title)) },
            text = {
                if (relayLog.isEmpty()) {
                    Text(stringResource(R.string.settings_relay_log_empty))
                } else {
                    // Più recenti in alto: l'ultimo evento è quello che interessa.
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                        items(relayLog.asReversed()) { e ->
                            Column(Modifier.padding(vertical = 3.dp)) {
                                Text(
                                    "${fmt.format(java.util.Date(e.ts))}  ${e.url.removePrefix("wss://").take(42)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(e.msg, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    // Il log elenca i relay e l'indirizzo della propria inbox, che
                    // contiene la pubkey: non deve finire nella cronologia degli
                    // appunti né nei suggerimenti della tastiera (A-SEC-8).
                    copiaSegretoNegliAppunti(context, stringResources.getString(R.string.clip_label_relay_log), viewModel.relayLogAsText())
                    showRelayLog = false
                }) { Text(stringResource(R.string.settings_copy_all)) }
            },
            dismissButton = {
                TextButton(onClick = { showRelayLog = false }) {
                    Text(stringResource(R.string.common_close))
                }
            }
        )
    }

    if (showInboxPlanModal) {
        InboxPlanModal(
            onDismiss = { showInboxPlanModal = false },
            onActivated = {
                showInboxPlanModal = false
                viewModel.refreshInboxPlan()
                viewModel.setInboxEnabled(true)
            },
        )
    }

    if (showCallsPlanModal) {
        CallsPlanModal(
            onDismiss = { showCallsPlanModal = false },
            onActivated = {
                showCallsPlanModal = false
                viewModel.onCallsPlanActivated()
            },
        )
    }

    if (showBlossomPlanModal) {
        BlossomPlanModal(
            onDismiss = { showBlossomPlanModal = false },
            onActivated = {
                showBlossomPlanModal = false
                viewModel.refreshStorage()
            },
        )
    }

    if (showStorageCleanupModal) {
        StorageCleanupModal(
            onDismiss = { showStorageCleanupModal = false },
            onChanged = { viewModel.refreshStorage() },
        )
    }

    if (showResetRelaysConfirm) {
        AlertDialog(
            onDismissRequest = { showResetRelaysConfirm = false },
            title = { Text(stringResource(R.string.confirm_reset_relays_title)) },
            text = { Text(stringResource(R.string.confirm_reset_relays_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showResetRelaysConfirm = false
                    viewModel.resetRelays()
                }) {
                    Text(stringResource(R.string.settings_reset), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetRelaysConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text(stringResource(R.string.settings_sign_out)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.settings_sign_out_intro),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(stringResource(R.string.settings_sign_out_removes_key))
                    Text(stringResource(R.string.settings_sign_out_deletes_messages))
                    Text(stringResource(R.string.settings_sign_out_closes_relays))
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.settings_sign_out_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutDialog = false
                    viewModel.logout(onLogout)
                }) {
                    Text(
                        stringResource(R.string.settings_sign_out),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

// ─── Header di sezione (stile mockup: icona + maiuscoletto spaziato in primary) ─
/**
 * I dati che l'operatore conserva: esportarli e cancellarli.
 *
 * Il salvataggio passa dal selettore di sistema (`CreateDocument`) e non da una
 * cartella nostra: l'utente sceglie dove finisce un documento che parla di lui,
 * e l'app non chiede il permesso di scrivere ovunque per farlo.
 *
 * Il pulsante «Salva il file» resta finche' la scrittura non riesce. Dopo una
 * cancellazione quella copia e' l'unica che esiste, e non si puo' richiedere.
 */
@Composable
private fun DatiAccountSezione(
    stato: SettingsViewModel.DatiAccount,
    viewModel: SettingsViewModel,
    onChiediEliminazione: () -> Unit,
) {
    val context = LocalContext.current
    val daSalvare = stato as? SettingsViewModel.DatiAccount.DaSalvare
    val salva = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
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
        // Il riepilogo c'e' solo dopo una cancellazione: «ho cancellato tutto»
        // senza dire cosa non e' una risposta utile.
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

/**
 * Le tre pagine legali, aperte nel browser.
 *
 * Non si duplicano dentro l'app, e non e' pigrizia: due copie dello stesso
 * testo legale divergono alla prima revisione, e la copia vecchia resta nelle
 * mani di chi non aggiorna. Il sito e' l'originale, l'app ci manda.
 *
 * Erano IRRAGGIUNGIBILI da qui: l'informativa e i termini esistevano solo per
 * chi apriva flectos.com da un browser, e un utente dell'app non aveva modo di
 * leggere le condizioni del servizio che stava usando.
 */
@Composable
private fun NoteLegaliSezione() {
    val context = LocalContext.current
    var senzaBrowser by remember { mutableStateOf(false) }

    fun apri(percorso: String) {
        // Router a frammento: le pagine vivono dietro `#`. La forma con path
        // funziona (il sito la riscrive), ma qui si scrive quella canonica.
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://flectos.com/#/$percorso"))
        try {
            context.startActivity(intent)
            senzaBrowser = false
        } catch (e: ActivityNotFoundException) {
            // Succede davvero su dispositivi senza browser installato: meglio
            // dirlo che lasciare un tocco senza effetto.
            android.util.Log.w("Settings", "Nessun browser per $percorso", e)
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
private fun SettingsSectionHeader(title: String, icon: ImageVector) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp).semantics { heading() }
    ) {
        Icon(
            icon, contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp)
        )
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            color = MaterialTheme.colorScheme.primary
        )
    }
}
