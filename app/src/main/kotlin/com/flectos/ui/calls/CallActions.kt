package com.flectos.ui.calls

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.ui.res.stringResource
import com.flectos.R

/**
 * Avvio di una chiamata dalla barra della chat.
 *
 * UN solo pulsante con un menu, non due icone affiancate: la barra ha già il
 * timer effimero e la modifica del soprannome, e su un telefono quattro azioni
 * in fila si toccano l'una con l'altra. Il menu costa un tocco in più e rende
 * esplicito cosa si sta per fare — che per un'azione che apre il microfono non
 * è un difetto.
 *
 * Con le chiamate spente in Impostazioni il pulsante non compare affatto: uno
 * spento che resta visibile invita a premerlo per scoprire che non funziona.
 */
/**
 * Restituisce un callback pronto a far partire una chiamata (voce o video) verso
 * [peerPubkey], chiedendo i permessi runtime necessari; ritorna `null` se le
 * chiamate sono spente o se una chiamata è già attiva.
 */
@Composable
fun rememberCallStarter(
    peerPubkey: String,
    vm: CallViewModel = hiltViewModel(),
): ((video: Boolean) -> Unit)? {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    var videoRichiesto by remember { mutableStateOf(false) }

    val permessi = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { esiti ->
        if (esiti[Manifest.permission.RECORD_AUDIO] == true) {
            vm.startCall(peerPubkey, videoRichiesto)
        }
    }

    if (!settings.callsEnabled || state.peerPubkey != null) return null

    return { video ->
        val effectiveVideo = video && settings.videoCallsEnabled
        videoRichiesto = effectiveVideo
        permessi.launch(
            if (effectiveVideo) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
            else arrayOf(Manifest.permission.RECORD_AUDIO)
        )
    }
}

@Composable
fun CallActions(peerPubkey: String, vm: CallViewModel = hiltViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    var menuAperto by remember { mutableStateOf(false) }
    var videoRichiesto by remember { mutableStateOf(false) }

    // Il microfono si chiede al momento della chiamata, non all'avvio dell'app.
    // La fotocamera è opzionale anche per una videochiamata: negandola la
    // sessione degrada a vocale invece di fallire.
    val permessi = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { esiti ->
        if (esiti[Manifest.permission.RECORD_AUDIO] == true) {
            vm.startCall(peerPubkey, videoRichiesto)
        }
    }

    if (!settings.callsEnabled) return

    fun avvia(video: Boolean) {
        videoRichiesto = video
        permessi.launch(
            if (video) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
            else arrayOf(Manifest.permission.RECORD_AUDIO)
        )
    }

    Box {
        IconButton(
            onClick = { if (settings.videoCallsEnabled) menuAperto = true else avvia(false) },
            // Una chiamata già in corso non si sovrappone a un'altra: il gate
            // vero è nel CallManager, questo evita solo di far premere a vuoto.
            enabled = state.peerPubkey == null,
        ) {
            Icon(Icons.Default.Call, contentDescription = stringResource(R.string.call_call))
        }
        DropdownMenu(expanded = menuAperto, onDismissRequest = { menuAperto = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.call_voice)) },
                onClick = { menuAperto = false; avvia(false) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.call_video)) },
                onClick = { menuAperto = false; avvia(true) },
            )
        }
    }
}
