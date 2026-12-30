package com.flectos.ui.calls

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.Shield
// AutoMirrored: l'icona del volume punta a destra, e in una lingua scritta da
// destra a sinistra va specchiata. La versione non specchiata è deprecata.
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.flectos.R
import com.flectos.domain.calls.CallManager
import com.flectos.domain.calls.CallSession
import com.flectos.domain.calls.NipAC
import com.flectos.ui.theme.FlectosBrand
import com.flectos.ui.theme.LocalReducedMotion
import com.flectos.ui.theme.obsidianAmbientGlow
import com.flectos.ui.theme.pressScale
import com.flectos.util.ErroreUi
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
fun CallOverlay(
    /** La chiamata è mostrata sopra il blocco del telefono (D2). */
    sopraTelefonoBloccato: Boolean = false,
    /** Consente di ridurre l'overlay a barra compatta per usare la chat durante la chiamata. */
    consentiRiduci: Boolean = !sopraTelefonoBloccato,
    vm: CallViewModel = hiltViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val nomeVero by vm.peerName.collectAsStateWithLifecycle()
    val peerName = if (sopraTelefonoBloccato && vm.nascondiNomeSopraBlocco()) {
        stringResource(R.string.app_name)
    } else nomeVero

    var minimized by remember { mutableStateOf(false) }
    var elapsedSeconds by remember { androidx.compose.runtime.mutableLongStateOf(0L) }

    val inCorso = state.status == CallSession.State.OFFERING ||
        state.status == CallSession.State.CONNECTING ||
        state.status == CallSession.State.CONNECTED

    LaunchedEffect(inCorso, state.peerPubkey, consentiRiduci) {
        if (!inCorso || !consentiRiduci) minimized = false
    }

    LaunchedEffect(state.status) {
        if (state.status == CallSession.State.CONNECTED) {
            val start = android.os.SystemClock.elapsedRealtime()
            while (true) {
                elapsedSeconds = ((android.os.SystemClock.elapsedRealtime() - start) / 1_000L).coerceAtLeast(0L)
                kotlinx.coroutines.delay(1_000L)
            }
        } else {
            elapsedSeconds = 0L
        }
    }

    when (state.status) {
        // A chiamata finita l'errore è l'unica cosa che resta da dire, e senza
        // questo ramo sparirebbe insieme all'overlay: chi preme "Chiama" e non
        // vede succedere niente non ha modo di sapere perché.
        CallSession.State.IDLE, CallSession.State.ENDED -> state.error?.let { CallError(it, vm::dismissError) }
        CallSession.State.INCOMING -> IncomingCall(vm, peerName, state.callType == NipAC.CallType.VIDEO, state.answering)
        else -> if (minimized && consentiRiduci) {
            MinimizedCallBar(
                vm = vm,
                state = state,
                peerName = peerName,
                elapsedSeconds = elapsedSeconds,
                onExpand = { minimized = false },
            )
        } else {
            ActiveCall(
                vm = vm,
                state = state,
                peerName = peerName,
                elapsedSeconds = elapsedSeconds,
                onMinimize = if (consentiRiduci) ({ minimized = true }) else null,
            )
        }
    }
    // Sopra lo squillo (in entrata) o da solo (in uscita): vedi RelayBlocked.
    state.relayBlocked?.let { RelayBlockedDialog(it, vm::proceedWithoutRelay, vm::dismissRelayBlocked) }
}

/**
 * "Nascondi sempre il mio indirizzo" acceso, relay che non risponde: la chiamata
 * è stata fermata prima di aprire qualunque connessione. Gemello di
 * `RelayBlockedModal.tsx` sul web, stessi testi (decisione D1, versione "A").
 *
 * Il pulsante evidenziato è Annulla: la scelta sicura deve essere la più facile
 * da toccare. Procedere resta possibile, con la conseguenza scritta sotto.
 */
@Composable
private fun RelayBlockedDialog(
    blocked: CallManager.RelayBlocked,
    onProceed: () -> Unit,
    onCancel: () -> Unit,
) {
    val inEntrata = blocked is CallManager.RelayBlocked.In
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(stringResource(if (inEntrata) R.string.call_relay_blocked_title_in else R.string.call_relay_blocked_title_out))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(if (inEntrata) R.string.call_relay_blocked_body_in else R.string.call_relay_blocked_body_out))
                Text(
                    stringResource(if (inEntrata) R.string.call_relay_blocked_note_in else R.string.call_relay_blocked_note_out),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = onCancel) { Text(stringResource(R.string.call_relay_blocked_cancel)) }
        },
        dismissButton = {
            TextButton(onClick = onProceed) {
                Text(stringResource(if (inEntrata) R.string.call_relay_blocked_proceed_in else R.string.call_relay_blocked_proceed_out))
            }
        },
    )
}

@Composable
private fun CallError(errore: ErroreUi, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.call_error_title)) },
        text = { Text(stringResource(errore.messaggio, errore.dettaglio.orEmpty())) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.call_error_dismiss)) }
        },
    )
}

// ── Chiamata in arrivo ───────────────────────────────────────────────────────

@Composable
private fun IncomingCall(vm: CallViewModel, peerName: String, video: Boolean, answering: Boolean) {
    // Impedisce al tasto Indietro di navigare sotto lo squillo in arrivo.
    BackHandler(enabled = true) {}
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

    Surface(
        color = Color(0xFF06040C),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .obsidianAmbientGlow(dark = true, centerYFraction = 0.35f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.padding(top = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = Color(0x28A855F7),
                        border = BorderStroke(1.dp, Color(0x4DA855F7)),
                    ) {
                        Text(
                            if (video) stringResource(R.string.notif_call_incoming_video)
                            else stringResource(R.string.notif_call_incoming),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color(0xFFE9D5FF),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                    Spacer(Modifier.height(36.dp))
                    CallAvatarWithRipples(name = peerName, pulsing = true)
                    Spacer(Modifier.height(24.dp))
                    Text(
                        peerName,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 32.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    RoundAction(
                        icon = Icons.Default.CallEnd,
                        label = stringResource(R.string.common_decline),
                        background = Color(0xFFDC2626),
                        onClick = { vm.reject() },
                    )
                    RoundAction(
                        icon = Icons.Default.Call,
                        label = stringResource(R.string.call_answer),
                        background = Color(0xFF059669),
                        enabled = !answering,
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
}

// ── Chiamata in corso ────────────────────────────────────────────────────────

@Composable
private fun MinimizedCallBar(
    vm: CallViewModel,
    state: CallManager.UiState,
    peerName: String,
    elapsedSeconds: Long,
    onExpand: () -> Unit,
) {
    val statusLabel = when (state.status) {
        CallSession.State.OFFERING -> stringResource(R.string.call_state_dialing)
        CallSession.State.CONNECTING -> stringResource(R.string.call_state_connecting)
        CallSession.State.CONNECTED -> formatCallElapsed(elapsedSeconds)
        else -> stringResource(R.string.call_state_connected)
    }
    val reducedMotion = LocalReducedMotion.current
    val pulseAlpha = if (reducedMotion) {
        1f
    } else {
        val pulse = rememberInfiniteTransition(label = "min_call_dot")
        pulse.animateFloat(
            initialValue = 1f,
            targetValue = 0.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "min_call_alpha",
        ).value
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF065F46),
        border = BorderStroke(1.dp, Color(0x5534D399)),
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(R.string.call_expand),
                    onClick = onExpand,
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF6EE7B7).copy(alpha = pulseAlpha)),
            )
            Icon(
                imageVector = Icons.Default.Call,
                contentDescription = stringResource(R.string.call_expand),
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peerName,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.92f),
                )
            }
            IconButton(
                onClick = { vm.toggleMic() },
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (state.micMuted) Color.White else Color.White.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (state.micMuted) Icons.Default.MicOff else Icons.Default.Mic,
                        contentDescription = if (state.micMuted) stringResource(R.string.call_mic_unmute)
                        else stringResource(R.string.call_mic_mute),
                        tint = if (state.micMuted) Color(0xFF111827) else Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            IconButton(
                onClick = { vm.hangup() },
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFDC2626)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.CallEnd,
                        contentDescription = stringResource(R.string.call_hangup),
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveCall(
    vm: CallViewModel,
    state: CallManager.UiState,
    peerName: String,
    elapsedSeconds: Long,
    onMinimize: (() -> Unit)?,
) {
    // Tasto Indietro: se l'app è sbloccata riduce la chiamata a barra compatta
    // per permettere di scrivere in chat; sopra il blocco resta inerte.
    BackHandler(enabled = true) { onMinimize?.invoke() }

    val impostazioni by vm.settings.collectAsStateWithLifecycle()
    val localVideo by vm.localVideo.collectAsStateWithLifecycle()
    val remoteTrack by vm.remoteTrack.collectAsStateWithLifecycle()
    // `state.remoteVideo` e non la sola presenza della traccia: quando il peer
    // spegne la fotocamera la traccia resta, e senza questo il renderer
    // continuerebbe a mostrare l'ultimo fotogramma congelato.
    //
    // `videoCallsEnabled` è l'altra metà, e mancava. Chi ha spento le
    // videochiamate non vede il pulsante video, ma il PEER può accenderla a
    // metà chiamata con un 25055: la traccia arrivava e finiva a schermo intero.
    // Cioè l'impostazione impediva di MANDARE video, non di riceverlo — che è
    // metà del motivo per cui uno la spegne. Il web questo gate ce l'ha già
    // (CallOverlay.tsx: `remoteVideoInArrivo && videoCallsEnabled`).
    val remoteVideo =
        if (state.remoteVideo && impostazioni.videoCallsEnabled) remoteTrack as? VideoTrack else null

    // Il video e' unilaterale: il peer accende, noi riceviamo, e senza un avviso
    // il layout cambierebbe da solo senza che nessuno abbia detto perche'. La
    // NOSTRA fotocamera resta spenta: non c'e' niente da autorizzare, solo da
    // sapere. Solo sul fronte di salita — allo spegnimento il layout torna
    // all'avatar e si spiega da se'.
    var avvisoVideo by remember { mutableStateOf(false) }
    // L'avviso segue ciò che si VEDE, non ciò che il peer ha acceso: senza
    // questo, con le videochiamate spente comparirebbe "ha attivato il video"
    // mentre a schermo non cambia nulla.
    val videoPeerVisibile = state.remoteVideo && impostazioni.videoCallsEnabled
    LaunchedEffect(videoPeerVisibile) {
        if (videoPeerVisibile) {
            avvisoVideo = true
            kotlinx.coroutines.delay(4_000)
            avvisoVideo = false
        } else {
            avvisoVideo = false
        }
    }

    // Il permesso fotocamera puo' non essere mai stato chiesto: una chiamata
    // nata vocale non lo domanda all'avvio, perche' all'avvio la fotocamera non
    // serviva. Va chiesto qui, al primo tentativo di accendere. Se viene negato
    // la chiamata prosegue a voce: non si abbatte niente.
    val permessoCamera = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { concesso -> if (concesso) vm.toggleCamera() }
    val contesto = LocalContext.current
    fun accendiFotocamera() {
        val concesso = ContextCompat.checkSelfPermission(
            contesto, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (concesso) vm.toggleCamera() else permessoCamera.launch(Manifest.permission.CAMERA)
    }

    Surface(color = Color(0xFF06040C), modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .obsidianAmbientGlow(dark = true, centerYFraction = 0.42f),
        ) {

            if (remoteVideo != null) {
                VideoRenderer(
                    track = remoteVideo,
                    eglContext = vm.eglBaseContext,
                    mirror = false,
                    fit = true,
                    modifier = Modifier.fillMaxSize(),
                )
                // Scrim superiore per mantenere leggibili nome, durata e indicatore relay su video chiaro.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(200.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent)
                            )
                        )
                )
            } else {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(bottom = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CallAvatarWithRipples(
                        name = peerName,
                        pulsing = state.status != CallSession.State.CONNECTED,
                    )
                }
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
                        CallSession.State.OFFERING -> stringResource(R.string.call_state_dialing)
                        CallSession.State.CONNECTING -> stringResource(R.string.call_state_connecting)
                        CallSession.State.CONNECTED -> formatCallElapsed(elapsedSeconds)
                        else -> stringResource(R.string.call_state_connected)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.85f),
                )
                if (avvisoVideo) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.call_peer_camera_on, peerName),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                    )
                }
                Spacer(Modifier.height(10.dp))
                RelayIndicator(state.relayActive, state.addressExposed)
            }

            if (onMinimize != null) {
                IconButton(
                    onClick = onMinimize,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(start = 8.dp, top = 4.dp)
                        .size(48.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.call_minimize),
                            tint = Color.White,
                        )
                    }
                }
            }

            if (state.localVideo && state.status == CallSession.State.CONNECTED && vm.hasMultipleCameras) {
                IconButton(
                    onClick = { vm.switchCamera() },
                    enabled = !state.videoBusy,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(end = 8.dp, top = 4.dp)
                        .size(48.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Cameraswitch,
                            contentDescription = stringResource(R.string.call_switch_camera),
                            tint = Color.White,
                        )
                    }
                }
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
                        // Specchiata solo con la camera frontale (mai con quella posteriore).
                        mirror = state.frontCamera,
                        zOrderMediaOverlay = true,
                        fit = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(32.dp),
                color = Color(0xCC120D1E),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 24.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RoundAction(
                        icon = if (state.micMuted) Icons.Default.MicOff else Icons.Default.Mic,
                        label = if (state.micMuted) stringResource(R.string.call_mic_unmute)
                        else stringResource(R.string.call_mic_mute),
                        background = if (state.micMuted) Color.White.copy(alpha = 0.30f)
                        else Color.White.copy(alpha = 0.15f),
                        circleSize = 56.dp,
                        onClick = { vm.toggleMic() },
                    )
                    AudioOutputAction(vm, circleSize = 56.dp)
                    // Il bottone c'e' anche in una chiamata VOCALE: e' l'unico modo
                    // di passare al video senza riagganciare. Solo a chiamata
                    // connessa, pero': prima non esiste PeerConnection e non c'e'
                    // niente da rinegoziare. Spegnere resta sempre possibile, anche
                    // con le videochiamate disattivate a fotocamera gia' accesa.
                    val videoAmmesso = impostazioni.videoCallsEnabled || state.localVideo
                    if (videoAmmesso && state.status == CallSession.State.CONNECTED) {
                        RoundAction(
                            icon = if (state.localVideo) Icons.Default.Videocam else Icons.Default.VideocamOff,
                            label = if (state.localVideo) stringResource(R.string.call_video_stop)
                            else stringResource(R.string.call_video_start),
                            background = Color.White.copy(alpha = 0.15f),
                            circleSize = 56.dp,
                            enabled = !state.videoBusy,
                            onClick = { if (state.localVideo) vm.toggleCamera() else accendiFotocamera() },
                        )
                    }
                    RoundAction(
                        icon = Icons.Default.CallEnd,
                        label = stringResource(R.string.call_hangup),
                        background = Color(0xFFDC2626),
                        circleSize = 56.dp,
                        onClick = { vm.hangup() },
                    )
                }
            }
        }
    }
}

/**
 * Uscita audio: un tocco commuta capsula ⇄ vivavoce, una pressione lunga apre
 * l'elenco completo.
 *
 * Il caso frequente — "voglio sentire in vivavoce" — resta un tocco solo; le
 * cuffie e il Bluetooth stanno un gesto più in là invece di occupare un secondo
 * pulsante che nella maggior parte delle chiamate non serve. Con un solo
 * dispositivo disponibile il menu non si apre: non c'è niente da scegliere.
 */
@Composable
private fun AudioOutputAction(vm: CallViewModel, circleSize: Dp = 64.dp) {
    val dispositivi by vm.audioDevices.collectAsStateWithLifecycle()
    val scelto by vm.audioSelected.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }

    val icona = when {
        scelto == null -> Icons.Default.PhoneInTalk
        scelto!!.isSpeaker -> Icons.AutoMirrored.Filled.VolumeUp
        scelto!!.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> Icons.Default.PhoneInTalk
        else -> Icons.Default.Headset
    }

    Box {
        RoundAction(
            icon = icona,
            label = scelto?.label ?: stringResource(R.string.call_audio),
            background = if (scelto?.isSpeaker == true) Color.White.copy(alpha = 0.30f)
            else Color.White.copy(alpha = 0.15f),
            circleSize = circleSize,
            onClick = { vm.toggleSpeaker() },
            onLongClick = {
                // Cuffie e Bluetooth vanno e vengono: l'elenco si rilegge
                // all'apertura, non una volta all'inizio della chiamata.
                vm.refreshAudioDevices()
                if (dispositivi.size > 1) menu = true
            },
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            dispositivi.forEach { d ->
                DropdownMenuItem(
                    text = { Text((if (d.id == scelto?.id) "✓  " else "") + d.label) },
                    onClick = { menu = false; vm.selectAudioDevice(d) },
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
private fun RelayIndicator(relayActive: Boolean, addressExposed: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Default.Shield,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.6f),
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            // Tre stati, non due. "Via relay" NON significa "indirizzo non
            // rivelato": se la protezione non era attiva dall'inizio, i
            // candidate col nostro indirizzo sono già stati consegnati al peer
            // e il ripiego sul relay non li richiama indietro.
            when {
                relayActive && !addressExposed -> stringResource(R.string.call_relay_hidden)
                relayActive -> stringResource(R.string.call_relay_exposed)
                else -> stringResource(R.string.call_direct_exposed)
            },
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.6f),
        )
    }
}

@Composable
private fun CallAvatarWithRipples(name: String, pulsing: Boolean) {
    val reducedMotion = LocalReducedMotion.current
    val initials = remember(name) {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.size == 1 -> parts[0].take(2).uppercase()
            else -> "?"
        }
    }
    Box(
        modifier = Modifier.size(196.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (pulsing && !reducedMotion) {
            val transition = rememberInfiniteTransition(label = "call_ripple")
            val phase by transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 2200, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "call_ripple_phase",
            )
            listOf(phase, (phase + 0.5f) % 1f).forEach { p ->
                val ringScale = 0.58f + 0.42f * p
                val ringAlpha = (1f - p) * 0.42f
                Box(
                    modifier = Modifier
                        .size(196.dp)
                        .graphicsLayer {
                            scaleX = ringScale
                            scaleY = ringScale
                            alpha = ringAlpha
                        }
                        .border(2.dp, Color(0xFFA855F7), CircleShape),
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .size(144.dp)
                    .border(1.5.dp, Color(0xFFA855F7).copy(alpha = 0.22f), CircleShape),
            )
            Box(
                modifier = Modifier
                    .size(176.dp)
                    .border(1.dp, Color(0xFFA855F7).copy(alpha = 0.10f), CircleShape),
            )
        }
        Box(
            modifier = Modifier
                .size(108.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0xFF2E1A4D), Color(0xFF120C1F)),
                    ),
                )
                .border(2.dp, FlectosBrand.gradient(dark = true), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials,
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoundAction(
    icon: ImageVector,
    label: String,
    background: Color,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    circleSize: Dp = 64.dp,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .pressScale(interactionSource, enabled = enabled, pressedScale = 0.92f)
                .size(circleSize)
                .clip(CircleShape)
                .background(background.copy(alpha = if (enabled) background.alpha else background.alpha / 2))
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    enabled = enabled,
                    role = androidx.compose.ui.semantics.Role.Button,
                    onClick = onClick,
                    onLongClick = onLongClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(if (circleSize >= 64.dp) 28.dp else 24.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun formatCallElapsed(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
