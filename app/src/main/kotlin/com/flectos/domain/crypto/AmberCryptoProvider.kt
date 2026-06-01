package com.flectos.domain.crypto

import android.content.Context
import android.net.Uri
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Provider crittografico per login Amber (NIP-55), via ContentResolver in background.
 *
 * A differenza del Web (window.nostr.nip44 in-process), su Android ogni operazione
 * crittografica con Amber passa per il signer esterno. Usiamo il ContentResolver
 * (content://<signerPackage>.<METHOD>) che risponde SENZA UI quando l'utente ha
 * concesso il permesso con "remember my choice" durante il login.
 *
 * La chiave privata NON entra mai in FLECTOS: resta dentro Amber.
 */
@Singleton
class AmberCryptoProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val keyManager: KeyManager
) {
    private val TAG = "AmberCrypto"

    class AmberRejectedException(method: String) :
        Exception("Amber ha rifiutato l'operazione: $method")

    class AmberUnavailableException(method: String) :
        Exception("Amber non ha risposto in background per $method " +
                "(permesso 'ricorda la mia scelta' non concesso?)")

    private fun signerAuthority(method: String): Uri {
        val pkg = keyManager.getSignerPackage()
        return Uri.parse("content://$pkg.$method")
    }

    /**
     * Esegue una query al ContentProvider di Amber e restituisce la colonna richiesta.
     */
    private fun query(
        method: String,
        projection: List<String>,
        column: String = "result"
    ): String {
        val uri = signerAuthority(method)
        val cursor = context.contentResolver.query(
            uri,
            projection.toTypedArray(),
            null,
            null,
            null
        ) ?: run {
            Log.w(TAG, "[$method] ContentResolver ha restituito null")
            throw AmberUnavailableException(method)
        }

        cursor.use { c ->
            if (c.getColumnIndex("rejected") > -1) {
                Log.w(TAG, "[$method] Amber ha restituito 'rejected'")
                throw AmberRejectedException(method)
            }
            if (!c.moveToFirst()) {
                throw AmberUnavailableException(method)
            }
            val idx = c.getColumnIndex(column)
            if (idx < 0) throw AmberUnavailableException(method)
            return c.getString(idx)
        }
    }

    /** Cifra [plaintext] verso [recipientPubkeyHex] (NIP-44 v2) tramite Amber. */
    fun nip44Encrypt(plaintext: String, recipientPubkeyHex: String): String {
        val user = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey utente")
        return query(
            method = "NIP44_ENCRYPT",
            projection = listOf(plaintext, recipientPubkeyHex, user)
        )
    }

    /** Decifra [ciphertext] proveniente da [senderPubkeyHex] (NIP-44 v2) tramite Amber. */
    fun nip44Decrypt(ciphertext: String, senderPubkeyHex: String): String {
        val user = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey utente")
        return query(
            method = "NIP44_DECRYPT",
            projection = listOf(ciphertext, senderPubkeyHex, user)
        )
    }

    /**
     * Firma un evento NIP-01. [eventJson] è l'evento serializzato (senza id/sig,
     * Amber li calcola). Restituisce il JSON dell'evento firmato (colonna "event").
     */
    fun signEvent(eventJson: String): String {
        val user = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey utente")
        return query(
            method = "SIGN_EVENT",
            projection = listOf(eventJson, "", user),
            column = "event"
        )
    }

    /** True se il login corrente usa Amber. */
    fun isActive(): Boolean = keyManager.isAmberLogin()
}
