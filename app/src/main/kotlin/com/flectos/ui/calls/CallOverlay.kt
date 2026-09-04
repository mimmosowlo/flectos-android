package com.flectos.ui.calls

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.domain.calls.CallManager
import com.flectos.domain.calls.CallSession
import com.flectos.domain.calls.NipAC
import org.webrtc.VideoTrack

/**
 * Sovrapposizione della chiamata, sopra qualunque schermata.
 * Gemella di `CallOverlay.tsx` + `IncomingCallModal.tsx` sul web.
 *
 * Sta fuori dal NavHost di proposito: una chiamata deve poter comparire mentre
 * l'utente è in una qualsiasi parte dell'app, e non è una destinazione di
 * navigazione — non ha senso poterci tornare col tasto indietro.
 */
@Composable
fun CallOverlay(vm: CallViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    val peerName by vm.peerName.collectAsState()

    when (state.status) {
        // A chiamata finita l'errore è l'unica cosa che resta da dire, e senza
        // questo ramo sparirebbe insieme all'overlay: chi preme "Chiama" e non
        // vede succedere niente non ha modo di sapere perché.
        CallSession.State.IDLE, CallSession.State.ENDED -> state.error?.let { CallError(it, vm::dismissError) }
        CallSession.State.INCOMING -> IncomingCall(vm, peerName, state.callType == NipAC.CallType.VIDEO)
        else -> ActiveCall(vm, state, peerName)
    }
}

@Composable
private fun CallError(message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chiamata non riuscita") },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Ho capito") }
        },
    )
}

// ── Chiamata in arrivo ───────────────────────────────────────────────────────

@Composable
private fun IncomingCall(vm: CallViewModel, peerName: String, video: Boolean) {
    // I permessi si chiedono all'ACCETTAZIONE, non all'arrivo dello squillo: un
    // dialogo di sistema che compare da solo mentre il telefono suona è
    // incomprensibile, e soprattutto aprire il microfono prima che l'utente
    // abbia deciso è esattamente ciò che la sessione evita di fare.
    val permessi = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { esiti ->
        // Il microfono è indispensabile; la fotocamera no — senza, la sessione
        // degrada a chiamata vocale invece di fallire.
        if (esiti[Manifest.permission.RECORD_AUDIO] == true) vm.accept()
    }

    Surface(color = Color(0xFF0B0F14), modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.padding(top = 64.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (video) "Videochiamata in arrivo" else "Chiamata in arrivo",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White.copy(alpha = 0.7f),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    peerName,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 48.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                RoundAction(
                    icon = Icons.Default.CallEnd,
                    label = "Rifiuta",
                    background = Color(0xFFDC2626),
                    onClick = { vm.reject() },
                )
                RoundAction(
                    icon = Icons.Default.Call,
                    label = "Rispondi",
                    background = Color(0xFF059669),
                    onClick = {
                        permessi.launch(
                            if (video) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
                            else arrayOf(Manifest.permission.RECORD_AUDIO)
                        )
                    },
                )
            }
        }
    }
}

// ── Chiamata in corso ────────────────────────────────────────────────────────

@Composable
private fun ActiveCall(vm: CallViewModel, state: CallManager.UiState, peerName: String) {
    val localVideo by vm.localVideo.collectAsState()
    val remoteTrack by vm.remoteTrack.collectAsState()
    val remoteVideo = remoteTrack as? VideoTrack

    Surface(color = Color(0xFF0B0F14), modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {

            if (remoteVideo != null) {
                VideoRenderer(
                    track = remoteVideo,
                    eglContext = vm.eglBaseContext,
                    mirror = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp, start = 24.dp, end = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    peerName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    when (state.status) {
                        CallSession.State.OFFERING -> "Sto chiamando…"
                        CallSession.State.CONNECTING -> "Connessione…"
                        else -> "In chiamata"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.7f),
                )
                Spacer(Modifier.height(10.dp))
                RelayIndicator(state.relayActive)
            }

            // Anteprima locale in un angolo: piccola, e in alto a destra così non
            // finisce sotto i controlli.
            val local = localVideo
            if (local != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 140.dp, end = 16.dp)
                        .size(width = 108.dp, height = 192.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black),
                ) {
                    VideoRenderer(
                        track = local,
                        eglContext = vm.eglBaseContext,
                        // Specchiata: è come ci si aspetta di vedersi, tutte le
                        // app di videochiamata fanno così.
                        mirror = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = 48.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundAction(
                    icon = if (state.micMuted) Icons.Default.MicOff else Icons.Default.Mic,
                    label = if (state.micMuted) "Riattiva" else "Muto",
                    background = Color.White.copy(alpha = 0.15f),
                    onClick = { vm.toggleMic() },
                )
                // In videochiamata il vivavoce non è una scelta: il telefono è
                // davanti agli occhi, non all'orecchio. Il pulsante non compare
                // invece di comparire e non fare niente.
                if (state.callType != NipAC.CallType.VIDEO) {
                    val speaker by vm.speakerOn.collectAsState()
                    RoundAction(
                        icon = if (speaker) Icons.Default.VolumeUp else Icons.Default.PhoneInTalk,
                        label = if (speaker) "Vivavoce" else "Auricolare",
                        background = if (speaker) Color.White.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.15f),
                        onClick = { vm.toggleSpeaker() },
                    )
                }
                if (state.callType == NipAC.CallType.VIDEO) {
                    RoundAction(
                        icon = if (state.cameraOff) Icons.Default.VideocamOff else Icons.Default.Videocam,
                        label = if (state.cameraOff) "Attiva" else "Ferma",
                        background = Color.White.copy(alpha = 0.15f),
                        onClick = { vm.toggleCamera() },
                    )
                }
                RoundAction(
                    icon = Icons.Default.CallEnd,
                    label = "Chiudi",
                    background = Color(0xFFDC2626),
                    onClick = { vm.hangup() },
                )
            }
        }
    }
}

/**
 * Detto in ENTRAMBI i casi, non solo in quello buono: sapere che la connessione
 * è diretta è l'informazione che serve per decidere di riagganciare, e tacerla
 * equivarrebbe a nasconderla.
 */
@Composable
private fun RelayIndicator(relayActive: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Default.Shield,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.6f),
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            if (relayActive) "Instradata via relay — indirizzo di rete non rivelato"
            else "Connessione diretta — il tuo indirizzo di rete è visibile al contatto",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.6f),
        )
    }
}

@Composable
private fun RoundAction(
    icon: ImageVector,
    label: String,
    background: Color,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(background)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f))
    }
}
