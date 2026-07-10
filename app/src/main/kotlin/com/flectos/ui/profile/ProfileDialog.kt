package com.flectos.ui.profile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.flectos.data.local.entities.ProfileEntity
import com.flectos.domain.DisplayNameResolver
import com.flectos.domain.crypto.NpubUtils
import com.flectos.ui.conversations.ProfileAvatar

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
) {
    val name = DisplayNameResolver.resolve(nickname, profile, pubkey)
    val npub = NpubUtils.npub(pubkey)
    val nip05 = profile?.nip05?.takeIf { it.isNotBlank() }
    val about = profile?.about?.takeIf { it.isNotBlank() }
    val verified = profile?.nip05Verified

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Chiudi") } },
        title = { Text("Profilo") },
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
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = onCopyNpub, modifier = Modifier.fillMaxWidth()) {
                    Text(npub.take(16) + "…", maxLines = 1)
                    Spacer(Modifier.width(6.dp))
                    Text("Copia", style = MaterialTheme.typography.labelMedium)
                }
                if (onToggleContact != null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = onToggleContact, modifier = Modifier.fillMaxWidth()) {
                        Text(if (isContact) "★ Rimuovi dalla rubrica" else "☆ Salva in rubrica")
                    }
                }
                if (onToggleBlock != null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = onToggleBlock, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            if (isBlocked) "Sblocca utente" else "Blocca utente",
                            color = if (isBlocked) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    )
}
