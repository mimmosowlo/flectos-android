package com.flectos.util

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Quanto resta un segreto negli appunti prima di essere cancellato.
 *
 * 30 secondi: il tempo di incollarlo dove serve, non il tempo di andare a prendere
 * un caffè. Più corto rischia di cancellarlo mentre l'utente cambia app (su
 * Android il passaggio a un'altra app può sospendere il processo), più lungo
 * allarga la finestra in cui un'app con accesso alla clipboard lo legge.
 */
const val SEGRETO_APPUNTI_MS = 30_000L

/**
 * Copia un SEGRETO negli appunti con le due protezioni che servono (FL-52, audit
 * 2026-09-21).
 *
 *  1. Su Android 13+ il clip è marcato `EXTRA_IS_SENSITIVE`: tastiera e anteprima
 *     non ne mostrano il contenuto in chiaro.
 *  2. La clipboard si svuota da sola dopo [SEGRETO_APPUNTI_MS], per ridurre la
 *     finestra in cui altre app (o la history della clipboard, su versioni vecchie)
 *     possono leggerlo.
 *
 * Prima del fix queste due cose esistevano SOLO per la nsec: il codice di pairing
 * NIP-46 (`nostrconnect://…?secret=…`) veniva copiato con un
 * `ClipData.newPlainText` nudo. È un segreto della stessa categoria — chi lo legge
 * può completare il collegamento con il bunker — e la strada era già scritta a
 * dieci righe di distanza. Duplicare la logica era il modo sicuro per
 * dimenticarsene la prossima volta: ora c'è una sola funzione.
 *
 * `scope` serve al timer di cancellazione: chi chiama decide su quale scope
 * (tipicamente quello del composable), così il timer muore con la schermata.
 */
fun copiaSegretoNegliAppunti(
    context: Context,
    etichetta: String,
    segreto: String,
    scope: CoroutineScope,
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(etichetta, segreto).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
    }
    clipboard.setPrimaryClip(clip)
    scope.launch {
        delay(SEGRETO_APPUNTI_MS)
        // Si svuota SOLO se il clip è ancora il nostro: se nel frattempo l'utente ha
        // copiato altro, cancellare sarebbe un danno (perderebbe il suo contenuto) e
        // non una protezione.
        if (clipboard.primaryClipDescription?.label?.toString() == etichetta) {
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }
}
