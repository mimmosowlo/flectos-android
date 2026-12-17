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
    /** Chi possiede il DB storico, se lo sappiamo. */
    private fun legacyDbOwner(): String? = prefs.getString(KEY_LEGACY_DB_OWNER, null)

    /** Nome DB per-identità, usato da chi non può ereditare quello storico. */
    private fun dbNameFor(pubkeyHex: String) = nomeDbPerPubkey(pubkeyHex)

    /**
     * Nome del file DB dell'account attivo.
     *
     * Regola di sicurezza: nessuna identità eredita [LEGACY_DB_NAME] alla cieca. La
     * passphrase SQLCipher è unica per l'app, quindi aprire il database di un'altra
     * identità non produce alcun errore — mostrerebbe semplicemente i suoi messaggi
     * sotto il pubkey sbagliato. È già successo: con il registro illeggibile, un
     * secondo account si è visto assegnare il DB del primo.
     */
    fun activeDbName(): String {
        val active = activePubkey() ?: return LEGACY_DB_NAME
        get(active)?.dbName?.let { return it }
        // L'identità attiva non è nel registro: installazione pulita, oppure registro
        // riparato dopo un danno. Si eredita il DB storico solo quando è sicuro.
        val owner = legacyDbOwner()
        return when {
            owner == active -> LEGACY_DB_NAME          // suo di diritto
            owner != null -> dbNameFor(active)         // è di un'altra identità
            list().isEmpty() -> LEGACY_DB_NAME         // nessun altro account: è suo
            else -> dbNameFor(active)                  // registro incoerente: prudenza
        }
    }

    fun registerActive() {
        val pub = keyManager.getPublicKeyHex() ?: return
        val method = keyManager.getLoginMethod()
        // dbName: mantieni quello già assegnato (re-login); altrimenti il primo
        // account eredita "flectos.db", i successivi un file per-pubkey.
        val existing = get(pub)
        // Chi può ereditare il DB storico. Prima si guardava solo se un altro account
        // lo rivendicasse NEL REGISTRO: con il registro illeggibile quel controllo
        // diceva "libero" e il nuovo account si prendeva il database del primo. Ora
        // la proprietà è registrata a parte, in chiaro, e vale più del registro.
        val owner = legacyDbOwner()
        val dbName = existing?.dbName ?: when {
            owner == pub -> LEGACY_DB_NAME
            owner != null -> dbNameFor(pub)
            // Nessun proprietario registrato: lo eredita solo se è davvero il primo,
            // cioè se nessun altro account valido esiste già.
            list().none { it.pubkeyHex != pub } -> LEGACY_DB_NAME
            else -> dbNameFor(pub)
        }
        // Fissa la proprietà del DB storico alla prima assegnazione: da qui in avanti
        // nessun'altra identità potrà ereditarlo, qualunque cosa succeda al registro.
        if (dbName == LEGACY_DB_NAME && owner == null) {
            prefs.edit().putString(KEY_LEGACY_DB_OWNER, pub).commit()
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

    /**
     * Libera la proprieta' del DB storico (`flectos.db`) dopo che il file e' stato
     * fisicamente cancellato al logout del suo proprietario (A-SEC-2).
     */
    fun clearLegacyOwnerIf(pubkeyHex: String) {
        if (legacyDbOwner() == pubkeyHex) {
            prefs.edit().remove(KEY_LEGACY_DB_OWNER).commit()
        }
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
        /**
         * Pubkey proprietaria di [LEGACY_DB_NAME]. Volutamente una preferenza SEMPLICE
         * e non un campo del JSON del registro: quel JSON è già stato illeggibile una
         * volta (nomi dei campi offuscati da R8), e proprio in quell'occasione un
         * secondo account si è visto assegnare il database del primo. Una stringa
         * piatta non ha nomi di campo da offuscare, quindi non può subire lo stesso
         * guasto.
         */
        private const val KEY_LEGACY_DB_OWNER = "legacy_db_owner"
        /** DB storico single-account: ereditato dal primo account (no migrazione). */
        const val LEGACY_DB_NAME = "flectos.db"
        private val HEX64 = Regex("^[0-9a-f]{64}$", RegexOption.IGNORE_CASE)
    }
}

/** Nome del file DB di un'identità che non può ereditare quello storico. */
fun nomeDbPerPubkey(pubkeyHex: String): String = "flectos-${pubkeyHex.take(16)}.db"

/**
 * Nomi dei file DB da cancellare in una "cancellazione per recupero" (FL-40, audit
 * 2026-09-21).
 *
 * Pura e testabile perché la decisione sbagliata era proprio questa: si cancellava
 * il solo `LEGACY_DB_NAME`, cioè il file del PRIMO account. Gli account successivi
 * hanno un file per-pubkey (`Account.dbName`), quindi su un device multi-account
 * quella cancellazione non toccava il database che l'utente stava usando: la
 * schermata prometteva "cancella tutti i dati locali" e ne lasciava la maggior
 * parte.
 *
 * Si cancellano TUTTI i database del registro e non solo quello attivo: è una
 * schermata di recupero, non un logout. `deleteDatabase` su un file inesistente
 * non è un errore.
 */
fun nomiDbDaCancellare(
    accounts: List<AccountsRepository.Account>,
    activePubkey: String?,
): Set<String> {
    val nomi = accounts.map { it.dbName }.toMutableSet()
    nomi += AccountsRepository.LEGACY_DB_NAME
    // Registro illeggibile o voce mancante: l'identità attiva non ha un `dbName`
    // nel registro, quindi il suo file va calcolato come farebbe `registerActive`.
    if (activePubkey != null && accounts.none { it.pubkeyHex == activePubkey }) {
        nomi += nomeDbPerPubkey(activePubkey)
    }
    return nomi
}
