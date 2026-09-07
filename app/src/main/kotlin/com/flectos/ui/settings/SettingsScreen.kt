package com.flectos.ui.settings

import android.content.ClipDescription
import android.os.Build
import android.os.PersistableBundle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.data.local.CallsAllowFrom
import com.flectos.data.local.ThemePreference
import com.flectos.data.remote.RelayStatus
import com.flectos.domain.crypto.NpubUtils
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.flectos.domain.settings.PrivacyPosture

private fun showSettingsBiometricPrompt(
    context: Context,
    cipher: Cipher,
    title: String,
    onSuccess: (Cipher) -> Unit,
    onError: (String) -> Unit,
) {
    val activity = context as? FragmentActivity ?: run {
        onError("Contesto non valido per la biometrica")
        return
    }
    val executor = ContextCompat.getMainExecutor(context)
    val prompt = BiometricPrompt(
        activity, executor,
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val c = result.cryptoObject?.cipher ?: run {
                    onError("Errore critico: cipher non disponibile")
                    return
                }
                onSuccess(c)
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_CANCELED &&
                    errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                ) {
                    onError(errString.toString())
                }
            }
        }
    )
    val promptInfo = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle("Conferma la tua impronta digitale")
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        .setNegativeButtonText("Annulla")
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
    val relays by viewModel.relays.collectAsState()
    val relayStatuses by viewModel.relayStatuses.collectAsState()
    val themePreference by viewModel.themePreference.collectAsState()
    val biometricEnabled by viewModel.biometricEnabled.collectAsState()
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsState()
    val showConversationPreview by viewModel.showConversationPreview.collectAsState()
    val relayDiscovery by viewModel.relayDiscovery.collectAsState()
    val callSettings by viewModel.callSettings.collectAsState()
    val relayDisponibile by viewModel.relayDisponibile.collectAsState()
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
        )
    )
    val syncBlocks by viewModel.syncBlocks.collectAsState()
    val syncContacts by viewModel.syncContacts.collectAsState()
    val syncNicknames by viewModel.syncNicknames.collectAsState()
    val attachmentRetentionDays by viewModel.attachmentRetentionDays.collectAsState()
    val inboxEnabled by viewModel.inboxEnabled.collectAsState()
    val inboxUrl by viewModel.inboxUrl.collectAsState()
    val inboxStatus by viewModel.inboxStatus.collectAsState()
    val inboxCheckFailed by viewModel.inboxCheckFailed.collectAsState()
    val inboxRetentionDays by viewModel.inboxRetentionDays.collectAsState()
    var showInboxPlanModal by remember { mutableStateOf(false) }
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
    var inputError by remember { mutableStateOf<String?>(null) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var biometricOpError by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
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
                title = { Text("Impostazioni") },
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
                SettingsSectionHeader("Identità", Icons.Default.Person)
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
                                "Scansiona per inviarti un messaggio",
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
                                                Intent.createChooser(shareIntent, "Condividi npub")
                                            )
                                        }
                                    )
                                    .padding(8.dp)
                            ) {
                                Image(
                                    bitmap = qrBitmap!!.asImageBitmap(),
                                    contentDescription = "QR code della tua npub — tieni premuto per condividere",
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                        }

                        // npub label e copia — allineati a sinistra
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "Chiave pubblica (npub)",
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
                                Text(if (copiedFeedback) "✓ Copiata!" else "Copia npub")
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
                    Text("Modifica profilo Nostr")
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
                    Text(if (hasNip05) "Il mio NIP-05: $myNip05" else "Registra il tuo indirizzo NIP-05")
                }
            }

            // ── Sezione Utenti bloccati (solo se non vuota) ──────────
            if (blockedUsers.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(8.dp))
                    SettingsSectionHeader("Utenti bloccati", Icons.Default.Block)
                }
                items(blockedUsers, key = { it.pubkey }) { blocked ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            NpubUtils.npubShort(blocked.pubkey),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        TextButton(onClick = { viewModel.unblock(blocked.pubkey) }) {
                            Text("Sblocca")
                        }
                    }
                }
            }

            // ── Sezione Relay ───────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader("Relay", Icons.Default.Hub)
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
                                contentDescription = "Rimuovi relay",
                                tint = if (relays.size > 1)
                                    MaterialTheme.colorScheme.error
                                else
                                    MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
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
                                    "Flectos Inbox" + (inboxRetentionDays?.let { " · $it gg" } ?: ""),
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
                                contentDescription = "Relay gestito da Flectos",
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
                        label = { Text("Aggiungi relay (wss://...)") },
                        isError = inputError != null,
                        supportingText = inputError?.let { { Text(it) } },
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
                                    !url.startsWith("wss://") ->
                                        inputError = "L'URL deve iniziare con wss:// (cleartext non ammesso)"
                                    relays.contains(url) ->
                                        inputError = "Relay già presente"
                                    else -> {
                                        viewModel.addRelay(url)
                                        newRelayInput = ""
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Aggiungi") }
                        OutlinedButton(
                            onClick = { viewModel.resetRelays() },
                            modifier = Modifier.weight(1f)
                        ) { Text("Ripristina") }
                    }
                    Spacer(Modifier.height(8.dp))
                    // Diagnostica: il diario delle connessioni ai relay. Serve quando
                    // un relay resta in errore e logcat non è raggiungibile (niente
                    // cavo USB): mostra chi ha chiuso la connessione e con che codice.
                    TextButton(
                        onClick = { showRelayLog = true },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Diagnostica connessioni relay") }
                    // Compare solo se c'è davvero un crash da mostrare: una voce
                    // sempre presente inviterebbe a cercare problemi inesistenti.
                    if (lastCrash != null) {
                        TextButton(
                            onClick = { showCrashLog = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "Mostra l'ultimo crash",
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            // ── Sezione Inbox (Fase 4 — relay personale) ─────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader("Inbox", Icons.Default.Inbox)
            }
            item {
                var inboxCopied by remember { mutableStateOf(false) }
                val entitled = inboxStatus?.active == true
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Flectos Inbox", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Relay personale: riceve i tuoi DM anche quando il mittente non conosce i tuoi relay.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val planLine = when {
                                entitled && inboxRetentionDays != null -> "Piano attivo · conserva ${inboxRetentionDays} giorni"
                                entitled -> "Piano attivo"
                                // "Non sono riuscito a chiedere" non è "non hai un
                                // piano": dirlo com'è evita di far ricomprare a chi ha
                                // gia' pagato.
                                inboxCheckFailed -> "Impossibile verificare il piano — tocca per riprovare"
                                else -> "Nessun piano attivo"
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
                        ) { Text("Attiva un piano") }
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
                            Text(if (inboxCopied) "✓ URL copiato" else "Copia URL")
                        }
                    }
                }
            }

            // ── Sezione Spazio (storage Blossom) ─────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader("Spazio", Icons.Default.Storage)
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onOpenDrive() }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Drive", style = MaterialTheme.typography.bodyLarge)
                        Text("I tuoi file cifrati end-to-end", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            // ── Sezione Backup (snapshot cifrato del DB locale) ─────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader("Backup", Icons.Default.CloudUpload)
            }
            item {
                val lastBackup by viewModel.lastBackup.collectAsState()
                val backupBusy by viewModel.backupBusy.collectAsState()
                val backupError by viewModel.backupError.collectAsState()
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
                            val timeStr = if (agoSec < 600) {
                                "${java.util.concurrent.TimeUnit.SECONDS.toMinutes(agoSec)} min fa"
                            } else {
                                java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.getDefault())
                                    .format(java.util.Date(lastBackup!!.createdAt * 1000))
                            }
                            "Ultimo backup: $timeStr (sha ${lastBackup!!.sha256.take(8)}…)"
                        } else "Nessun backup ancora",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (backupError != null) {
                        Text(
                            backupError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !backupBusy,
                            onClick = { viewModel.doBackup() }
                        ) { Text(if (backupBusy) "…" else "Fai backup adesso") }
                        OutlinedButton(
                            enabled = !backupBusy && lastBackup != null,
                            onClick = { viewModel.doRestore() }
                        ) { Text("Ripristina") }
                    }
                    Text(
                        "Backup = dump cifrato (AES-GCM con la tua DB-key) del DB locale " +
                            "su Blossom. Ripristino = wholesale replace. " +
                            "Cross-device per login a chiave; same-device per signer remoti.",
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
                                "Backup automatico all'apertura",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                "Se l'ultimo backup ha più di 24 ore, ne lancia uno nuovo in background",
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
                            "${fmtBytes(usage.usedBytes)} di ${fmtBytes(usage.quotaBytes)} usati",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Piano: ${usage.tier}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            "Storage cifrato per i file del Drive e gli allegati.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { showBlossomPlanModal = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Aumenta spazio")
                    }
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = { showStorageCleanupModal = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Libera spazio")
                    }
                }
            }
            item {
                Column(Modifier.padding(top = 12.dp)) {
                    Text("Scadenza allegati chat", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "Gli allegati inviati/ricevuti in chat compaiono nel Drive in /allegati e vengono rimossi dopo questo periodo. I file caricati nel Drive non scadono mai.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(90 to "90 gg", 180 to "180 gg", 360 to "360 gg", 0 to "Mai").forEach { (days, label) ->
                            FilterChip(
                                selected = attachmentRetentionDays == days,
                                onClick = { viewModel.setAttachmentRetentionDays(days) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
            }

            // ── Sezione Media ───────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader("Media", Icons.Default.PermMedia)
            }
            item {
                val uploadServer by viewModel.uploadServer.collectAsState()
                var serverInput by remember(uploadServer) { mutableStateOf(uploadServer) }
                var serverError by remember { mutableStateOf<String?>(null) }
                Column {
                    OutlinedTextField(
                        value = serverInput,
                        onValueChange = { serverInput = it; serverError = null },
                        label = { Text("Server upload NIP-96 (https://...)") },
                        isError = serverError != null,
                        supportingText = serverError?.let { { Text(it) } },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val url = serverInput.trim()
                                if (!url.startsWith("https://")) {
                                    serverError = "L'URL deve iniziare con https://"
                                } else {
                                    viewModel.setUploadServer(url)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Salva") }
                        OutlinedButton(
                            onClick = { viewModel.resetUploadServer() },
                            modifier = Modifier.weight(1f)
                        ) { Text("Ripristina") }
                    }
                    Text(
                        "Media pubblici in chiaro (foto gruppo, avatar).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                val blossomServer by viewModel.blossomServer.collectAsState()
                var blossomInput by remember(blossomServer) { mutableStateOf(blossomServer) }
                var blossomError by remember { mutableStateOf<String?>(null) }
                Column {
                    OutlinedTextField(
                        value = blossomInput,
                        onValueChange = { blossomInput = it; blossomError = null },
                        label = { Text("Server Blossom (https://...)") },
                        isError = blossomError != null,
                        supportingText = blossomError?.let { { Text(it) } },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val url = blossomInput.trim()
                                if (!url.startsWith("https://")) {
                                    blossomError = "L'URL deve iniziare con https://"
                                } else {
                                    viewModel.setBlossomServer(url)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Salva") }
                        OutlinedButton(
                            onClick = { viewModel.resetBlossomServer() },
                            modifier = Modifier.weight(1f)
                        ) { Text("Ripristina") }
                    }
                    Text(
                        "Media CIFRATI E2E delle chat (il server vede solo ciphertext).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // ── Sezione Aspetto ─────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader("Aspetto", Icons.Default.Palette)
            }
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(
                            "Tema",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = themePreference == ThemePreference.SYSTEM,
                                onClick = { viewModel.setTheme(ThemePreference.SYSTEM) },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3)
                            ) { Text("Sistema") }
                            SegmentedButton(
                                selected = themePreference == ThemePreference.LIGHT,
                                onClick = { viewModel.setTheme(ThemePreference.LIGHT) },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3)
                            ) { Text("Chiaro") }
                            SegmentedButton(
                                selected = themePreference == ThemePreference.DARK,
                                onClick = { viewModel.setTheme(ThemePreference.DARK) },
                                shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3)
                            ) { Text("Scuro") }
                        }
                    }
                }
            }

            // ── Sezione Chiamate ────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader("Chiamate", Icons.Default.Call)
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
                            title = "Ricevi e avvia chiamate",
                            description = if (callSettings.callsEnabled)
                                "Voce e video sono attivi su questa identita'."
                            else
                                "Nessuno puo' farti squillare, e non compare il pulsante per chiamare.",
                            checked = callSettings.callsEnabled,
                            onCheckedChange = { viewModel.setCallsEnabled(it) },
                        )
                        SettingToggleRow(
                            title = "Videochiamate",
                            description = if (callSettings.videoCallsEnabled)
                                "La fotocamera viene chiesta solo al momento della videochiamata."
                            else
                                "Una videochiamata in arrivo viene gestita come vocale.",
                            checked = callSettings.videoCallsEnabled,
                            onCheckedChange = { viewModel.setVideoCallsEnabled(it) },
                            enabled = callSettings.callsEnabled,
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // Non esiste "nessuno": quello e' gia' spegnere le chiamate, e
                        // due interruttori per lo stesso stato mentono all'utente.
                        SettingToggleRow(
                            title = "Solo dai contatti salvati",
                            description = if (callSettings.allowFrom == CallsAllowFrom.CONTACTS)
                                "Chi non e' in rubrica non ti fa squillare, e non riceve un rifiuto."
                            else
                                "Chiunque conosca la tua chiave puo' farti squillare.",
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
                            "Chiamare qualcuno gli rivela il tuo indirizzo di rete, anche quello locale, " +
                                "a meno che la chiamata non passi da un relay."
                        )
                        // Le due opzioni qui sotto NON proteggono se un relay non
                        // esiste: senza, la chiamata parte comunque in diretta.
                        // Mostrarle accese sarebbe una promessa che non manteniamo —
                        // e' l'errore gia' corretto sul web, non lo si ripete qui.
                        val senzaRelay = relayDisponibile == false
                        SettingToggleRow(
                            title = "Nascondilo a chi non e' in rubrica",
                            description = when {
                                senzaRelay -> "Nessun relay disponibile: tutte le chiamate sono dirette."
                                callSettings.relayStrangers || callSettings.forceRelay ->
                                    "Con i contatti salvati resta la connessione diretta, piu' veloce."
                                else -> "Tutte le chiamate sono dirette."
                            },
                            checked = !senzaRelay && (callSettings.relayStrangers || callSettings.forceRelay),
                            onCheckedChange = { viewModel.setCallsRelayStrangers(it) },
                            enabled = callSettings.callsEnabled && !callSettings.forceRelay && !senzaRelay,
                            exposes = callSettings.callsEnabled &&
                                (senzaRelay || (!callSettings.forceRelay && !callSettings.relayStrangers)),
                        )
                        SettingToggleRow(
                            title = "Nascondilo sempre",
                            description = if (callSettings.forceRelay)
                                "Anche con i contatti salvati. Connessione un po' piu' lenta."
                            else
                                "Con i contatti salvati la connessione resta diretta.",
                            checked = callSettings.forceRelay,
                            onCheckedChange = { viewModel.setCallsForceRelay(it) },
                            enabled = callSettings.callsEnabled && !senzaRelay,
                        )
                        if (senzaRelay) {
                            Text(
                                "Richiede il piano Chiamate, oppure un tuo server TURN.",
                                style = MaterialTheme.typography.bodySmall,
                                color = PostureColors.bar(),
                            )
                        }
                    }
                }
            }

            // ── Sezione Privacy ─────────────────────────────────────
            item {
                Spacer(Modifier.height(8.dp))
                SettingsSectionHeader("Privacy", Icons.Default.Lock)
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
                            title = "Mostra avatar dei profili",
                            description = if (showExternalAvatars)
                                "Il server che ospita l'immagine vede il tuo indirizzo di rete."
                            else
                                "Nessun server esterno viene contattato per le immagini.",
                            checked = showExternalAvatars,
                            onCheckedChange = { viewModel.setShowExternalAvatars(it) },
                            exposes = showExternalAvatars,
                        )
                        // Parità col web: preview dell'ultimo messaggio sotto il nome nella
                        // lista chat. Di default ON; chi vuole più privacy lo disattiva
                        // (es. chat visibile a qualcuno alle spalle).
                        SettingToggleRow(
                            title = "Anteprima dei messaggi in elenco",
                            description = if (showConversationPreview)
                                "Chi guarda lo schermo legge l'ultimo messaggio senza aprire la chat."
                            else
                                "La lista mostra solo l'orario.",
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
                            title = "Cerca profili sui relay altrui",
                            description = if (relayDiscovery)
                                "Flectos contatta anche i relay annunciati dagli altri utenti."
                            else
                                "Flectos usa solo i relay che conosci già.",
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
                                    "Sincronizza i blocchi tra dispositivi",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    "Disabilitato per default: pubblica una lista CIFRATA (NIP-51) dei tuoi blocchi sui relay, leggibile solo da te",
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
                                    "Sincronizza la rubrica tra dispositivi",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    "Disabilitato per default: pubblica una rubrica CIFRATA (NIP-51) sui relay, leggibile solo da te. Non usa una contact list pubblica",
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
                                    "Sincronizza i soprannomi tra dispositivi",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    "Disabilitato per default: pubblica una mappa CIFRATA (NIP-78) dei tuoi soprannomi sui relay, leggibile solo da te.",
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
                                        "Blocco biometrico",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        "Richiede impronta digitale all'avvio (crittograficamente vincolato)",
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
                                                    biometricOpError = "Errore: ${e.message}"
                                                    return@launch
                                                }
                                                showSettingsBiometricPrompt(
                                                    context = context,
                                                    cipher = cipher,
                                                    title = "Abilita blocco biometrico",
                                                    onSuccess = { viewModel.completeBiometricEnable(it) },
                                                    onError = { biometricOpError = it }
                                                )
                                            } else {
                                                val cipher = runCatching {
                                                    viewModel.prepareDisableBiometric()
                                                }.getOrElse { e ->
                                                    biometricOpError = "Errore: ${e.message}"
                                                    return@launch
                                                }
                                                if (cipher == null) {
                                                    viewModel.forceDisableBiometric()
                                                    return@launch
                                                }
                                                showSettingsBiometricPrompt(
                                                    context = context,
                                                    cipher = cipher,
                                                    title = "Disabilita blocco biometrico",
                                                    onSuccess = { viewModel.completeDisableBiometric(it) },
                                                    onError = { biometricOpError = it }
                                                )
                                            }
                                        }
                                    }
                                )
                            }
                            biometricOpError?.let { error ->
                                Text(
                                    error,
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
                SettingsSectionHeader("Account", Icons.Default.ManageAccounts)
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
                                if (viewModel.switchAccount(acc.pubkeyHex)) {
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
                            if (isActive) Text("✓ attivo", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            item {
                OutlinedButton(
                    onClick = onAddAccount,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Aggiungi account") }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { showLogoutDialog = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Logout") }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showCrashLog && lastCrash != null) {
        AlertDialog(
            onDismissRequest = { showCrashLog = false },
            title = { Text("Ultimo crash") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                    item {
                        Text(
                            "Salvato nello spazio privato dell'app. I messaggi delle " +
                                "eccezioni sono omessi: possono contenere frammenti dei " +
                                "tuoi dati.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(lastCrash, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    // Marcato sensibile e auto-cancellato, come la nsec in
                    // LoginScreen: e' un diagnostico di un'app di messaggistica
                    // cifrata, non un testo qualsiasi, e restava negli appunti a
                    // disposizione di chiunque li legga.
                    val clip = ClipData.newPlainText("Crash Flectos", lastCrash).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            description.extras = PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        }
                    }
                    clipboard.setPrimaryClip(clip)
                    scope.launch {
                        delay(30_000)
                        clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                    }
                    showCrashLog = false
                }) { Text("Copia tutto") }
            },
            dismissButton = {
                TextButton(onClick = {
                    com.flectos.CrashLog.clear(context)
                    showCrashLog = false
                }) { Text("Cancella") }
            }
        )
    }

    if (showRelayLog) {
        val fmt = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()) }
        AlertDialog(
            onDismissRequest = { showRelayLog = false },
            title = { Text("Diagnostica connessioni") },
            text = {
                if (relayLog.isEmpty()) {
                    Text("Nessun evento registrato. Il diario si riempie mentre l'app è in uso.")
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
                    clipboard.setPrimaryClip(ClipData.newPlainText("Diagnostica relay", viewModel.relayLogAsText()))
                    showRelayLog = false
                }) { Text("Copia tutto") }
            },
            dismissButton = {
                TextButton(onClick = { showRelayLog = false }) { Text("Chiudi") }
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

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("Logout") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Questa operazione:", style = MaterialTheme.typography.bodyMedium)
                    Text("• Rimuove la chiave privata dal dispositivo")
                    Text("• Elimina tutti i messaggi locali")
                    Text("• Chiude tutte le connessioni ai relay")
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Assicurati di aver salvato la tua nsec.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutDialog = false
                    viewModel.logout(onLogout)
                }) { Text("Logout", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) { Text("Annulla") }
            }
        )
    }
}

// ─── Header di sezione (stile mockup: icona + maiuscoletto spaziato in primary) ─
@Composable
private fun SettingsSectionHeader(title: String, icon: ImageVector) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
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
