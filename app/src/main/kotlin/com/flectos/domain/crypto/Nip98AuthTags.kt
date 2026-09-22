package com.flectos.domain.crypto

import java.security.SecureRandom

/**
 * I tag dell'evento di autenticazione HTTP NIP-98 (kind:27235). Funzione PURA.
 *
 * È separata da [Nip17] perché la proprietà che conta — due richieste identiche
 * fatte nello stesso secondo devono produrre due eventi con id DIVERSI — si
 * verifica con un test normale su JVM invece che con un server vero che brucia
 * gli id. Stessa ragione di `BlossomAuthTags` e `BlossomRetryPolicy`.
 *
 * ── Il difetto che il tag `nonce` chiude (finding FL-24) ───────────────────
 *
 * L'evento NIP-98 veniva costruito con `created_at = System.currentTimeMillis() / 1000`
 * e con i soli tag `u`/`method`/`payload`. `created_at` ha granularità di UN
 * SECONDO, quindi due richieste identiche partite nello stesso secondo — un
 * doppio clic su "Revoca", un polling che si sovrappone, due componenti che
 * chiedono lo stesso servizio — generano un evento BYTE PER BYTE identico, e
 * quindi con lo stesso `id`.
 *
 * Finché il server si limitava a verificare la firma, l'id ripetuto era
 * innocuo. Gli endpoint firmati (`/api/nip05/names`, `/api/entitlement/status`,
 * `/api/blossom/usage`, …) ora invece BRUCIANO l'`event.id` e rifiutano il riuso
 * con 401 `AUTH_REPLAY`: la seconda richiesta fallisce, e l'utente vede un
 * errore su un'operazione che il server ha già eseguito. Non è un errore di
 * rete: è una collisione deterministica introdotta dal timestamp in secondi.
 *
 * ── Perché un tag in più è legittimo ──────────────────────────────────────
 *
 * NIP-98 è esplicito su cosa è OBBLIGATORIO: il tag `u` (URL assoluto della
 * richiesta) e il tag `method` (verbo HTTP). Non definisce un tag `nonce` e non
 * vieta tag aggiuntivi: i client NIP-98 ne mettono già di loro (`payload`, e
 * `expiration` per limitare la validità del token). L'`id` dell'evento copre
 * TUTTI i tag, quindi 16 byte casuali bastano a rendere distinti due eventi
 * altrimenti identici.
 *
 * Il tag è ignoto al server FLECTOS, che ignora i tag che non conosce: non
 * cambia niente di ciò che viene verificato. L'unico effetto è che due
 * richieste nello stesso secondo non condividono più l'id — e quindi non
 * possono più essere scambiate per un replay.
 *
 * ── Cosa ritorna questa funzione ──────────────────────────────────────────
 *
 * I tag nell'ordine in cui il server li legge: `u`, `method`, `payload` — gli
 * stessi tre di prima, che non devono sparire né cambiare valore — più il
 * `nonce` che rende l'evento unico.
 */
fun nip98AuthTags(
    url: String,
    method: String,
    payloadHash: String,
    nonce: String,
): List<List<String>> = listOf(
    listOf("u", url),
    listOf("method", method),
    listOf("payload", payloadHash),
    listOf("nonce", nonce),
)

/**
 * 16 byte casuali in esadecimale minuscolo (32 caratteri): il valore del tag
 * `nonce`.
 *
 * `SecureRandom` e non `Random`: il nonce non è un segreto, ma un PRNG
 * prevedibile renderebbe deterministico l'id di una richiesta futura — cioè
 * ricostruibile da chi osserva gli id passati, che è esattamente il replay che
 * si sta chiudendo. La granularità è la stessa del resto del modulo
 * ([Nip44], [MediaCrypto]): byte dal pool di sistema, resi in hex.
 *
 * Il parametro `random` esiste per i test: iniettando un `SecureRandom` che
 * riempie i byte in modo noto si verifica la conversione esadecimale senza
 * dipendere dal caso.
 */
fun nonceNip98(random: SecureRandom = SecureRandom()): String {
    val bytes = ByteArray(16).also { random.nextBytes(it) }
    return bytes.joinToString("") { "%02x".format(it) }
}
