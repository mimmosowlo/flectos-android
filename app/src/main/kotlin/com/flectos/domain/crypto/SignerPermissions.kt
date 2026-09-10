package com.flectos.domain.crypto

/**
 * I kind che Flectos firma CON LA CHIAVE DELL'UTENTE.
 *
 * Unica fonte per i permessi dei due signer esterni: NIP-46 (bunker, vedi
 * [Nip46SignerManager]) e NIP-55 (Amber, vedi
 * [AmberSignerUtil.buildGetPublicKeyIntent]). Erano due elenchi scritti a mano
 * in due file diversi, e infatti erano diversi fra loro E dal client web.
 *
 * Perche' l'elenco conta: i permessi si dichiarano UNA volta sola, al momento
 * dell'accoppiamento. Un kind che manca non produce un errore di permesso
 * comprensibile — produce una firma rifiutata a meta' di un'operazione, e per
 * chi usa l'app e' "una funzione che non va", senza indizi su cosa. Oppure,
 * con Amber, una modale per OGNI singola firma: su una chiamata sono decine, e
 * le richieste concorrenti si rifiutano a vicenda.
 *
 * Cosa NON sta qui, di proposito:
 *  - 1059 (gift wrap) e 21059 (involucro delle chiamate): li firma una chiave
 *    effimera monouso generata al momento, non quella dell'utente.
 *  - 14, 15, 7, 5 (rumor): non portano firma propria, e' il seal a portarla.
 *  - `sign_event` senza kind: sarebbe il permesso di firmare QUALUNQUE cosa,
 *    compresi eventi che spostano fondi o ruotano chiavi. L'elenco puntuale e'
 *    verificabile dall'utente nella modale del signer; la delega in bianco no.
 *
 * Il gemello web e' `NIP46_KIND_FIRMATI` in src/lib/nostr/remoteSigner.ts:
 * i due vanno cambiati insieme.
 */
object SignerPermissions {

    /** kind → a cosa serve. L'ordine e' quello numerico, per leggibilita'. */
    val KIND_FIRMATI: List<Pair<Int, String>> = listOf(
        0 to "profilo",
        13 to "seal NIP-59",
        1060 to "messaggio di gruppo Tipo B",
        10000 to "mute list NIP-51 (blocchi)",
        10050 to "relay list per i DM NIP-17",
        22242 to "AUTH relay NIP-42",
        24242 to "auth upload Blossom (media, Drive, backup)",
        25050 to "chiamata: offer",
        25051 to "chiamata: answer",
        25052 to "chiamata: ICE candidate",
        25053 to "chiamata: hangup",
        25054 to "chiamata: reject",
        25055 to "chiamata: rinegoziazione",
        27235 to "HTTP auth NIP-98",
        30000 to "rubrica NIP-51",
        30078 to "NIP-78: puntatori Drive e backup, soprannomi, escrow DB-key",
        39100 to "metadati di gruppo",
        39101 to "elenco membri di gruppo",
    )

    val KINDS: List<Int> = KIND_FIRMATI.map { it.first }

    /** Forma NIP-46: `nip44_encrypt,nip44_decrypt,sign_event:<kind>,…` */
    val NIP46: List<String> =
        listOf("nip44_encrypt", "nip44_decrypt") + KINDS.map { "sign_event:$it" }
}
