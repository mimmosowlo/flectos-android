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

    /**
     * URI del ContentProvider del signer, DOPO aver verificato che quella
     * authority appartenga davvero al pacchetto atteso.
     *
     * `ContentResolver.query` instrada sull'AUTHORITY, non sul pacchetto: la
     * stringa `content://<pkg>.<metodo>` la può registrare chiunque, e non
     * c'era alcun `resolveContentProvider` da nessuna parte nel progetto. La
     * query trasporta plaintext o ciphertext e le due pubkey, quindi un
     * provider che risponde al posto di Amber li vede tutti.
     *
     * Normalmente Android rifiuta l'installazione di due app con la stessa
     * authority, il che rende l'attacco possibile solo se Amber NON è
     * installato — ma quella è una difesa di piattaforma, non nostra, e non è
     * dove va messo il controllo. Qui si chiede al sistema di chi è
     * l'authority e si rifiuta se la risposta non è il pacchetto atteso.
     */
    private fun signerAuthority(method: String): Uri {
        val pkg = keyManager.getSignerPackage()
        if (!AmberSignerUtil.isTrustedSignerInstalled(context, pkg)) {
            Log.e(TAG, "[$method] signer '$pkg' non verificato (certificato non corrispondente al pin A-SEC-5)")
            throw AmberUnavailableException(method)
        }
        val authority = "$pkg.$method"
        val info = context.packageManager.resolveContentProvider(authority, 0)
            ?: throw AmberUnavailableException(method)
        if (info.packageName != pkg) {
            Log.e(TAG, "[$method] authority '$authority' appartiene a ${info.packageName}, non a $pkg")
            throw AmberUnavailableException(method)
        }
        return Uri.parse("content://$authority")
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
