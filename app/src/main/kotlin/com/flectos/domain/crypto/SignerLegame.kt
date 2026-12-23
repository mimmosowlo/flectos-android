package com.flectos.domain.crypto

import androidx.annotation.StringRes
import com.flectos.R
import com.flectos.domain.model.NostrEvent

/**
 * FL-38 e FL-44 (audit 2026-09-21): le risposte di un signer ESTERNO vanno legate
 * alla richiesta che le ha causate, e gli eventi di trasporto NIP-46 vanno
 * autenticati prima di consumarli.
 *
 * Il signer (Amber via Intent, un bunker NIP-46, un'estensione) è un'app di
 * TERZI scelta dall'utente: la sua risposta non è verificabile da fuori. Fino a
 * qui `sign_event` mandava un template e si pubblicava ciò che tornava —
 * un altro `kind`, un altro `content`, o un evento firmato da un'ALTRA chiave
 * sarebbero passati come "la richiesta che credevamo di aver fatto". E gli
 * eventi kind:24133 del canale NIP-46 venivano consumati senza verificare
 * firma e id: si confrontava solo il campo `pubkey`, che è testo scritto dal
 * mittente.
 *
 * Questo file è il gemello Android di `src/lib/nostr/nip46Legame.ts` del web
 * (FL-31): le due implementazioni devono restare d'accordo su cosa si accetta
 * e cosa no. La parte che DECIDE è pura, quindi si prova con un test normale
 * invece che con un relay o un signer veri.
 *
 * ── Cosa si controlla, e cosa NO ──────────────────────────────────────────
 *
 * SI controlla (vedi [legaEventoAllaRichiesta]):
 *  - `pubkey` = quella dell'identità;
 *  - `kind` e `content` = quelli richiesti;
 *  - i TAG richiesti sono tutti presenti (sottoinsieme);
 *  - `created_at` identico per metadata e roster dei gruppi grandi (39100/39101):
 *    è la posizione richiesta nella timeline anti-replay, non un dettaglio del signer.
 *
 * NON si controlla, ed è deliberato:
 *  - `created_at` degli ALTRI kind: resta compatibile con i signer che lo
 *    riscrivono al momento della firma;
 *  - i tag IN PIÙ: alcuni signer aggiungono un tag proprio (`client`, `nonce`) e
 *    rifiutarli romperebbe la firma su un comportamento previsto dal protocollo;
 *  - la FIRMA dell'evento INTERNO con verifica completa dell'id: un signer che
 *    serializza in modo diverso (Gson con HTML-escaping di `=`) produrrebbe un
 *    id che non ricalcola, e `verifyFully` lo rifiuterebbe — cioè romperemmo la
 *    firma di client legittimi per una proprietà che il canale già garantisce
 *    (la risposta arriva cifrata NIP-44 e firmata dal bunker). Il gemello web
 *    ha preso la stessa decisione, per la stessa ragione.
 *
 * `NostrEventVerifier` è già usato altrove nel repo per gli eventi in ingresso:
 * qui resta l'unica autorità su "firma e id", non se ne riscrive la matematica.
 */

/** Perché una risposta firmata è stata rifiutata: un CODICE, non una frase. */
enum class MotivoLegame { PUBKEY, KIND, CONTENT, TAG, CREATED_AT }

/** Esito del legame risposta ↔ richiesta. */
sealed interface EsitoLegame {
    /** L'evento firmato è quello richiesto, per questa identità. */
    data object Ok : EsitoLegame

    /** Non lo è: [motivo] dice quale confronto ha fallito (per il log). */
    data class Rifiutato(val motivo: MotivoLegame) : EsitoLegame
}

/**
 * L'evento firmato corrisponde alla richiesta fatta a QUESTA identità?
 *
 * Funzione PURA: si prova senza signer, senza relay e senza cifratura, ed è la
 * proprietà che deve restare vera.
 */
fun legaEventoAllaRichiesta(
    template: NostrEvent,
    firmato: NostrEvent,
    pubkeyAttesa: String,
): EsitoLegame {
    // Una `pubkeyAttesa` vuota non è una identità: senza, il confronto
    // accetterebbe qualunque evento con `pubkey` vuota. Si fallisce chiuso.
    if (pubkeyAttesa.isBlank() || !firmato.pubkey.equals(pubkeyAttesa, ignoreCase = true)) {
        return EsitoLegame.Rifiutato(MotivoLegame.PUBKEY)
    }
    if (firmato.kind != template.kind) return EsitoLegame.Rifiutato(MotivoLegame.KIND)
    if (firmato.content != template.content) return EsitoLegame.Rifiutato(MotivoLegame.CONTENT)
    if (template.kind in setOf(39100, 39101) && firmato.createdAt != template.createdAt) {
        return EsitoLegame.Rifiutato(MotivoLegame.CREATED_AT)
    }

    // Sottoinsieme, non uguaglianza: ogni tag chiesto deve esserci, quelli in
    // più sono ammessi (vedi il commento in testa). Il separatore NUL evita che
    // due tag diversi concatenati combacino per caso.
    val presenti = firmato.tags.map { it.joinToString("\u0000") }.toHashSet()
    for (tag in template.tags) {
        if (tag.joinToString("\u0000") !in presenti) return EsitoLegame.Rifiutato(MotivoLegame.TAG)
    }
    return EsitoLegame.Ok
}

/** Perché un evento di trasporto NIP-46 è stato scartato. */
enum class MotivoTrasporto { FIRMA, ID, AUTORE }

/** Esito della verifica di un evento di trasporto. */
sealed interface EsitoTrasporto {
    data object Ok : EsitoTrasporto
    data class Rifiutato(val motivo: MotivoTrasporto) : EsitoTrasporto
}

/**
 * L'evento di trasporto (kind:24133) è autentico, e viene da chi ci aspettiamo?
 *
 * FL-44: prima si leggeva solo `event.pubkey`, cioè un campo che chiunque può
 * scrivere. La firma va verificata SULL'ID RICALCOLATO, non solo su quello
 * dichiarato: quella è la differenza fra "l'ha firmato lui" e "l'ha firmato lui
 * ma il contenuto l'ho messo io". `NostrEventVerifier` fa esattamente questo ed
 * è già la funzione con cui si verificano gli eventi dei relay.
 *
 * La verifica è `NostrEventVerifier.verifyFully` (firma + id canonico): la stessa
 * applicata agli eventi dei relay.
 *
 * [autoreAtteso] è il bunker della sessione. Durante il pairing il bunker non è
 * ancora noto e vale `null`: l'autore non si può confrontare con niente, ma la
 * FIRMA sì, e si verifica lo stesso. A legare il pairing resta il secret (vedi
 * `Nip46SignerManager.parseDecrypted`).
 */
fun trasportoAttendibile(event: NostrEvent, autoreAtteso: String?): EsitoTrasporto {
    // La DECISIONE è di `verifyFully`, non una ricostruzione locale dei suoi due
    // passi: "firma + id ricalcolato" è una regola sola, e una seconda copia qui
    // dentro sarebbe la copia che un giorno resta indietro. `verifySignature` si
    // richiama solo per distinguere il MOTIVO quando la verifica fallisce —
    // informazione per il log, non per la decisione.
    if (!NostrEventVerifier.verifyFully(event)) {
        return EsitoTrasporto.Rifiutato(
            if (NostrEventVerifier.verifySignature(event)) MotivoTrasporto.ID else MotivoTrasporto.FIRMA,
        )
    }
    if (autoreAtteso != null && !event.pubkey.equals(autoreAtteso, ignoreCase = true)) {
        return EsitoTrasporto.Rifiutato(MotivoTrasporto.AUTORE)
    }
    return EsitoTrasporto.Ok
}

/**
 * L'`id` di una risposta è quello di una richiesta ANCORA in attesa?
 *
 * È il binding che impedisce di attribuire un `result`/`error` a una richiesta
 * qualunque: senza, una risposta con un id mai emesso (o già scaduto) potrebbe
 * completare una richiesta diversa. `null`/vuoto non è un id: si rifiuta.
 */
fun rispostaCorrelata(idRisposta: String?, richiesteInAttesa: Collection<String>): Boolean =
    !idRisposta.isNullOrEmpty() && idRisposta in richiesteInAttesa

/**
 * La risposta firmata non è quella richiesta: fail-closed.
 *
 * [messaggio] è un ID di risorsa, non una frase: viene da un signer di terzi e
 * finisce a schermo, quindi deve seguire la lingua dell'utente (vedi
 * `ErroreUi`). [motivo] resta per il log, dove un codice si confronta e una
 * frase tradotta no.
 */
class SignerResponseMismatchException(
    @StringRes val messaggio: Int,
    val motivo: MotivoLegame,
) : IllegalStateException("signer response mismatch: ${motivo.name.lowercase()}")

/**
 * Applica la decisione di [legaEventoAllaRichiesta] e FALLISCE CHIUSO.
 *
 * È la funzione che i due percorsi esterni (`Nip46SignerManager` e
 * `AmberSignerManager`) chiamano dopo aver parsato i due JSON: pubblicare un
 * evento che non è quello richiesto è peggio che non pubblicare niente, perché
 * nessuno se ne accorgerebbe. Esposta per il test, come `firmaLegata` del
 * gemello web.
 */
fun firmaLegata(template: NostrEvent, firmato: NostrEvent, pubkeyAttesa: String): NostrEvent =
    when (val esito = legaEventoAllaRichiesta(template, firmato, pubkeyAttesa)) {
        EsitoLegame.Ok -> firmato
        is EsitoLegame.Rifiutato -> throw SignerResponseMismatchException(
            if (esito.motivo == MotivoLegame.CREATED_AT) R.string.signer_error_group_timestamp
            else R.string.signer_error_response_mismatch,
            esito.motivo,
        )
    }
