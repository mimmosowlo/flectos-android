package com.flectos.ui.profile

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.crypto.NpubUtils
import com.flectos.domain.crypto.SafetyNumber
import com.flectos.domain.profile.IdentityField
import com.flectos.domain.profile.PendingIdentityChange
import com.flectos.ui.contacts.QrScanDialog
import com.flectos.ui.conversations.ProfileAvatar
import com.flectos.ui.theme.FlectosSemanticColors
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.flectos.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Vista in sola lettura del profilo Nostr (kind:0) di un utente, aperta cliccando
 * l'avatar in chat. Mostra i campi già in cache (nome/nip05/bio/foto) + npub con
 * copia. La copia è delegata al chiamante (che ha già l'accesso alla clipboard).
 * Parità col web (ProfileModal); website/lud16 richiederebbero un campo extra in
 * ProfileEntity (follow-up).
 */
@Composable
fun ProfileDialog(
    pubkey: String,
    profile: ProfileEntity?,
    nickname: String?,
    showExternalAvatars: Boolean,
    onCopyNpub: () -> Unit,
    onDismiss: () -> Unit,
    isBlocked: Boolean = false,
    onToggleBlock: (() -> Unit)? = null,
    isContact: Boolean = false,
    onToggleContact: (() -> Unit)? = null,
    /** Pubkey dell'identità attiva: serve a calcolare il numero di sicurezza. */
    selfPubkey: String? = null,
    onCopySafetyNumber: ((String) -> Unit)? = null,
    isVerified: Boolean = false,
    onToggleVerified: (() -> Unit)? = null,
    pendingIdentityChange: PendingIdentityChange? = null,
    onAcknowledgeIdentityChange: (() -> Unit)? = null,
) {
    val name = DisplayNameResolver.resolve(nickname, profile, pubkey)
    val npub = NpubUtils.npub(pubkey)
    val nip05 = profile?.nip05?.takeIf { it.isNotBlank() }
    // null se una delle due chiavi manca: meglio non mostrare niente che
    // un'impronta calcolata su spazzatura, che l'utente confronterebbe in
    // buona fede.
    val impronta = SafetyNumber.of(selfPubkey, pubkey)
    val emojis = SafetyNumber.emojisOf(selfPubkey, pubkey)
    val qrPayload = SafetyNumber.qrPayload(selfPubkey, pubkey)
    var showQr by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var showBlockConfirm by remember { mutableStateOf(false) }
    var qrVerdict by remember { mutableStateOf<SafetyNumber.QrVerdict?>(null) }
    val seStesso = selfPubkey != null && selfPubkey.equals(pubkey, ignoreCase = true)
    val about = profile?.about?.takeIf { it.isNotBlank() }
    val verified = profile?.nip05Verified

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } },
        title = { Text(stringResource(R.string.profile_title)) },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                // Scrollabile: una bio lunga eccede l'area del dialog e va scorsa,
                // altrimenti resta tagliata senza modo di vederla tutta.
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                ProfileAvatar(
                    pubkey = pubkey,
                    pictureUrl = profile?.picture,
                    displayName = name,
                    size = 72.dp,
                    showExternalAvatars = showExternalAvatars
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    name,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleMedium
                )
                if (nip05 != null) {
                    androidx.compose.foundation.layout.Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (verified == true) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            text = nip05.removePrefix("_@"),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (verified == true) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (about != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        about,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center
                    )
                }
                if (pendingIdentityChange != null && !seStesso) {
                    Spacer(Modifier.height(12.dp))
                    IdentityChangeWarningCard(
                        pending = pendingIdentityChange,
                        onAcknowledge = onAcknowledgeIdentityChange,
                    )
                }
                // Numero di sicurezza (F-19). Nome visualizzato, avatar e badge
                // NIP-05 vengono tutti da un kind:0, cioè da un dato che un relay
                // può manomettere e che chi controlla un dominio può far
                // verificare: erano gli unici appigli umani per riconoscere una
                // persona, e non reggono. Questa impronta si confronta FUORI
                // BANDA — a voce, di persona — ed è l'unica cosa che un relay non
                // può falsificare senza che ve ne accorgiate entrambi.
                //
                // Il web lo mostra da tempo (ProfileModal). Qui la funzione
                // esisteva già, coi suoi test e gli stessi vettori del web, e non
                // la chiamava nessuno.
                if (impronta != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.profile_safety_number),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (emojis != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            emojis.joinToString("  "),
                            style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        impronta,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (seStesso) stringResource(R.string.profile_safety_self)
                        else stringResource(R.string.profile_safety_other),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    val copia = onCopySafetyNumber
                    if (copia != null) {
                        var safetyCopied by remember(impronta) { mutableStateOf(false) }
                        LaunchedEffect(safetyCopied) {
                            if (safetyCopied) {
                                kotlinx.coroutines.delay(2_000)
                                safetyCopied = false
                            }
                        }
                        TextButton(onClick = { copia(impronta); safetyCopied = true }) {
                            Text(
                                stringResource(if (safetyCopied) R.string.settings_copied else R.string.profile_copy_number),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                    if (!seStesso && onToggleVerified != null) {
                        FilledTonalButton(
                            onClick = onToggleVerified,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                if (isVerified) stringResource(R.string.profile_contact_verified)
                                else stringResource(R.string.profile_mark_verified)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(
                            onClick = { showQr = !showQr },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                stringResource(
                                    if (showQr) R.string.profile_hide_qr else R.string.profile_verify_qr
                                )
                            )
                        }
                        if (showQr && qrPayload != null) {
                            Spacer(Modifier.height(8.dp))
                            val qrBitmap by produceState<Bitmap?>(initialValue = null, key1 = qrPayload) {
                                value = withContext(Dispatchers.Default) { generateSafetyQrBitmap(qrPayload) }
                            }
                            qrBitmap?.let { bmp ->
                                Surface(
                                    color = Color.White,
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = stringResource(R.string.profile_verify_qr),
                                        modifier = Modifier.padding(8.dp).size(180.dp),
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                            }
                            Text(
                                stringResource(R.string.profile_qr_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(6.dp))
                            FilledTonalButton(
                                onClick = { showScanner = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.profile_scan_qr))
                            }
                        }
                        if (qrVerdict == SafetyNumber.QrVerdict.MATCH) {
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                color = Color(0xFF10B981).copy(alpha = 0.15f),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    stringResource(R.string.profile_qr_matched),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FlectosSemanticColors.successText(),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                        } else if (qrVerdict == SafetyNumber.QrVerdict.MISMATCH) {
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    stringResource(R.string.profile_qr_mismatch),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = onCopyNpub, modifier = Modifier.fillMaxWidth()) {
                    Text(npub.take(16) + "…", maxLines = 1)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.common_copy),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                if (onToggleContact != null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = onToggleContact, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            if (isContact) stringResource(R.string.profile_remove_contact)
                            else stringResource(R.string.profile_save_contact)
                        )
                    }
                }
                if (onToggleBlock != null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(
                        onClick = {
                            if (isBlocked) onToggleBlock()
                            else showBlockConfirm = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (isBlocked) stringResource(R.string.profile_unblock_user)
                            else stringResource(R.string.profile_block_user),
                            color = if (isBlocked) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    )

    if (showBlockConfirm && onToggleBlock != null && !isBlocked) {
        AlertDialog(
            onDismissRequest = { showBlockConfirm = false },
            title = { Text(stringResource(R.string.confirm_block_user_title)) },
            text = { Text(stringResource(R.string.confirm_block_user_body, name)) },
            confirmButton = {
                TextButton(onClick = {
                    showBlockConfirm = false
                    onToggleBlock()
                }) {
                    Text(stringResource(R.string.profile_block_user), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBlockConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    if (showScanner && !seStesso && onToggleVerified != null) {
        QrScanDialog(
            titleRes = R.string.profile_verify_qr,
            validator = { raw ->
                if (SafetyNumber.verifyScanned(raw, selfPubkey, pubkey) == SafetyNumber.QrVerdict.INVALID) {
                    R.string.profile_qr_invalid
                } else {
                    null
                }
            },
            onDismiss = { showScanner = false },
            onResult = { raw ->
                val verdict = SafetyNumber.verifyScanned(raw, selfPubkey, pubkey)
                if (verdict == SafetyNumber.QrVerdict.MATCH && !isVerified) {
                    onToggleVerified()
                }
                qrVerdict = verdict
                showScanner = false
            },
        )
    }
}

@Composable
private fun IdentityChangeWarningCard(
    pending: PendingIdentityChange,
    onAcknowledge: (() -> Unit)?,
) {
    val fieldNames = pending.changes.map { change ->
        when (change.field) {
            IdentityField.NAME -> stringResource(R.string.identity_field_name)
            IdentityField.PICTURE -> stringResource(R.string.identity_field_picture)
            IdentityField.NIP05 -> stringResource(R.string.identity_field_nip05)
        }
    }
    val andWord = stringResource(R.string.identity_change_and)
    val joinedFields = when (fieldNames.size) {
        0 -> ""
        1 -> fieldNames.first()
        else -> fieldNames.dropLast(1).joinToString(", ") + " $andWord " + fieldNames.last()
    }
    Surface(
        color = Color(0xFFF59E0B).copy(alpha = 0.14f),
        border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.55f)),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                pluralStringResource(R.plurals.identity_change_summary, pending.changes.size, joinedFields),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            pending.changes.forEach { change ->
                if (change.field == IdentityField.PICTURE) {
                    Text(
                        stringResource(R.string.identity_field_picture_updated),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        change.before,
                        style = MaterialTheme.typography.bodySmall,
                        textDecoration = TextDecoration.LineThrough,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "→ ${change.after}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.profile_changed_explain),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onAcknowledge != null) {
                TextButton(
                    onClick = onAcknowledge,
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(stringResource(R.string.profile_dismiss_changed))
                }
            }
        }
    }
}

private fun generateSafetyQrBitmap(content: String, size: Int = 480): Bitmap? = runCatching {
    val hints = mapOf(EncodeHintType.MARGIN to 2)
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
    for (x in 0 until size) {
        for (y in 0 until size) {
            bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
    }
    bmp
}.getOrNull()
