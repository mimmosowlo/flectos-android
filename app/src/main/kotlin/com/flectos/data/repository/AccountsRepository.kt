package com.flectos.data.repository

import android.content.Context
import com.flectos.data.local.SecurePreferences
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.LoginMethod
import com.flectos.domain.crypto.KeystoreSecretCrypto
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Registro multi-account (parità col partizionamento per-identità del web).
 *
 * KeyManager conserva SOLO l'identità attiva. Questo repository conserva lo
 * SNAPSHOT cifrato delle credenziali di OGNI account (chiave privata per nsec/
 * generated, package per Amber, sessione per NIP-46), così lo switch può
 * ripristinare l'identità scelta come attiva senza doverla re-inserire.
 *
 * Store dedicato (SecurePreferences, AndroidKeyStore) separato da quello di
 * KeyManager: il logout/clear di KeyManager NON deve svuotare il registro.
 */
@Singleton
class AccountsRepository @Inject constructor(
    @ApplicationContext context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
    private val keyManager: KeyManager,
) {
    private val prefs = SecurePreferences(context, PREFS_NAME, keystoreCrypto)
    private val gson = Gson()

    /** Snapshot di un account. I campi segreti sono a riposo nello store cifrato. */
    data class Account(
        val pubkeyHex: String,
        val method: String,          // GENERATED | NSEC | AMBER | NIP46
        val addedAt: Long,
        // Nome del file DB SQLCipher dell'account. Il PRIMO account eredita il DB
        // storico "flectos.db" (nessuna migrazione/rename → zero rischio perdita
        // dati); gli account successivi ottengono un file per-pubkey.
        val dbName: String = LEGACY_DB_NAME,
        val privateKeyHex: String? = null,
        val signerPackage: String? = null,
        val nip46ClientSecret: String? = null,
        val nip46BunkerPubkey: String? = null,
        val nip46RelayUrl: String? = null,
        val nip46BunkerSecret: String? = null,
    )

    /**
     * Account registrati, scartando le voci illeggibili.
     *
     * Il filtro non è paranoia: Gson popola i campi per REFLECTION e non rispetta la
     * non-nullabilità di Kotlin, quindi può restituire un `Account` con `pubkeyHex`
     * null senza lanciare nulla. È successo davvero — finché le regole R8 non
     * proteggevano questa classe, i nomi dei campi venivano offuscati e il JSON
     * salvato aveva chiavi tipo `{"a":…}`. Rese le regole corrette, quel JSON non
     * corrisponde più a nulla: ogni campo torna null e il primo uso (npubShort nelle
     * Impostazioni) esplodeva con NullPointerException a ogni apertura.
     *
     * Le voci non valide si scartano: l'identità attiva viene ri-registrata da
     * registerActive(), gli altri account si rifanno con un login. Meglio perdere il
     * registro che l'app.
     */
    fun list(): List<Account> {
        val json = prefs.getString(KEY_ACCOUNTS, null) ?: return emptyList()
        val parsed: List<Account?> = runCatching {
            gson.fromJson<List<Account?>>(json, object : TypeToken<List<Account?>>() {}.type)
        }.getOrNull() ?: return emptyList()
        @Suppress("SENSELESS_COMPARISON")
        return parsed.filterNotNull().filter { acc ->
            acc.pubkeyHex != null && HEX64.matches(acc.pubkeyHex) && acc.method != null
        }
    }

    fun activePubkey(): String? = prefs.getString(KEY_ACTIVE, null)

    fun get(pubkeyHex: String): Account? = list().firstOrNull { it.pubkeyHex == pubkeyHex }

    fun count(): Int = list().size

    /**
     * Registra (o aggiorna) l'identità ATTUALMENTE attiva in KeyManager come
     * account nel registro, e la marca come attiva. Da chiamare dopo ogni login.
     */
    /** Nome DB dell'account attivo (fallback: DB storico). Usato per aprire il DB giusto. */
    fun activeDbName(): String {
        val active = activePubkey() ?: return LEGACY_DB_NAME
        return get(active)?.dbName ?: LEGACY_DB_NAME
    }

    fun registerActive() {
        val pub = keyManager.getPublicKeyHex() ?: return
        val method = keyManager.getLoginMethod()
        // dbName: mantieni quello già assegnato (re-login); altrimenti il primo
        // account eredita "flectos.db", i successivi un file per-pubkey.
        val existing = get(pub)
        val dbName = existing?.dbName ?: if (list().none { it.dbName == LEGACY_DB_NAME }) {
            LEGACY_DB_NAME
        } else {
            "flectos-${pub.take(16)}.db"
        }
        val snapshot = Account(
            pubkeyHex = pub,
            method = method.name,
            addedAt = existing?.addedAt ?: (System.currentTimeMillis() / 1000),
            dbName = dbName,
            privateKeyHex = keyManager.getPrivateKeyHex(),
            signerPackage = if (keyManager.isAmberLogin()) keyManager.getSignerPackage() else null,
            nip46ClientSecret = keyManager.getNip46ClientSecret(),
            nip46BunkerPubkey = keyManager.getNip46BunkerPubkey(),
            nip46RelayUrl = keyManager.getNip46RelayUrl(),
            nip46BunkerSecret = keyManager.getNip46BunkerSecret(),
        )
        val updated = list().filter { it.pubkeyHex != pub } + snapshot
        persist(updated, active = pub)
    }

    /** Rimuove un account dal registro (senza toccare il suo DB). */
    fun remove(pubkeyHex: String) {
        val updated = list().filter { it.pubkeyHex != pubkeyHex }
        val active = activePubkey()?.takeIf { it != pubkeyHex }
        persist(updated, active = active)
    }

    fun setActive(pubkeyHex: String) {
        if (list().any { it.pubkeyHex == pubkeyHex }) {
            prefs.edit().putString(KEY_ACTIVE, pubkeyHex).commit()
        }
    }

    /**
     * Attiva l'account [pubkeyHex]: ripristina le sue credenziali nello slot attivo
     * di KeyManager e lo marca attivo. L'app va poi RIAVVIATA perché il DB punti a
     * questa identità. Ritorna false se l'account non è nel registro.
     */
    fun activate(pubkeyHex: String): Boolean {
        val acc = get(pubkeyHex) ?: return false
        keyManager.activateAccount(
            pubkeyHex = acc.pubkeyHex,
            method = runCatching { LoginMethod.valueOf(acc.method) }.getOrDefault(LoginMethod.GENERATED),
            privateKeyHex = acc.privateKeyHex,
            signerPackage = acc.signerPackage,
            nip46ClientSecret = acc.nip46ClientSecret,
            nip46BunkerPubkey = acc.nip46BunkerPubkey,
            nip46RelayUrl = acc.nip46RelayUrl,
            nip46BunkerSecret = acc.nip46BunkerSecret,
        )
        setActive(pubkeyHex)
        return true
    }

    private fun persist(accounts: List<Account>, active: String?) {
        val editor = prefs.edit().putString(KEY_ACCOUNTS, gson.toJson(accounts))
        if (active != null) editor.putString(KEY_ACTIVE, active) else editor.remove(KEY_ACTIVE)
        editor.commit()
    }

    companion object {
        private const val PREFS_NAME = "flectos_accounts_v1"
        private const val KEY_ACCOUNTS = "accounts_json"
        private const val KEY_ACTIVE = "active_pubkey"
        /** DB storico single-account: ereditato dal primo account (no migrazione). */
        const val LEGACY_DB_NAME = "flectos.db"
        private val HEX64 = Regex("^[0-9a-f]{64}$", RegexOption.IGNORE_CASE)
    }
}
