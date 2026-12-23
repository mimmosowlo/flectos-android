package com.flectos.domain.groups

/**
 * Decisione pura, spec 1:1 con il web (`replaceableSyncStore.shouldApplyReplaceable`).
 *
 * Un relay malevolo (o semplicemente disallineato) può ri-servire una VECCHIA versione
 * firmata di un evento replaceable/addressable — kind:39100/39101 di gruppo, mute
 * list NIP-51 kind:10000, rubrica kind:30000, nickname kind:30078 — e un client che
 * la ri-applica torna a uno stato superato (es. un membro rimosso che "rientra"
 * nella lista, un blocco annullato che ricompare). Regola: una versione si adotta
 * solo se il suo `created_at` è STRETTAMENTE maggiore dell'ultimo applicato per
 * quella chiave.
 *
 * Limite noto (cfr. kimi_fix.md sezione "Limiti"): la protezione vale solo DOPO un
 * primo fetch onesto. Un device fresco (o storage perso) parte con applied={} e la
 * PRIMA versione ricevuta diventa la baseline — un relay malevolo che serve una
 * versione vecchia al primo sync vince se nessun relay onesto del set consegna la
 * più nuova nella stessa sessione. Il fetch multi-relay e l'adozione delle versioni
 * più nuove appena arrivano mitigano, non eliminano.
 */

/** Decidi se applicare un evento replaceable data l'ultimo [createdAt] adottato. */
fun shouldApplyReplaceable(
    lastApplied: Long?,
    createdAt: Long,
    nowSec: Long = System.currentTimeMillis() / 1000,
): Boolean =
    // Un evento datato nel futuro non si applica (audit 2026-12-05, A-SEC-11):
    // diventerebbe la baseline, e ogni aggiornamento vero — datato "adesso" —
    // risulterebbe più vecchio e verrebbe scartato finché quella data non passa.
    createdAt <= nowSec + MAX_FUTURE_SKEW_SEC &&
        (lastApplied == null || createdAt > lastApplied)

/** Tolleranza sugli orologi avanti: dieci minuti. */
const val MAX_FUTURE_SKEW_SEC = 600L

/**
 * Chiave di sync per i replaceable DI GRUPPO (kind:39100/39101): timeline UNICA
 * per gruppo, SENZA componente autore. Vedi il commento in cima al file per il
 * perché (anti-rollback cross-admin: con chiavi per-autore, un vecchio 39101 di
 * un admin B ri-servito da un relay DOPO una rimozione più recente di un admin A
 * verrebbe applicato replace-style e la annullerebbe). La LWW cross-admin per
 * created_at è la semantica NIP-01: l'update "soppresso" è genuinamente
 * superato e lo stato converge al prossimo update.
 */
fun groupReplaceableKey(groupId: String, kind: Int): String =
    "${groupId}:${kind}"

/**
 * Chiave di sync per i replaceable SCOPED PER OWNER (kind:10000 mute,
 * kind:30000 contatti, kind:30078 soprannomi, ecc.).
 *
 * A differenza di [groupReplaceableKey], qui l'owner è FONDAMENTALE nella
 * chiave: il replaceable ha un solo autore valido (noi stessi) e si applica al
 * nostro stato locale — uno stesso kind:10000 di un'identità B non c'entra con
 * la nostra identità A sullo stesso device. Per gli addressable (kind:30000,
 * kind:30078) il d-tag va aggiunto per disambiguare: stessa owner + stesso
 * kind ma d-tag diversi sono state distinti.
 *
 * Per i kind non-addressable (10000) il d-tag è null e la chiave è a 2 soli
 * componenti.
 */
fun npubReplaceableKey(ownerPubkey: String, kind: Int, dTag: String? = null): String =
    if (dTag == null) "${ownerPubkey}:${kind}" else "${ownerPubkey}:${kind}:${dTag}"