package com.flectos.data.local

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Base64
import android.util.Log
import com.flectos.domain.crypto.KeystoreKeyMissingException
import com.flectos.domain.crypto.KeystoreSecretCrypto
import javax.crypto.AEADBadTagException

/**
 * Store chiave-valore cifrato, rimpiazzo di `EncryptedSharedPreferences`.
 *
 * I valori sono cifrati con AES-256-GCM tramite [KeystoreSecretCrypto] (chiave
 * nell'AndroidKeyStore) e salvati come Base64 in un normale [SharedPreferences].
 * I NOMI delle chiavi restano in chiaro: sono costanti note ("private_key_hex", …),
 * non contengono informazioni sensibili.
 *
 * Rispetto a EncryptedSharedPreferences (Tink) elimina la fragilità del keyset che
 * causava crash loop: un file di prefs normale non si corrompe allo stesso modo, e
 * una eventuale perdita della chiave Keystore produce un fallimento di decrypt
 * GESTITO distinguendo errori permanenti da errori Keystore/Binder transitori.
 *
 * Espone il sottoinsieme dell'API di SharedPreferences usato da KeyManager
 * (contains/getString/readStringResult/edit) così la migrazione è drop-in lato chiamante.
 */
class SecurePreferences(
    context: Context,
    name: String,
    private val crypto: KeystoreSecretCrypto,
) {
    private val sp: SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    sealed interface ReadResult {
        data object Missing : ReadResult
        data class Ok(val value: String) : ReadResult
        data class PermanentFailure(val cause: Throwable) : ReadResult
        data class TransientFailure(val cause: Throwable) : ReadResult
    }

    companion object {
        private const val TAG = "SecurePreferences"
        private const val TRANSIENT_RETRY_DELAY_MS = 20L

        internal fun isPermanentFailure(e: Throwable): Boolean =
            e is AEADBadTagException ||
                e is KeyPermanentlyInvalidatedException ||
                e is KeystoreKeyMissingException ||
                e is IllegalArgumentException
    }

    fun contains(key: String): Boolean = sp.contains(key)

    fun readStringResult(key: String): ReadResult {
        val stored = sp.getString(key, null) ?: return ReadResult.Missing
        val raw = try {
            Base64.decode(stored, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, "Base64 non valido per voce cifrata", e)
            return ReadResult.PermanentFailure(e)
        }
        var lastError: Throwable? = null
        for (attempt in 0..1) {
            try {
                return ReadResult.Ok(String(crypto.decrypt(raw), Charsets.UTF_8))
            } catch (e: Throwable) {
                if (isPermanentFailure(e)) {
                    Log.e(TAG, "Decrypt fallito permanentemente per voce cifrata", e)
                    return ReadResult.PermanentFailure(e)
                }
                lastError = e
                if (attempt == 0) {
                    runCatching { Thread.sleep(TRANSIENT_RETRY_DELAY_MS) }
                }
            }
        }
        val err = lastError ?: IllegalStateException("Keystore transiently unavailable")
        Log.w(TAG, "Decrypt fallito temporaneamente (dato preservato)", err)
        return ReadResult.TransientFailure(err)
    }

    fun getString(key: String, default: String? = null): String? = when (val res = readStringResult(key)) {
        is ReadResult.Ok -> res.value
        ReadResult.Missing, is ReadResult.PermanentFailure, is ReadResult.TransientFailure -> default
    }

    fun edit(): Editor = Editor()

    inner class Editor {
        private val puts = LinkedHashMap<String, String>()
        private val removes = LinkedHashSet<String>()
        private var clearAll = false

        fun putString(key: String, value: String): Editor {
            puts[key] = value
            removes.remove(key)
            return this
        }

        fun remove(key: String): Editor {
            removes.add(key)
            puts.remove(key)
            return this
        }

        fun clear(): Editor {
            clearAll = true
            return this
        }

        fun commit(): Boolean = applyTo(sp.edit()).commit()

        fun apply() = applyTo(sp.edit()).apply()

        private fun applyTo(editor: SharedPreferences.Editor): SharedPreferences.Editor {
            if (clearAll) editor.clear()
            for ((key, value) in puts) {
                val blob = crypto.encrypt(value.toByteArray(Charsets.UTF_8))
                editor.putString(key, Base64.encodeToString(blob, Base64.NO_WRAP))
            }
            for (key in removes) editor.remove(key)
            return editor
        }
    }
}
