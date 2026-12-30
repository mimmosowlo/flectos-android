package com.flectos.ui.nip05

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.domain.model.FLECTOS_SERVICE_NPUB
import com.flectos.domain.model.Nip05PolicySource
import com.flectos.domain.model.Tier
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.res.stringResource
import com.flectos.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Nip05Screen(
    onBack: () -> Unit,
    viewModel: Nip05ViewModel = hiltViewModel(),
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.nip05_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            when (ui.phase) {
                RegPhase.FORM, RegPhase.RESERVING -> {
                    MyNamesSection(ui, viewModel)
                    Spacer(Modifier.height(16.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.nip05_register_new),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(12.dp))
                    RegistrationForm(ui, viewModel)
                    Spacer(Modifier.height(20.dp))
                    HowItWorksSection()
                }
                RegPhase.INVOICE -> InvoiceSection(ui) { msg ->
                    scope.launch { snackbarHostState.showSnackbar(msg) }
                }
                RegPhase.ACTIVATED -> ActivatedSection(ui, onDone = onBack, onAnother = viewModel::startOver)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RegistrationForm(ui: Nip05UiState, viewModel: Nip05ViewModel) {
    Text(
        stringResource(R.string.nip05_choose_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(16.dp))

    OutlinedTextField(
        value = ui.name,
        onValueChange = viewModel::onNameChange,
        label = { Text(stringResource(R.string.nip05_name_label)) },
        singleLine = true,
        isError = ui.nameError != null || ui.availability == Availability.TAKEN,
        trailingIcon = {
            when (ui.availability) {
                Availability.CHECKING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Availability.AVAILABLE -> Icon(
                    Icons.Filled.Check,
                    stringResource(R.string.nip05_available),
                    tint = MaterialTheme.colorScheme.primary
                )
                Availability.TAKEN -> Icon(
                    Icons.Filled.Close,
                    stringResource(R.string.nip05_unavailable),
                    tint = MaterialTheme.colorScheme.error
                )
                Availability.IDLE -> {}
            }
        },
        supportingText = {
            val msg: String? = ui.nameError?.let {
                stringResource(it.messageRes, it.argomento ?: 0)
            } ?: when (ui.availability) {
                Availability.CHECKING -> stringResource(R.string.nip05_checking)
                Availability.AVAILABLE ->
                    stringResource(R.string.nip05_available_long, ui.name)
                Availability.TAKEN -> stringResource(R.string.nip05_taken)
                Availability.IDLE -> null
            }
            if (msg != null) {
                val color = when {
                    ui.nameError != null || ui.availability == Availability.TAKEN -> MaterialTheme.colorScheme.error
                    ui.availability == Availability.AVAILABLE -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(msg, color = color)
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )

    Spacer(Modifier.height(20.dp))
    Text(
        stringResource(R.string.nip05_duration),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold
    )
    Spacer(Modifier.height(8.dp))
    if (ui.policy.source != Nip05PolicySource.NETWORK) {
        Text(stringResource(R.string.nip05_policy_fallback, ui.policy.policy.version), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = viewModel::refreshPolicy) { Text(stringResource(R.string.nip05_policy_refresh)) }
    }
    ui.policy.policy.knownTiers.forEach { tier ->
        TierOption(tier = tier, priceSat = ui.policy.policy.priceFor(tier) ?: 0L, selected = ui.tier == tier, onClick = { viewModel.selectTier(tier) })
        Spacer(Modifier.height(8.dp))
    }

    if (ui.actionError != null) {
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(ui.actionError.messaggio, ui.actionError.dettaglio.orEmpty()),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall
        )
    }

    Spacer(Modifier.height(16.dp))
    val reserving = ui.phase == RegPhase.RESERVING
    Button(
        onClick = viewModel::reserve,
        enabled = !reserving && viewModel.canReserve(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (reserving) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.nip05_creating_invoice))
        } else {
            Text(stringResource(R.string.nip05_register_amount, ui.policy.policy.priceFor(ui.tier) ?: 0L))
        }
    }
}

@Composable
private fun TierOption(tier: Tier, priceSat: Long, selected: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Column(Modifier.weight(1f)) {
                Text(stringResource(tier.labelRes), fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(tier.hintRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(stringResource(R.string.sat_amount, priceSat), fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun InvoiceSection(ui: Nip05UiState, onMessage: (String) -> Unit) = Column(modifier = Modifier.fillMaxWidth()) {
    val context = LocalContext.current
    val stringResources = LocalResources.current
    val payment = ui.invoicePayment
    val bolt11 = payment?.bolt11
    val amount = ui.invoiceAmountSat
    var copied by remember { mutableStateOf(false) }

    Text("${ui.invoiceName}@flectos.com", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(4.dp))
    Text(
        stringResource(R.string.nip05_pay_amount, amount.toInt()),
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(16.dp))

    if (bolt11 != null) {
        var qr by remember(bolt11) { mutableStateOf<Bitmap?>(null) }
        LaunchedQr(bolt11) { qr = it }
        if (qr != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(240.dp)
                    .background(Color.White, RoundedCornerShape(12.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                    .padding(8.dp),
            ) {
                Image(bitmap = qr!!.asImageBitmap(), contentDescription = stringResource(R.string.nip05_qr_content_description), modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(16.dp))
        }

        Button(
            onClick = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("lightning:$bolt11")))
                }.onFailure {
                    onMessage(stringResources.getString(R.string.nip05_no_wallet))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.settings_open_in_wallet)) }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("invoice", bolt11))
                copied = true
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                if (copied) stringResource(R.string.nip05_invoice_copied)
                else stringResource(R.string.settings_copy_invoice)
            )
        }
        if (copied) {
            LaunchedEffect(Unit) { delay(2000); copied = false }
        }
    } else {
        Text(
            stringResource(R.string.nip05_invoice_unavailable),
            color = MaterialTheme.colorScheme.error,
        )
    }

    Spacer(Modifier.height(20.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.size(10.dp))
        Text(
            stringResource(R.string.settings_waiting_payment),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ActivatedSection(ui: Nip05UiState, onDone: () -> Unit, onAnother: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(24.dp))
        Icon(
            Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.nip05_activated, ui.invoiceName),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.nip05_activated_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.common_done))
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onAnother, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.nip05_register_new))
        }
    }
}

/** Sezione espandibile "Come funziona e termini" (anti-phishing: npub servizio). */
@Composable
private fun HowItWorksSection() {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.nip05_how_it_works), modifier = Modifier.weight(1f))
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
            )
        }
        if (expanded) {
            Column(Modifier.padding(horizontal = 4.dp)) {
                Bullet(stringResource(R.string.nip05_help_identifier))
                Bullet(stringResource(R.string.nip05_help_spam))
                Bullet(stringResource(R.string.nip05_help_duration))
                Bullet(stringResource(R.string.nip05_help_revoke))
                Bullet(stringResource(R.string.nip05_help_privacy))
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.nip05_help_reminders),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    FLECTOS_SERVICE_NPUB,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.nip05_help_beware),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Bullet(text: String) {
    Row(Modifier.padding(vertical = 2.dp)) {
        Text("•  ", style = MaterialTheme.typography.bodySmall)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Genera il QR del bolt11 fuori dal main thread e lo consegna via [onReady]. */
@Composable
private fun LaunchedQr(bolt11: String, onReady: (Bitmap?) -> Unit) {
    LaunchedEffect(bolt11) {
        onReady(withContext(Dispatchers.Default) { generateQrBitmap("lightning:$bolt11") })
    }
}

/** Bitmap QR — sfondo bianco, moduli neri (stesso pattern di SettingsScreen). */
private fun generateQrBitmap(content: String, size: Int = 640): Bitmap? = try {
    val hints = mapOf(EncodeHintType.MARGIN to 2)
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
    Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565).also { bmp ->
        for (x in 0 until size) for (y in 0 until size) {
            bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    }
} catch (e: Exception) {
    null
}
