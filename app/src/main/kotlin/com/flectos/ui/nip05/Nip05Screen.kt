package com.flectos.ui.nip05

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.domain.model.FLECTOS_SERVICE_NPUB
import com.flectos.domain.model.TIERS
import com.flectos.domain.model.Tier
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Nip05Screen(
    onBack: () -> Unit,
    viewModel: Nip05ViewModel = hiltViewModel(),
) {
    val ui by viewModel.ui.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Il mio NIP-05") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Indietro")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            when (ui.phase) {
                RegPhase.FORM, RegPhase.RESERVING -> {
                    MyNamesSection(ui, viewModel)
                    Spacer(Modifier.height(16.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(16.dp))
                    Text("Registra un nuovo nome", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(12.dp))
                    RegistrationForm(ui, viewModel)
                    Spacer(Modifier.height(20.dp))
                    HowItWorksSection()
                }
                RegPhase.INVOICE -> InvoiceSection(ui)
                RegPhase.ACTIVATED -> ActivatedSection(ui, onDone = onBack, onAnother = viewModel::startOver)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RegistrationForm(ui: Nip05UiState, viewModel: Nip05ViewModel) {
    Text(
        "Scegli un indirizzo @flectos.com verificabile da qualsiasi client Nostr. " +
            "Il pagamento in sat serve solo da freno allo spam.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(16.dp))

    OutlinedTextField(
        value = ui.name,
        onValueChange = viewModel::onNameChange,
        label = { Text("Nome") },
        singleLine = true,
        isError = ui.nameError != null || ui.availability == Availability.TAKEN,
        trailingIcon = {
            when (ui.availability) {
                Availability.CHECKING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Availability.AVAILABLE -> Icon(Icons.Filled.Check, "Disponibile", tint = MaterialTheme.colorScheme.primary)
                Availability.TAKEN -> Icon(Icons.Filled.Close, "Non disponibile", tint = MaterialTheme.colorScheme.error)
                Availability.IDLE -> {}
            }
        },
        supportingText = {
            val msg: String? = ui.nameError ?: when (ui.availability) {
                Availability.CHECKING -> "Controllo disponibilità…"
                Availability.AVAILABLE -> "${ui.name}@flectos.com · disponibile"
                Availability.TAKEN -> "Già in uso, prova un altro nome."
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
    Text("Durata", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(8.dp))
    TIERS.forEach { tier ->
        TierOption(tier = tier, selected = ui.tier == tier, onClick = { viewModel.selectTier(tier) })
        Spacer(Modifier.height(8.dp))
    }

    if (ui.actionError != null) {
        Spacer(Modifier.height(8.dp))
        Text(ui.actionError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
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
            Text("Creo l'invoice…")
        } else {
            Text("Registra · ${ui.tier.priceSat} sat")
        }
    }
}

@Composable
private fun TierOption(tier: Tier, selected: Boolean, onClick: () -> Unit) {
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
                Text(tier.label, fontWeight = FontWeight.SemiBold)
                Text(tier.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("${tier.priceSat} sat", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun InvoiceSection(ui: Nip05UiState) = Column(modifier = Modifier.fillMaxWidth()) {
    val context = LocalContext.current
    val payment = ui.invoicePayment
    val bolt11 = payment?.bolt11
    val amount = ui.invoiceAmountSat
    var copied by remember { mutableStateOf(false) }

    Text("${ui.invoiceName}@flectos.com", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(4.dp))
    Text("Paga $amount sat per attivarlo.", color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                Image(bitmap = qr!!.asImageBitmap(), contentDescription = "QR dell'invoice Lightning", modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.height(16.dp))
        }

        Button(
            onClick = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("lightning:$bolt11")))
                }.onFailure {
                    Toast.makeText(context, "Nessun wallet Lightning installato", Toast.LENGTH_SHORT).show()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Apri nel wallet") }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("invoice", bolt11))
                copied = true
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (copied) "✓ Invoice copiata" else "Copia invoice") }
        if (copied) {
            LaunchedEffect(Unit) { delay(2000); copied = false }
        }
    } else {
        Text(
            "Invoice non disponibile. Riprova più tardi.",
            color = MaterialTheme.colorScheme.error,
        )
    }

    Spacer(Modifier.height(20.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.size(10.dp))
        Text("In attesa del pagamento…", color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        Text("${ui.invoiceName}@flectos.com è attivo!", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(
            "È già verificabile da qualsiasi client Nostr.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Fine") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onAnother, modifier = Modifier.fillMaxWidth()) { Text("Registra un altro nome") }
    }
}

/** Sezione espandibile "Come funziona e termini" (anti-phishing: npub servizio). */
@Composable
private fun HowItWorksSection() {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
            Text("Come funziona e termini", modifier = Modifier.weight(1f))
            Text(if (expanded) "▲" else "▼")
        }
        if (expanded) {
            Column(Modifier.padding(horizontal = 4.dp)) {
                Bullet("È un identificativo @flectos.com verificabile da qualsiasi client Nostr; non è un account, la tua chiave resta tua.")
                Bullet("Il pagamento in sat è un freno allo spam: non è rimborsabile.")
                Bullet("Ogni nome ha una durata (1 o 5 anni, oppure a vita); prima della scadenza ricevi un promemoria via messaggio cifrato.")
                Bullet("Puoi revocare un nome e ripristinarlo gratis entro 7 giorni; dopo torna libero per tutti.")
                Bullet("Privacy: nessuna email, nessun dato personale.")
                Spacer(Modifier.height(8.dp))
                Text(
                    "I promemoria arrivano SOLO dall'account di servizio Flectos:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    FLECTOS_SERVICE_NPUB,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Diffida di messaggi simili da altri mittenti.",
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
