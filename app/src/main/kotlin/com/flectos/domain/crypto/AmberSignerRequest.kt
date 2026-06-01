package com.flectos.domain.crypto

import kotlinx.coroutines.CompletableDeferred

/** Tipo di operazione crittografica delegata ad Amber. */
enum class AmberOp { SIGN_EVENT, NIP44_ENCRYPT, NIP44_DECRYPT }

/**
 * Una richiesta di firma/cifratura in attesa di fallback foreground.
 * payload      = evento JSON (SIGN_EVENT) o testo (encrypt/decrypt)
 * counterparty = pubkey hex della controparte (encrypt: destinatario, decrypt: mittente);
 *                ignorato per SIGN_EVENT
 * deferred     = completata da MainActivity col risultato (event JSON / testo) o con eccezione
 */
data class AmberSignerRequest(
    val id: String,
    val op: AmberOp,
    val payload: String,
    val counterparty: String,
    val deferred: CompletableDeferred<String>
)
