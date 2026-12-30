package com.flectos.ui.settings

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.AppRestart
import com.flectos.CrashLog
import com.flectos.R
import com.flectos.data.push.NotificationContent
import com.flectos.data.push.PushMode
import com.flectos.data.remote.RelayStatus
import com.flectos.domain.settings.PrivacyPosture
import com.flectos.ui.theme.FlectosMotion
import com.flectos.ui.theme.LocalReducedMotion
import com.flectos.util.ErroreUi
import com.flectos.util.Lingua
import com.flectos.util.copiaSegretoNegliAppunti
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import javax.crypto.Cipher

internal fun showSettingsBiometricPrompt(
    context: Context,
    cipher: Cipher,
    title: String,
    onSuccess: (Cipher) -> Unit,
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
        activity,
        executor,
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
        },
    )
    val promptInfo = BiometricPrompt.PromptInfo.Builder()
        .setTitle(title)
        .setSubtitle(context.getString(R.string.settings_biometric_subtitle))
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        .setNegativeButtonText(context.getString(R.string.common_cancel))
        .build()
    prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
}

internal fun generateQrBitmap(content: String, size: Int = 512): Bitmap? {
    return try {
        val hints = mapOf(EncodeHintType.MARGIN to 2)
        val writer = QRCodeWriter()
        val matrix = writer.encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bmp.setPixel(
                    x,
                    y,
                    if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE,
                )
            }
        }
        bmp
    } catch (_: Exception) {
        null
    }
}

internal fun formatSettingsBytes(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024L * 1024 -> "${n / 1024} KB"
    n < 1024L * 1024 * 1024 -> "%.1f MB".format(n / (1024.0 * 1024))
    else -> "%.2f GB".format(n / (1024.0 * 1024 * 1024))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onLogout: () -> Unit,
    onOpenNip05: () -> Unit = {},
    onAddAccount: () -> Unit = {},
    onOpenProfileEdit: () -> Unit = {},
    onOpenDrive: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    var selectedCategory by rememberSaveable { mutableStateOf<PrivacyPosture.SettingsCategory?>(null) }
    // Inner BackHandler takes precedence over HomeShell's tab BackHandler.
    BackHandler(enabled = selectedCategory != null) { selectedCategory = null }

    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val activePubkey by viewModel.activePubkey.collectAsStateWithLifecycle()
    val datiAccount by viewModel.datiAccount.collectAsStateWithLifecycle()
    var mostraConfermaEliminazione by remember { mutableStateOf(false) }
    val relays by viewModel.relays.collectAsStateWithLifecycle()
    val relayStatuses by viewModel.relayStatuses.collectAsStateWithLifecycle()
    val themePreference by viewModel.themePreference.collectAsStateWithLifecycle()
    var linguaScelta by remember { mutableStateOf(Lingua.corrente()) }
    val biometricEnabled by viewModel.biometricEnabled.collectAsStateWithLifecycle()
    val showExternalAvatars by viewModel.showExternalAvatars.collectAsStateWithLifecycle()
    val showConversationPreview by viewModel.showConversationPreview.collectAsStateWithLifecycle()
    val blockScreenshots by viewModel.blockScreenshots.collectAsStateWithLifecycle()
    val relayDiscovery by viewModel.relayDiscovery.collectAsStateWithLifecycle()
    val callSettings by viewModel.callSettings.collectAsStateWithLifecycle()
    val pushMode by viewModel.pushMode.collectAsStateWithLifecycle()
    val pushContent by viewModel.pushContent.collectAsStateWithLifecycle()
    val relayDisponibile by viewModel.relayDisponibile.collectAsStateWithLifecycle()
    val relaySource by viewModel.relaySource.collectAsStateWithLifecycle()
    val relayReason by viewModel.relayReason.collectAsStateWithLifecycle()
    val uploadServer by viewModel.uploadServer.collectAsStateWithLifecycle()
    val blossomServer by viewModel.blossomServer.collectAsStateWithLifecycle()
    val syncBlocks by viewModel.syncBlocks.collectAsStateWithLifecycle()
    val syncContacts by viewModel.syncContacts.collectAsStateWithLifecycle()
    val syncNicknames by viewModel.syncNicknames.collectAsStateWithLifecycle()
    val attachmentRetentionDays by viewModel.attachmentRetentionDays.collectAsStateWithLifecycle()
    val compressPhotos by viewModel.compressPhotos.collectAsStateWithLifecycle()
    val inboxEnabled by viewModel.inboxEnabled.collectAsStateWithLifecycle()
    val inboxUrl by viewModel.inboxUrl.collectAsStateWithLifecycle()
    val inboxStatus by viewModel.inboxStatus.collectAsStateWithLifecycle()
    val inboxCheckFailed by viewModel.inboxCheckFailed.collectAsStateWithLifecycle()
    val inboxRetentionDays by viewModel.inboxRetentionDays.collectAsStateWithLifecycle()
    val relayLog by viewModel.relayLog.collectAsStateWithLifecycle()
    val storageUsage by viewModel.storageUsage.collectAsStateWithLifecycle()
    val myNip05 by viewModel.myNip05.collectAsStateWithLifecycle()
    val blockedUsers by viewModel.blockedUsers.collectAsStateWithLifecycle()
    val npub = viewModel.npub

    var showInboxPlanModal by remember { mutableStateOf(false) }
    var showCallsPlanModal by remember { mutableStateOf(false) }
    var showRelayLog by remember { mutableStateOf(false) }
    var showCrashLog by remember { mutableStateOf(false) }
    var showBlossomPlanModal by remember { mutableStateOf(false) }
    var showStorageCleanupModal by remember { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showResetRelaysConfirm by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val stringResources = LocalResources.current
    val lastCrash = remember { CrashLog.read(context) }
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val scope = rememberCoroutineScope()

    val esposizioni = PrivacyPosture.list(
        PrivacyPosture.Input(
            showExternalAvatars = showExternalAvatars,
            showConversationPreview = showConversationPreview,
            relayDiscovery = relayDiscovery,
            uploadServer = uploadServer,
            ownHost = PrivacyPosture.hostOf(blossomServer).orEmpty(),
            notificationsEnabled = pushMode != PushMode.OFF,
            notificationShowsText = pushContent == NotificationContent.NAME_AND_TEXT,
            callsEnabled = callSettings.callsEnabled,
            callsAllowFrom = callSettings.allowFrom,
            callsForceRelay = callSettings.forceRelay,
            callsRelayStrangers = callSettings.relayStrangers,
            callsRelayAvailable = relayDisponibile,
        ),
    )

    LaunchedEffect(Unit) {
        viewModel.refreshRelayAvailability()
        viewModel.refreshInboxPlan()
        viewModel.refreshStorage()
        viewModel.refreshAccounts()
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshAccounts()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val relaysConnected = remember(relays, relayStatuses) {
        relays.count { relayStatuses[it] == RelayStatus.CONNECTED }
    }

    Scaffold(
        topBar = {
            // windowInsets = 0: HomeShell's outer Scaffold already reserves status bar insets.
            val currentCategory = selectedCategory
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            if (currentCategory == null) R.string.nav_settings
                            else categoryTitleRes(currentCategory),
                        ),
                    )
                },
                navigationIcon = {
                    if (currentCategory != null) {
                        IconButton(onClick = { selectedCategory = null }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.common_back),
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
                windowInsets = WindowInsets(0, 0, 0, 0),
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        val reducedMotion = LocalReducedMotion.current
        AnimatedContent(
            targetState = selectedCategory,
            transitionSpec = {
                if (reducedMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else if (targetState != null) {
                    (fadeIn(tween(200, easing = FlectosMotion.OutExpo)) +
                        slideInHorizontally(tween(220, easing = FlectosMotion.OutExpo)) { it / 8 }) togetherWith
                        (fadeOut(tween(150)) + slideOutHorizontally(tween(180)) { -it / 12 })
                } else {
                    (fadeIn(tween(200, easing = FlectosMotion.OutExpo)) +
                        slideInHorizontally(tween(220, easing = FlectosMotion.OutExpo)) { -it / 12 }) togetherWith
                        (fadeOut(tween(150)) + slideOutHorizontally(tween(180)) { it / 8 })
                }
            },
            label = "settings_category",
        ) { currentCat ->
            when (currentCat) {
                null -> SettingsHubContent(
                    padding = padding,
                    accounts = accounts,
                    activePubkey = activePubkey,
                    npub = npub,
                    myNip05 = myNip05,
                    exposures = esposizioni,
                    callsEnabled = callSettings.callsEnabled,
                    relaysConnected = relaysConnected,
                    relaysTotal = relays.size,
                    storageUsage = storageUsage,
                    onSwitchAccount = { pubkey ->
                        viewModel.switchAccount(pubkey) { AppRestart.restart(context) }
                    },
                    onAddAccount = onAddAccount,
                    onRequestLogout = { showLogoutDialog = true },
                    onOpenProfileEdit = onOpenProfileEdit,
                    onOpenNip05 = onOpenNip05,
                    onSelectCategory = { selectedCategory = it },
                )
                PrivacyPosture.SettingsCategory.PRIVACY -> PrivacySettingsContent(
                    padding = padding,
                    viewModel = viewModel,
                    scope = scope,
                    showExternalAvatars = showExternalAvatars,
                    relayDiscovery = relayDiscovery,
                    syncContacts = syncContacts,
                    syncNicknames = syncNicknames,
                    syncBlocks = syncBlocks,
                    showConversationPreview = showConversationPreview,
                    blockScreenshots = blockScreenshots,
                    biometricEnabled = biometricEnabled,
                    blockedUsers = blockedUsers,
                    datiAccount = datiAccount,
                    onRequestDeleteAccount = { mostraConfermaEliminazione = true },
                )
                PrivacyPosture.SettingsCategory.CALLS -> CallsSettingsContent(
                    padding = padding,
                    viewModel = viewModel,
                    callSettings = callSettings,
                    relayDisponibile = relayDisponibile,
                    relaySource = relaySource,
                    relayReason = relayReason,
                    onOpenCallsPlanModal = { showCallsPlanModal = true },
                )
                PrivacyPosture.SettingsCategory.NETWORK -> NetworkSettingsContent(
                    padding = padding,
                    viewModel = viewModel,
                    scope = scope,
                    clipboard = clipboard,
                    relays = relays,
                    relayStatuses = relayStatuses,
                    inboxEnabled = inboxEnabled,
                    inboxUrl = inboxUrl,
                    inboxStatus = inboxStatus,
                    inboxCheckFailed = inboxCheckFailed,
                    inboxRetentionDays = inboxRetentionDays,
                    onOpenResetRelaysConfirm = { showResetRelaysConfirm = true },
                    onOpenRelayLog = { showRelayLog = true },
                    onOpenInboxPlanModal = { showInboxPlanModal = true },
                )
                PrivacyPosture.SettingsCategory.STORAGE -> StorageSettingsContent(
                    padding = padding,
                    viewModel = viewModel,
                    storageUsage = storageUsage,
                    attachmentRetentionDays = attachmentRetentionDays,
                    compressPhotos = compressPhotos,
                    uploadServer = uploadServer,
                    blossomServer = blossomServer,
                    onOpenDrive = onOpenDrive,
                    onOpenBlossomPlanModal = { showBlossomPlanModal = true },
                    onOpenStorageCleanupModal = { showStorageCleanupModal = true },
                )
                PrivacyPosture.SettingsCategory.INFO -> AboutSettingsContent(
                    padding = padding,
                    viewModel = viewModel,
                    scope = scope,
                    clipboard = clipboard,
                    themePreference = themePreference,
                    linguaScelta = linguaScelta,
                    onLanguageChange = { linguaScelta = it },
                    npub = npub,
                    myNip05 = myNip05,
                    lastCrash = lastCrash,
                    onOpenProfileEdit = onOpenProfileEdit,
                    onOpenNip05 = onOpenNip05,
                    onOpenCrashLog = { showCrashLog = true },
                )
            }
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
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                            copiaSegretoNegliAppunti(
                                context,
                                stringResources.getString(R.string.clip_label_crash),
                                lastCrash,
                            )
                            showCrashLog = false
                        }) { Text(stringResource(R.string.settings_copy_all)) }
                        TextButton(onClick = {
                            CrashLog.clear(context)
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
            },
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
                    val reversedRelayLog = remember(relayLog) { relayLog.asReversed() }
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                        itemsIndexed(
                            reversedRelayLog,
                            key = { idx, e -> "${e.ts}_$idx" },
                            contentType = { _, _ -> "relay_log" },
                        ) { _, e ->
                            Column(Modifier.padding(vertical = 3.dp)) {
                                Text(
                                    "${fmt.format(java.util.Date(e.ts))}  ${e.url.removePrefix("wss://").take(42)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(e.msg, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    copiaSegretoNegliAppunti(
                        context,
                        stringResources.getString(R.string.clip_label_relay_log),
                        viewModel.relayLogAsText(),
                    )
                    showRelayLog = false
                }) { Text(stringResource(R.string.settings_copy_all)) }
            },
            dismissButton = {
                TextButton(onClick = { showRelayLog = false }) {
                    Text(stringResource(R.string.common_close))
                }
            },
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
        val lastBackup by viewModel.lastBackup.collectAsStateWithLifecycle()
        LaunchedEffect(showLogoutDialog) {
            if (lastBackup == null) viewModel.refreshLastBackup()
        }
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text(stringResource(R.string.settings_sign_out)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.settings_sign_out_intro),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(stringResource(R.string.settings_sign_out_removes_key))
                    Text(stringResource(R.string.settings_sign_out_deletes_messages))
                    Text(stringResource(R.string.settings_sign_out_closes_relays))
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.settings_sign_out_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (lastBackup == null) {
                        Spacer(Modifier.height(4.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(R.string.settings_sign_out_no_backup),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutDialog = false
                    viewModel.logout(onLogout)
                }) {
                    Text(
                        stringResource(R.string.settings_sign_out),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}
