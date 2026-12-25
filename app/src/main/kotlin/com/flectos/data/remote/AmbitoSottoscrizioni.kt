package com.flectos.data.remote

/**
 * Quali relay possono vedere una REQ o un EVENT, deciso dal CONTENUTO.
 *
 * ── Il difetto che questa politica chiude (FL-43, audit android-L03) ───────
 *
 * Il client tiene sempre connessi sei relay di scoperta (`DISCOVERY_RELAYS`:
 * damus, nos.lol, relay.nostr.band, primal, purplepag.es, nostr.mom) perché
 * servono a cercare i profili (`kind:0`) di chi non è ancora un contatto, e
 * `subscribe()`/`publish()` iteravano `connections.values` — cioè TUTTI, senza
 * distinzione. Effetto: la sottoscrizione dei gift wrap (`kinds:[1059],
 * #p:[mio pubkey]`) e tutte le pubblicazioni partivano verso sei operatori terzi
 * **anche per chi non li ha mai scelti**. Il `#p` di una REQ dice a un relay che
 * quella pubkey riceve DM; il gift wrap porta il `#p` del DESTINATARIO, e le
 * liste cifrate dicono che quella pubkey usa Flectos e quando.
 *
 * ── Perché qui e non nei punti di chiamata ────────────────────────────────
 *
 * L'alternativa era un parametro obbligatorio su `subscribe()`/`publish()`:
 * ~40 punti di chiamata da classificare a mano, ognuno con la sua probabilità di
 * sbagliare, e ognuno da rivedere quando nasce una funzione nuova. Qui la
 * decisione è **una sola**, deriva da ciò che l'evento è (il suo `kind`, il
 * filtro della REQ) e vale anche per il codice che verrà: un kind nuovo è
 * personale finché qualcuno non scrive qui che non lo è.
 *
 * ── Il default è NEGARE, ed è la parte che conta ──────────────────────────
 *
 * `PERSONALE` è il default di ogni caso non riconosciuto: filtro senza `kinds`,
 * `kinds` vuoto, `kinds` con un valore non numerico, kind mai visto. Un default
 * permissivo avrebbe trasformato ogni dimenticanza in una fuga di metadati; così
 * una dimenticanza costa al massimo una REQ che non arriva a un relay di
 * scoperta — e i relay di scoperta non sono mai l'unico posto in cui una cosa
 * personale vive (i relay dell'utente e l'inbox restano sempre nel giro).
 *
 * ── Perché tre categorie e non due ───────────────────────────────────────
 *
 * Con due categorie (pubblico/personale) la scelta secca era: i relay di
 * scoperta o li vedono tutti o non li vede nessuno. Ma per MESSAGGI DI GRUPPO e
 * SEGNALAZIONE DI CHIAMATA quei relay non sono una comodità: sono l'unico punto
 * d'incontro fra due utenti con liste relay diverse. È scritto nel gemello web,
 * dove la scelta era esplicita — «Pubblicare solo su this.relays faceva sì che
 * chi era su relay diversi non li ricevesse mai» — e vale identico qui. Questi
 * due casi sono `BRIDGE`: contenuto personale che resta largo, con la
 * motivazione scritta invece che implicita, perché la consegna di un messaggio
 * viene prima del metadato.
 *
 * Tutto il resto è stretto: la sottoscrizione dei gift wrap (che è il pezzo che
 * l'audit indica per nome), le liste cifrate personali, le copie per sé e la
 * copia al destinatario — che viaggia comunque sui DM-relay dichiarati nel suo
 * `kind:10050`, quindi non dipende dal relay di scoperta per arrivare.
 */

/** Chi può vedere una REQ o un EVENT. */
enum class Ambito {
    /** Metadati pubblici per natura: profilo, lista relay NIP-65, lista relay DM. */
    PUBBLICO,

    /**
     * Contenuto personale che deve poter INCONTRARE un altro peer: messaggi e
     * metadati di gruppo, segnalazione delle chiamate.
     *
     * I relay di scoperta sono, di fatto, l'unico punto d'incontro fra due utenti
     * con liste relay diverse. Sono messaggi: la consegna viene prima del
     * metadato, e questa eccezione è nominata qui per non essere una svista.
     */
    BRIDGE,

    /** Tutto il resto: gift wrap, liste cifrate, copie per sé. Mai ai relay di scoperta. */
    PERSONALE,
}

/**
 * I kind pubblici per natura, e la ragione di ciascuno.
 *
 *  - `0` — profilo (nome, avatar, nip05): è la ragione per cui i relay di
 *    scoperta esistono, e cercare il profilo di uno sconosciuto richiede di
 *    chiederlo a qualcuno che indicizza mezza rete;
 *  - `10002` — lista relay NIP-65 dell'utente: serve agli altri per trovarlo;
 *  - `10050` — lista relay DM (NIP-17): serve ai MITTENTI per sapere dove
 *    recapitare. Toglierla dalla scoperta renderebbe irraggiungibile chi non è
 *    ancora un contatto, che è il contrario dello scopo del kind.
 *
 * Nessun altro kind è pubblico. `kind:3` (lista contatti in chiaro) non è usato
 * da questa app — la rubrica è `kind:30000` cifrata — e se un giorno lo fosse
 * andrebbe aggiunto qui **con la sua motivazione**, non dato per scontato.
 */
val KIND_PUBBLICI: Set<Int> = setOf(0, 10002, 10050)

/**
 * I kind personali che devono però restare raggiungibili fra peer diversi.
 *
 *  - `1060` — messaggio di gruppo (Tipo B);
 *  - `39100`, `39101` — metadati del gruppo (roster, chiavi);
 *  - `21059` — `EphemeralWrap.WRAP_KIND`, la busta della segnalazione di
 *    chiamata (squillo, offerta, risposta, "ho risposto io").
 *
 * Sono le due funzioni in cui il relay di scoperta non è una comodità ma la
 * condizione perché la cosa funzioni fra estranei. Aggiungere un kind qui è una
 * decisione di privacy: va scritto il perché.
 */
val KIND_BRIDGE: Set<Int> = setOf(1060, 39100, 39101, 21059)

/** L'ambito di un kind. Tutto ciò che non è nei due elenchi è personale. */
fun ambitoDelKind(kind: Int): Ambito = when (kind) {
    in KIND_PUBBLICI -> Ambito.PUBBLICO
    in KIND_BRIDGE -> Ambito.BRIDGE
    else -> Ambito.PERSONALE
}

/**
 * L'ambito di una REQ, dai suoi `kinds`.
 *
 * Vince il criterio più restrittivo, e non dipende dall'ordine: una REQ che
 * chiede `[0, 1059]` non è una richiesta di profili, è una richiesta mista, e va
 * trattata come personale. Un KIND_BRIDGE in mezzo a kind pubblici la porta a
 * BRIDGE, non a PUBBLICO.
 */
fun ambitoDelFiltro(filter: Map<String, Any>): Ambito {
    val kinds = filter["kinds"] as? List<*> ?: return Ambito.PERSONALE
    if (kinds.isEmpty()) return Ambito.PERSONALE
    val ambiti = kinds.map { k ->
        val n = (k as? Number)?.toInt() ?: return Ambito.PERSONALE
        ambitoDelKind(n)
    }
    return when {
        Ambito.PERSONALE in ambiti -> Ambito.PERSONALE
        Ambito.BRIDGE in ambiti -> Ambito.BRIDGE
        else -> Ambito.PUBBLICO
    }
}

/**
 * I relay a cui può essere inviata una REQ o un EVENT di questo ambito.
 *
 * `PERSONALE` esclude i relay di scoperta; `PUBBLICO` e `BRIDGE` li includono
 * (per due ragioni diverse, vedi l'enum). I relay dell'utente e gli "extra"
 * (l'inbox personale) ci sono sempre: sono scelti dall'utente o sono il suo
 * spazio, non il punto d'incontro di nessuno.
 */
fun relayDestinatari(
    ambito: Ambito,
    userRelays: Set<String>,
    extraRelays: Set<String>,
    discoveryRelays: Collection<String>,
): Set<String> = when (ambito) {
    Ambito.PUBBLICO, Ambito.BRIDGE -> userRelays + extraRelays + discoveryRelays
    Ambito.PERSONALE -> userRelays + extraRelays
}

/** Una sottoscrizione attiva, con l'ambito deciso una volta sola. */
data class Sottoscrizione(
    val filter: Map<String, Any>,
    val ambito: Ambito = ambitoDelFiltro(filter),
)

/**
 * Kind di gruppo Tipo B: vivono sui relay utente/discovery, non sull'inbox
 * personale (che accetta solo eventi del titolare, kind:1059 e kind:21059).
 */
private val KIND_GRUPPO_BRIDGE: Set<Int> = setOf(1060, 39100, 39101)

/**
 * True se la REQ puo' essere inviata anche all'inbox personale (`extraRelays`).
 * Esclude profili/NIP-65/liste DM altrui (`KIND_PUBBLICI`, che possono avere
 * decine di `authors` saturando i 2 KB di attachment del Durable Object) e i
 * gruppi Tipo B (`KIND_GRUPPO_BRIDGE`, non conservati dall'inbox).
 */
fun sottoscrizioneAmmessaPerInbox(filter: Map<String, Any>): Boolean {
    val kinds = filter["kinds"] as? List<*> ?: return false
    if (kinds.isEmpty()) return false
    val ints = kinds.map { (it as? Number)?.toInt() ?: return false }
    return ints.all { k -> k !in KIND_PUBBLICI && k !in KIND_GRUPPO_BRIDGE }
}
