package com.flectos.ui.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.R
import com.flectos.domain.crypto.AmberSignerUtil
import com.flectos.ui.theme.BrandGradientButton
import com.flectos.ui.theme.FlectosLogoChip
import com.flectos.ui.theme.FlectosMotion
import com.flectos.ui.theme.LocalFlectosDark
import com.flectos.ui.theme.LocalReducedMotion
import com.flectos.ui.theme.obsidianAmbientGlow
import com.flectos.util.copiaSegretoNegliAppunti
import android.util.Log
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun LoginScreen(
    onLoginSuccess: () -> Unit,
    viewModel: LoginViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val keyboardController = LocalSoftwareKeyboardController.current
    val context = LocalContext.current

    val nsecState = rememberTextFieldState()
    var nsecVisible by remember { mutableStateOf(false) }
    var showImportField by rememberSaveable { mutableStateOf(false) }
    var showRemoteSigner by rememberSaveable { mutableStateOf(false) }

    val amberInstalled = remember { AmberSignerUtil.isAmberInstalled(context) }

    val amberLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.onAmberResult(result.data)
        } else {
            viewModel.clearError()
        }
    }

    // Apre il browser per auth_url NIP-46 (approvazione interattiva del signer).
    //
    // Il controllo di schema c'è già a monte, in Nip46SignerManager; è ripetuto
    // qui perché questo è il punto in cui si lancia un intent verso il resto del
    // sistema, e una difesa che vive solo in un altro file si perde alla prima
    // rifattorizzazione. Il `catch` vuoto di prima nascondeva anche i rifiuti.
    LaunchedEffect(Unit) {
        viewModel.authUrlEvent.collect { url ->
            if (!url.startsWith("https://", ignoreCase = true)) {
                Log.w("LoginScreen", "auth_url con schema non consentito, non aperto")
                return@collect
            }
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                .onFailure { Log.w("LoginScreen", "Apertura auth_url fallita: ${it.message}") }
        }
    }

    LaunchedEffect(uiState) {
        when (val state = uiState) {
            is LoginUiState.Success           -> onLoginSuccess()
            is LoginUiState.LaunchAmberIntent -> amberLauncher.launch(state.intent)
            else                              -> Unit
        }
    }

    // ── Schermata di backup chiave ─────────────────────────────────────────────
    if (uiState is LoginUiState.ShowNewIdentity) {
        val state = uiState as LoginUiState.ShowNewIdentity
        NewIdentityBackupScreen(
            nsec = state.nsec,
            context = context,
            onConfirm = { viewModel.confirmIdentitySaved() },
            onBack = { viewModel.cancelNewIdentity() },
        )
        return
    }

    // ── Schermata di login normale ─────────────────────────────────────────────
    val reducedMotion = LocalReducedMotion.current
    val expandEnter = if (reducedMotion) EnterTransition.None
    else expandVertically(tween(FlectosMotion.MediumMs, easing = FlectosMotion.OutExpo)) + fadeIn(tween(200))
    val shrinkExit = if (reducedMotion) ExitTransition.None
    else shrinkVertically(tween(180)) + fadeOut(tween(140))

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .obsidianAmbientGlow(LocalFlectosDark.current, centerYFraction = 0.22f)
            .systemBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            FlectosLogoChip(size = 72.dp, corner = 22.dp)
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.auth_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )

            // Onboarding: spiega a chi non conosce Nostr come funziona l'accesso.
            LoginHelp()

            Spacer(modifier = Modifier.height(24.dp))

            BrandGradientButton(
                onClick = { viewModel.generateNewKeys() },
                modifier = Modifier.fillMaxWidth(),
                enabled = uiState !is LoginUiState.Loading
            ) {
                Text(stringResource(R.string.auth_generate_new))
            }

            if (viewModel.isPasskeySupported) {
                FilledTonalButton(
                    onClick = {
                        context.findLoginActivity()?.let { viewModel.loginWithPasskey(it) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = uiState !is LoginUiState.Loading
                ) {
                    Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.auth_passkey_login))
                }
            }

            OutlinedButton(
                onClick = { showImportField = !showImportField },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (showImportField) stringResource(R.string.common_cancel)
                    else stringResource(R.string.auth_import_toggle)
                )
            }

            AnimatedVisibility(
                visible = showImportField,
                enter = expandEnter,
                exit = shrinkExit,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedSecureTextField(
                        state = nsecState,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.auth_import_label)) },
                        textObfuscationMode = if (nsecVisible)
                            TextObfuscationMode.Visible
                        else
                            TextObfuscationMode.Hidden,
                        trailingIcon = {
                            IconButton(onClick = { nsecVisible = !nsecVisible }) {
                                Icon(
                                    imageVector = if (nsecVisible)
                                        Icons.Default.VisibilityOff
                                    else
                                        Icons.Default.Visibility,
                                    contentDescription = if (nsecVisible)
                                        stringResource(R.string.auth_key_hide)
                                    else
                                        stringResource(R.string.auth_key_show)
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
                        onKeyboardAction = {
                            keyboardController?.hide()
                            val nsec = nsecState.text.toString()
                            if (nsec.isNotBlank()) viewModel.importKey(nsec)
                        },
                    )
                    BrandGradientButton(
                        onClick = {
                            keyboardController?.hide()
                            viewModel.importKey(nsecState.text.toString())
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = nsecState.text.isNotBlank() && uiState !is LoginUiState.Loading
                    ) {
                        Text(stringResource(R.string.common_sign_in))
                    }
                }
            }

            if (amberInstalled) {
                OutlinedButton(
                    onClick = { viewModel.requestAmberLogin() },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = uiState !is LoginUiState.Loading
                ) {
                    Text(stringResource(R.string.auth_amber))
                }
            }

            // ── Signer remoto NIP-46 ───────────────────────────────────────────
            OutlinedButton(
                onClick = { showRemoteSigner = !showRemoteSigner },
                modifier = Modifier.fillMaxWidth(),
                enabled = uiState !is LoginUiState.Loading
            ) {
                Text(
                    if (showRemoteSigner) stringResource(R.string.auth_remote_hide)
                    else stringResource(R.string.auth_remote_show)
                )
            }

            AnimatedVisibility(
                visible = showRemoteSigner,
                enter = expandEnter,
                exit = shrinkExit,
            ) {
                RemoteSignerPanel(
                    uiState = uiState,
                    onConnectBunker = { viewModel.connectBunker(it) },
                    onStartNostrConnect = { viewModel.startNostrConnect() },
                    onCancelNostrConnect = { viewModel.clearError() }
                )
            }

            if (uiState is LoginUiState.Error) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Warning, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource((uiState as LoginUiState.Error).messageRes),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            if (uiState is LoginUiState.Loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    Text(
                        stringResource(R.string.auth_signing_in),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                }
            }
        }
    }
}

// ── Remote signer panel ───────────────────────────────────────────────────────

@Composable
internal fun RemoteSignerPanel(
    uiState: LoginUiState,
    onConnectBunker: (String) -> Unit,
    onStartNostrConnect: () -> Unit,
    onCancelNostrConnect: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("bunker://", "nostrconnect://")
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(R.string.auth_remote_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            PrimaryTabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { i, title ->
                    Tab(selected = selectedTab == i, onClick = { selectedTab = i },
                        text = { Text(title, style = MaterialTheme.typography.labelMedium) })
                }
            }

            when (selectedTab) {
                0 -> BunkerTab(
                    uiState = uiState,
                    onConnect = onConnectBunker
                )
                1 -> NostrConnectTab(
                    uiState = uiState,
                    context = context,
                    scope = scope,
                    onStart = onStartNostrConnect,
                    onCancel = onCancelNostrConnect
                )
            }
        }
    }
}

@Composable
private fun BunkerTab(
    uiState: LoginUiState,
    onConnect: (String) -> Unit
) {
    var input by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.auth_bunker_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("bunker://...") },
            singleLine = true,
            placeholder = { Text("bunker://abc123...?relay=wss://...") }
        )
        Button(
            onClick = { if (input.isNotBlank()) onConnect(input.trim()) },
            modifier = Modifier.fillMaxWidth(),
            enabled = input.isNotBlank() && uiState !is LoginUiState.Loading
        ) { Text(stringResource(R.string.auth_bunker_connect)) }
    }
}

@Composable
private fun NostrConnectTab(
    uiState: LoginUiState,
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    onStart: () -> Unit,
    onCancel: () -> Unit
) {
    val ncUri = (uiState as? LoginUiState.NostrConnectUri)?.uri
    var copiedFeedback by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(R.string.auth_nostrconnect_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (ncUri == null) {
            Button(
                onClick = onStart,
                modifier = Modifier.fillMaxWidth(),
                enabled = uiState !is LoginUiState.Loading
            ) { Text(stringResource(R.string.auth_nostrconnect_generate)) }
        } else {
            // QR code generato fuori dal Main thread (A-UX-8)
            val qrBitmap by produceState<android.graphics.Bitmap?>(initialValue = null, key1 = ncUri) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    generateQrBitmap(ncUri, 512)
                }
            }
            val bmp = qrBitmap
            if (bmp != null) {
                Surface(
                    color = androidx.compose.ui.graphics.Color.White,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = stringResource(R.string.auth_nostrconnect_qr),
                        modifier = Modifier
                            .padding(8.dp)
                            .size(200.dp)
                    )
                }
            }

            Text(
                stringResource(R.string.auth_waiting_signer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )

            // Copia codice
            Button(
                onClick = {
                    // FL-52: il codice di pairing contiene il `secret`: stessa
                    // protezione della nsec (clip sensibile su Android 13+, svuotamento
                    // automatico), non un newPlainText nudo.
                    copiaSegretoNegliAppunti(context, "nostrconnect", ncUri)
                    copiedFeedback = true
                    scope.launch { delay(2000); copiedFeedback = false }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (copiedFeedback) stringResource(R.string.auth_copied)
                    else stringResource(R.string.auth_copy_code)
                )
            }

            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.common_cancel)) }
        }
    }
}

private fun generateQrBitmap(content: String, size: Int): Bitmap? = runCatching {
    val bits = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
    Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565).also { bmp ->
        for (x in 0 until size) for (y in 0 until size)
            bmp.setPixel(x, y, if (bits[x, y]) Color.BLACK else Color.WHITE)
    }
}.getOrNull()

// ──────────────────────────────────────────────────────────────────────────────

@Composable
private fun NewIdentityBackupScreen(
    nsec: String,
    context: Context,
    onConfirm: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    var copied by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = stringResource(R.string.auth_backup_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.auth_backup_warning),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = nsec,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f)
                    )
                    // FL-52: stessa funzione del codice di pairing, così le due
                    // protezioni (clip sensibile + svuotamento) non possono divergere.
                    IconButton(onClick = {
                        copiaSegretoNegliAppunti(context, "nsec", nsec)
                        copied = true
                        scope.launch { delay(2000); copied = false }
                    }) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = stringResource(R.string.auth_backup_copy)
                        )
                    }
                }
            }

            if (copied) {
                Text(
                    stringResource(R.string.auth_backup_copied),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .toggleable(
                        value = confirmed,
                        role = Role.Checkbox,
                        onValueChange = { confirmed = it },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Checkbox(
                    checked = confirmed,
                    onCheckedChange = null,
                )
                Text(
                    stringResource(R.string.auth_backup_confirm),
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            BrandGradientButton(
                onClick = onConfirm,
                modifier = Modifier.fillMaxWidth(),
                enabled = confirmed
            ) {
                Text(stringResource(R.string.auth_backup_enter))
            }

            TextButton(
                onClick = onBack,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    }
}

// ─── Onboarding: aiuto contestuale sui metodi di accesso ──────────────────────
// Equivalente nativo dell'HelpDisclosure del sito web: spiega in 1-2 frasi i
// termini Nostr a chi arriva senza saperne nulla, senza ingombrare la schermata.
@Composable
private fun LoginHelp() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reducedMotion) tween(0) else tween(200, easing = FlectosMotion.OutExpo),
        label = "login_help_chevron",
    )
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.auth_help_summary),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.graphicsLayer { rotationZ = chevronRotation },
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = if (reducedMotion) EnterTransition.None
                else expandVertically(tween(FlectosMotion.MediumMs, easing = FlectosMotion.OutExpo)) + fadeIn(tween(200)),
                exit = if (reducedMotion) ExitTransition.None
                else shrinkVertically(tween(180)) + fadeOut(tween(140)),
            ) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HelpRow(
                        stringResource(R.string.auth_help_identity_title),
                        stringResource(R.string.auth_help_identity_body)
                    )
                    HelpRow(
                        stringResource(R.string.auth_help_generate_title),
                        stringResource(R.string.auth_help_generate_body)
                    )
                    HelpRow(
                        stringResource(R.string.auth_help_import_title),
                        stringResource(R.string.auth_help_import_body)
                    )
                    HelpRow(
                        stringResource(R.string.auth_help_amber_title),
                        stringResource(R.string.auth_help_amber_body)
                    )
                    HelpRow(
                        stringResource(R.string.auth_help_remote_title),
                        stringResource(R.string.auth_help_remote_body)
                    )
                    HelpRow(
                        stringResource(R.string.auth_help_passkey_title),
                        stringResource(R.string.auth_help_passkey_body)
                    )
                }
            }
        }
    }
}

@Composable
private fun HelpRow(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            body,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private tailrec fun Context.findLoginActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findLoginActivity()
    else -> null
}
