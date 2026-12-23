package com.flectos.domain.crypto

import android.util.Log
import com.flectos.domain.model.NostrEvent
import com.google.gson.GsonBuilder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Punto di contatto unico con Amber (NIP-55) per TUTTE le operazioni crittografiche.
 *
 * Strategia (background-first):
 *  1) prova il ContentResolver in background (AmberCryptoProvider) — nessuna UI;
 *  2) se Amber non ha il permesso memorizzato → ContentResolver torna null →
 *     accoda una richiesta foreground e sospende finché MainActivity non lancia
 *     l'Intent verso Amber e ne raccoglie il risultato.
 *
 * Dopo che l'utente spunta "ricorda la mia scelta" sul primo prompt foreground,
 * Amber risponde in background a tutte le operazioni successive (storico incluso).
 *
 * La chiave privata non entra MAI nel processo di FLECTOS.
 */
@Singleton
class AmberSignerManager @Inject constructor(
    private val provider: AmberCryptoProvider,
    private val keyManager: KeyManager
) {
    private val TAG = "AmberSigner"

    /**
     * Una sola richiesta foreground per volta.
     *
     * MainActivity ha UN solo slot `pending` e rifiuta all'istante chi arriva
     * mentre e' occupato. Durante una chiamata i candidate ICE partono in
     * parallelo — `scope.launch { send(...) }` uno per candidate — quindi si
     * respingevano a vicenda e i segnali andavano persi in silenzio.
     *
     * Qui si mettono in fila invece di fallire. Non e' la soluzione al problema
     * di fondo, che sono i permessi mancanti (vedi AmberSignerUtil): e' la rete
     * di sicurezza per quando il percorso background non e' disponibile lo
     * stesso. Il timeout di 30s sotto garantisce che la fila non si blocchi.
     */
    private val foregroundLock = Mutex()

    private val _requests = MutableSharedFlow<AmberSignerRequest>(extraBufferCapacity = 16)
    /** MainActivity osserva questo flow e gestisce il fallback foreground. */
    val requests: SharedFlow<AmberSignerRequest> = _requests.asSharedFlow()

    // Stesso Gson del percorso NIP-46: parsing dei due eventi (template e
    // risposta) senza HTML-escaping, così il `content` resta quello che è.
    private val gson = GsonBuilder().disableHtmlEscaping().create()

    /**
     * Firma un evento NIP-01 (senza id/sig). Ritorna il JSON firmato completo.
     *
     * FL-38 (audit 2026-09-21): Amber è un'app di TERZI. Il percorso NIP-55
     * (ContentResolver o Intent) non legava la risposta alla richiesta: si
     * pubblicava ciò che tornava. Un Amber che restituisse un altro `kind`, un
     * altro `content` o un evento di un'ALTRA chiave non sarebbe stato notato da
     * nessuno. [firmaLegata] fa il confronto e fallisce chiuso; vedi
     * `SignerLegame.kt` per cosa si accetta e cosa no (`created_at` riscritto e
     * tag in più sono leciti).
     */
    suspend fun signEvent(eventJson: String): String {
        val risposta = runOrFallback(AmberOp.SIGN_EVENT, eventJson, counterparty = "") {
            provider.signEvent(eventJson)
        }
        firmaLegata(
            template = gson.fromJson(eventJson, NostrEvent::class.java),
            firmato = gson.fromJson(risposta, NostrEvent::class.java),
            pubkeyAttesa = keyManager.getPublicKeyHex() ?: error("Amber: nessuna identita' attiva"),
        )
        return risposta
    }

    /** Cifra NIP-44 verso [recipientPubkeyHex]. */
    suspend fun nip44Encrypt(plaintext: String, recipientPubkeyHex: String): String =
        runOrFallback(AmberOp.NIP44_ENCRYPT, plaintext, recipientPubkeyHex) {
            provider.nip44Encrypt(plaintext, recipientPubkeyHex)
        }

    /** Decifra NIP-44 da [senderPubkeyHex]. */
    suspend fun nip44Decrypt(ciphertext: String, senderPubkeyHex: String): String =
        runOrFallback(AmberOp.NIP44_DECRYPT, ciphertext, senderPubkeyHex) {
            provider.nip44Decrypt(ciphertext, senderPubkeyHex)
        }

    /**
     * Prova prima il background; su AmberUnavailableException (permesso non
     * memorizzato) ricade sul foreground via coda. AmberRejectedException NON
     * fa fallback: l'utente ha scelto di rifiutare sempre.
     */
    private suspend fun runOrFallback(
        op: AmberOp,
        payload: String,
        counterparty: String,
        background: () -> String
    ): String {
        return try {
            background()
        } catch (e: AmberCryptoProvider.AmberUnavailableException) {
            Log.i(TAG, "[$op] background non disponibile → fallback foreground")
            requestForeground(op, payload, counterparty)
        }
        // AmberRejectedException si propaga: niente fallback su rifiuto permanente.
    }

    private suspend fun requestForeground(
        op: AmberOp,
        payload: String,
        counterparty: String
    ): String = foregroundLock.withLock {
        val deferred = CompletableDeferred<String>()
        val req = AmberSignerRequest(
            id = UUID.randomUUID().toString(),
            op = op,
            payload = payload,
            counterparty = counterparty,
            deferred = deferred
        )
        // Se nessuno è in ascolto (app in background, nessuna Activity), fallisce
        // in modo pulito invece di sospendere all'infinito.
        if (!_requests.tryEmit(req)) {
            throw AmberCryptoProvider.AmberUnavailableException(op.name)
        }
        // tryEmit() ritorna true anche senza subscriber: aggiungiamo un timeout
        // così se MainActivity non è in foreground la coroutine non resta appesa
        // e il chiamante riceve AmberUnavailableException (→ notifica generica).
        withTimeoutOrNull(30_000L) { deferred.await() }
            ?: throw AmberCryptoProvider.AmberUnavailableException(op.name)
    }

    fun signerPackage(): String = keyManager.getSignerPackage()
    fun userPubkeyHex(): String? = keyManager.getPublicKeyHex()
}
