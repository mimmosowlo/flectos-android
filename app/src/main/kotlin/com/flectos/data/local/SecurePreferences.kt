package com.flectos.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import com.flectos.domain.crypto.KeystoreSecretCrypto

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
 * GESTITO (valore -> null), non un'eccezione non catturata all'apertura dello store.
 *
 * Espone il sottoinsieme dell'API di SharedPreferences usato da KeyManager
 * (contains/getString/edit) così la migrazione è drop-in lato chiamante.
 */
class SecurePreferences(
    context: Context,
    name: String,
    private val crypto: KeystoreSecretCrypto,
) {
    private val sp: SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "SecurePreferences"
    }

    fun contains(key: String): Boolean = sp.contains(key)

    fun getString(key: String, default: String? = null): String? {
        val stored = sp.getString(key, null) ?: return default
        return try {
            String(crypto.decrypt(Base64.decode(stored, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Throwable) {
            // Chiave Keystore persa o valore manomesso/corrotto: degradiamo a null.
            // KeyManager interpreta "presente ma non decifrabile" come stato inutilizzabile
            // e forza un reset/re-login, invece di propagare un crash.
            Log.e(TAG, "Decrypt fallito per voce cifrata", e)
            null
        }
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
