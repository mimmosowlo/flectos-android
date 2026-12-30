package com.flectos.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import com.flectos.R

// Pezzi UI condivisi dai flussi d'acquisto (Inbox, Storage): stato di caricamento,
// errore, successo, e il pannello invoice Lightning (QR + apri-nel-wallet + copia +
// attesa pagamento). Evitano duplicazione tra i vari modal.

@Composable
fun PurchaseLoading() {
    Row(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(strokeWidth = 2.dp)
    }
}

@Composable
fun PurchaseError(@StringRes messageRes: Int, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Text(
        stringResource(R.string.settings_purchase_failed),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold
    )
    Spacer(Modifier.height(6.dp))
    Text(
        stringResource(messageRes),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error
    )
    Spacer(Modifier.height(12.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onRetry) { Text(stringResource(R.string.common_retry)) }
    }
}

@Composable
fun PurchaseSuccess(@StringRes textRes: Int) {
    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.Center) {
        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
    }
    Text(
        stringResource(textRes),
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun InvoicePane(bolt11: String, amountSat: Long?, context: Context, onDismiss: () -> Unit) {
    Text(
        stringResource(R.string.settings_pay_to_activate),
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold
    )
    Spacer(Modifier.height(6.dp))
    Text(
        if (amountSat != null) stringResource(R.string.settings_pay_sat_lightning, amountSat)
        else stringResource(R.string.settings_pay_lightning),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(14.dp))

    val qr by produceState<Bitmap?>(initialValue = null, key1 = bolt11) {
        value = withContext(Dispatchers.Default) { generateInvoiceQr("lightning:$bolt11", 512) }
    }
    val qrBmp = qr
    if (qrBmp != null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            androidx.compose.material3.Surface(
                color = androidx.compose.ui.graphics.Color.White,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Image(
                    bitmap = qrBmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.settings_qr_invoice),
                    modifier = Modifier.padding(8.dp).size(220.dp),
                )
            }
        }
        Spacer(Modifier.height(14.dp))
    }

    Button(
        onClick = {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("lightning:$bolt11"))) }
                .onFailure {
                    Toast.makeText(
                        context,
                        context.getString(R.string.settings_no_wallet),
                        Toast.LENGTH_SHORT
                    ).show()
                }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.settings_open_in_wallet)) }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        onClick = {
            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("bolt11", bolt11))
            Toast.makeText(
                context,
                context.getString(R.string.settings_invoice_copied),
                Toast.LENGTH_SHORT
            ).show()
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(R.string.settings_copy_invoice),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }

    Spacer(Modifier.height(14.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(R.string.settings_waiting_payment),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
    }
}

private fun generateInvoiceQr(content: String, size: Int): Bitmap? = runCatching {
    val bits = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { idx ->
        val x = idx % size
        val y = idx / size
        if (bits[x, y]) Color.BLACK else Color.WHITE
    }
    Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565).also { bmp ->
        bmp.setPixels(pixels, 0, size, 0, 0, size, size)
    }
}.getOrNull()
