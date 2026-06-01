package com.flectos.domain.crypto

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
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

    private val _requests = MutableSharedFlow<AmberSignerRequest>(extraBufferCapacity = 16)
    /** MainActivity osserva questo flow e gestisce il fallback foreground. */
    val requests: SharedFlow<AmberSignerRequest> = _requests.asSharedFlow()

    /** Firma un evento NIP-01 (senza id/sig). Ritorna il JSON firmato completo. */
    suspend fun signEvent(eventJson: String): String =
        runOrFallback(AmberOp.SIGN_EVENT, eventJson, counterparty = "") {
            provider.signEvent(eventJson)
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
    ): String {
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
        return withTimeoutOrNull(30_000L) { deferred.await() }
            ?: throw AmberCryptoProvider.AmberUnavailableException(op.name)
    }

    fun signerPackage(): String = keyManager.getSignerPackage()
    fun userPubkeyHex(): String? = keyManager.getPublicKeyHex()
}
