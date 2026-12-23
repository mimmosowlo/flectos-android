package com.flectos.util

import androidx.annotation.StringRes

/**
 * Un errore da mostrare all'utente: l'id di un template e, se c'e', il dettaglio
 * tecnico da incollare dentro.
 *
 * Nato in `ui/chat` per i due errori di invio e caricamento, e' stato spostato
 * qui quando l'hanno usato anche i gruppi e le impostazioni: un tipo conteso da
 * tre schermate non appartiene a una di esse.
 *
 * `String` non basta, e la ragione e' sempre la stessa: una frase risolta nel
 * punto in cui il guasto viene scoperto resta nella lingua di quel momento, e
 * non si rilegge quando l'utente cambia lingua. Con un id, la frase si risolve
 * al render. Vedi `LoginUiState.Error`, dove la scelta e' stata presa la prima
 * volta.
 *
 * Il DETTAGLIO non si traduce, e non e' una dimenticanza: viene da un server,
 * da un'eccezione di sistema o da un'altra app (il signer), ed e' cio' che
 * permette di capire cosa e' andato storto davvero. Riscriverlo significherebbe
 * non poterlo piu' confrontare con quello che la sorgente ha risposto.
 */
data class ErroreUi(@StringRes val messaggio: Int, val dettaglio: String? = null)
