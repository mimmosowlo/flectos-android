package com.flectos.ui.profile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.crypto.NpubUtils
import com.flectos.domain.crypto.SafetyNumber
import com.flectos.ui.conversations.ProfileAvatar
import androidx.compose.ui.res.stringResource
import com.flectos.R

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
) {
    val name = DisplayNameResolver.resolve(nickname, profile, pubkey)
    val npub = NpubUtils.npub(pubkey)
    val nip05 = profile?.nip05?.takeIf { it.isNotBlank() }
    // null se una delle due chiavi manca: meglio non mostrare niente che
    // un'impronta calcolata su spazzatura, che l'utente confronterebbe in
    // buona fede.
    val impronta = SafetyNumber.of(selfPubkey, pubkey)
    val emojis = SafetyNumber.emojisOf(selfPubkey, pubkey)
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
                    Text(
                        text = (if (verified == true) "✓ " else "") + nip05.removePrefix("_@"),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (verified == true) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (about != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        about,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center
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
                        TextButton(onClick = { copia(impronta) }) {
                            Text(
                                stringResource(R.string.profile_copy_number),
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
                    TextButton(onClick = onToggleBlock, modifier = Modifier.fillMaxWidth()) {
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
}
