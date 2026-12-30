package com.flectos.domain.crypto

import android.content.Context
import android.util.Log
import com.flectos.data.local.SecurePreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import org.bouncycastle.crypto.generators.ECKeyPairGenerator
import org.bouncycastle.crypto.params.ECKeyGenerationParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import java.math.BigInteger
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

data class KeyPair(val publicKeyHex: String, val privateKeyHex: String?)

enum class LoginMethod { GENERATED, NSEC, AMBER, NIP46 }

@Singleton
class KeyManager @Inject constructor(
    @ApplicationContext private val context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
) {
    /**
     * Storage cifrato delle credenziali, basato su AndroidKeyStore + SharedPreferences
     * normale (vedi [SecurePreferences]). Sostituisce `EncryptedSharedPreferences`
     * (Tink/security-crypto, deprecata) che causava crash loop all'avvio per corruzione
     * del keyset. Alla prima costruzione azzera lo stato se non è decifrabile
     * (chiave Keystore persa).
     *
     * Il vecchio store "flectos_keys" (EncryptedSharedPreferences) non viene piu'
     * migrato: la conversione era rimasta l'unico uso di
     * `androidx.security:security-crypto`, che e' deprecata. Un installato
     * precedente al 2026-06-22 riparte dal login.
     */
    private val prefs = SecurePreferences(context, PREFS_NAME, keystoreCrypto).also { store ->
        resetIfUndecryptable(store)
    }

    /**
     * Se è presente una pubkey salvata ma non è decifrabile (chiave Keystore persa o
     * rotata), i dati sono inutilizzabili: azzera lo store così [hasKeys] diventa false
     * e l'app mostra il login, invece di proseguire con uno stato corrotto.
     */
    private fun resetIfUndecryptable(target: SecurePreferences) {
        if (!target.contains(KEY_PUBLIC)) return
        when (target.readStringResult(KEY_PUBLIC)) {
            is SecurePreferences.ReadResult.PermanentFailure -> {
                Log.e(TAG, "Credenziali non decifrabili permanentemente (chiave Keystore persa), reset e re-login")
                target.edit().clear().commit()
            }
            is SecurePreferences.ReadResult.TransientFailure -> {
                Log.w(TAG, "AndroidKeyStore temporaneamente non disponibile: credenziali preservate")
            }
            SecurePreferences.ReadResult.Missing, is SecurePreferences.ReadResult.Ok -> Unit
        }
    }

    companion object {
        private const val TAG                      = "KeyManager"
        private const val PREFS_NAME               = "flectos_keys_v2"
        private const val KEY_PRIVATE              = "private_key_hex"
        private const val KEY_PUBLIC               = "public_key_hex"
        private const val KEY_METHOD               = "login_method"
        private const val KEY_SIGNER_PACKAGE       = "signer_package"
        private const val KEY_DB_PASSPHRASE        = "db_passphrase_hex"
        // NIP-46 session (chiave effimera del canale, NON la nsec utente)
        private const val KEY_NIP46_CLIENT_SECRET  = "nip46_client_secret"
        private const val KEY_NIP46_BUNKER_PUBKEY  = "nip46_bunker_pubkey"
        private const val KEY_NIP46_RELAY_URL      = "nip46_relay_url"
        private const val KEY_NIP46_BUNKER_SECRET  = "nip46_bunker_secret"
        private val HEX_64_REGEX                   = Regex("^[0-9a-fA-F]{64}$")
        /** Allowlist di signer NIP-55 considerati fidati: la stessa di AmberSignerUtil. */
        private val TRUSTED_SIGNER_PACKAGES: Set<String> get() = AmberSignerUtil.TRUSTED_PACKAGES.toSet()
    }

    /**
     * True se la passphrase del DB è già stata generata (cioè SQLCipher è già stato
     * inizializzato almeno una volta). Usato dalla migrazione DatabaseModule per
     * sapere se siamo al primo avvio della build con SQLCipher (e quindi va cancellato
     * l'eventuale DB plaintext lasciato dalla versione precedente).
     */
    fun hasDbPassphrase(): Boolean = prefs.contains(KEY_DB_PASSPHRASE)

    /**
     * SECURITY: passphrase del DB SQLCipher.
     * - 32 byte di entropia da SecureRandom, codificati in hex (64 char ASCII)
     *   per garantire un input PBKDF2 ben definito (no problemi UTF-8 con
     *   binary bytes random).
     * - Persistita in [SecurePreferences] (Android Keystore-backed,
     *   AES-256 GCM, hardware-backed dove disponibile).
     * - Cancellata su clear() (logout) insieme alle chiavi.
     * - Generata UNA volta sola: dopo, lo stesso DB si apre con la stessa key.
     * NON deriva dalla privkey utente: così possiamo logout/re-login senza
     * dover re-cifrare l'intero DB (e logout cancella comunque il DB).
     */
    /**
     * Legge la passphrase del DB SENZA crearla. `null` = non c'è.
     *
     * Esiste perché [getOrCreateDbPassphrase] non sa distinguere "primo avvio,
     * genera pure" da "la passphrase è sparita, e sotto c'è un database cifrato
     * con quella vecchia". Nel secondo caso coniarne una nuova non recupera
     * niente: fa fallire l'apertura SQLCipher, che a valle veniva scambiata per
     * corruzione e risolta cancellando il database. Chi apre un DB esistente
     * deve usare questa, e fermarsi se torna null.
     */
    fun getDbPassphrase(): ByteArray? =
        prefs.getString(KEY_DB_PASSPHRASE, null)?.toByteArray(Charsets.UTF_8)

    fun getOrCreateDbPassphrase(): ByteArray {
        when (val existing = prefs.readStringResult(KEY_DB_PASSPHRASE)) {
            is SecurePreferences.ReadResult.Ok -> return existing.value.toByteArray(Charsets.UTF_8)
            is SecurePreferences.ReadResult.TransientFailure -> {
                throw IllegalStateException("Keystore temporarily unavailable: passphrase preserved", existing.cause)
            }
            SecurePreferences.ReadResult.Missing, is SecurePreferences.ReadResult.PermanentFailure -> Unit
        }
        val random = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val hex = try {
            random.toHex()
        } finally {
            random.fill(0)
        }
        val persisted = prefs.edit()
            .putString(KEY_DB_PASSPHRASE, hex)
            .commit()
        if (!persisted) error("Impossibile persistere la passphrase del DB")
        return hex.toByteArray(Charsets.UTF_8)
    }

    fun hasKeys(): Boolean = prefs.contains(KEY_PUBLIC)

    fun getPublicKeyHex(): String? = prefs.getString(KEY_PUBLIC, null)

    fun getPrivateKeyHex(): String? = prefs.getString(KEY_PRIVATE, null)

    // DB-key del Drive per login con signer esterno (Amber/NIP-46): l'hex (32 byte)
    // recuperato dall'escrow, persistito hardware-backed per non ri-prompt il signer
    // a ogni apertura. Per nsec la DB-key si deriva e NON si persiste qui.
    fun getDriveDbKeyHex(pubkeyHex: String): String? = prefs.getString("drive_dbkey_$pubkeyHex", null)

    @android.annotation.SuppressLint("ApplySharedPref")
    fun setDriveDbKeyHex(pubkeyHex: String, hex: String) {
        prefs.edit().putString("drive_dbkey_$pubkeyHex", hex).commit()
    }

    fun getLoginMethod(): LoginMethod = when (prefs.getString(KEY_METHOD, null)) {
        "AMBER" -> LoginMethod.AMBER
        "NSEC"  -> LoginMethod.NSEC
        "NIP46" -> LoginMethod.NIP46
        else    -> LoginMethod.GENERATED
    }

    fun isAmberLogin(): Boolean = getLoginMethod() == LoginMethod.AMBER

    fun isNip46Login(): Boolean = getLoginMethod() == LoginMethod.NIP46

    /** True per login con signer esterno (chiave privata MAI in Flectos). */
    fun isExternalSignerLogin(): Boolean = isAmberLogin() || isNip46Login()

    /**
     * Restituisce il packageName del signer salvato durante il login Amber.
     * SECURITY: anche al read time filtriamo contro l'allowlist nel caso un valore
     * inatteso si trovi in prefs (regressioni, downgrade, restore da backup vecchio).
     */
    fun getSignerPackage(): String {
        val stored = prefs.getString(KEY_SIGNER_PACKAGE, null)
        return stored?.takeIf { it in TRUSTED_SIGNER_PACKAGES }
            ?: AmberSignerUtil.PACKAGE_NAME
    }

    fun saveNip46Login(
        pubkeyHex: String,
        clientSecretHex: String,
        bunkerPubkeyHex: String,
        relayUrl: String,
        bunkerSecret: String = ""
    ): KeyPair {
        require(pubkeyHex.matches(HEX_64_REGEX)) { "pubkey non valida" }
        require(clientSecretHex.matches(HEX_64_REGEX)) { "client secret non valido" }
        require(bunkerPubkeyHex.matches(HEX_64_REGEX)) { "bunker pubkey non valida" }
        prefs.edit()
            .putString(KEY_PUBLIC, pubkeyHex.lowercase())
            .remove(KEY_PRIVATE)
            .putString(KEY_METHOD, "NIP46")
            .putString(KEY_NIP46_CLIENT_SECRET, clientSecretHex.lowercase())
            .putString(KEY_NIP46_BUNKER_PUBKEY, bunkerPubkeyHex.lowercase())
            .putString(KEY_NIP46_RELAY_URL, relayUrl)
            .putString(KEY_NIP46_BUNKER_SECRET, bunkerSecret)
            .commitOrThrow()
        return KeyPair(publicKeyHex = pubkeyHex.lowercase(), privateKeyHex = null)
    }

    fun getNip46ClientSecret(): String? = prefs.getString(KEY_NIP46_CLIENT_SECRET, null)
    fun getNip46BunkerPubkey(): String? = prefs.getString(KEY_NIP46_BUNKER_PUBKEY, null)
    fun getNip46RelayUrl(): String?     = prefs.getString(KEY_NIP46_RELAY_URL, null)
    fun getNip46BunkerSecret(): String? = prefs.getString(KEY_NIP46_BUNKER_SECRET, null)

    /**
     * Genera una coppia di chiavi solo in memoria senza persisterla (UX-17):
     * la scrittura su disco avviene solo dopo la conferma di backup dell'utente.
     */
    fun generateEphemeral(): KeyPair {
        val privBytes = generatePrivateKey()
        return try {
            val privHex = privBytes.toHex()
            val pubHex = derivePublicKey(privBytes)
            KeyPair(publicKeyHex = pubHex, privateKeyHex = privHex)
        } finally {
            privBytes.fill(0)
        }
    }

    /** Persiste in modo sincrono una coppia di chiavi generata da [generateEphemeral]. */
    fun saveGeneratedKeyPair(kp: KeyPair) {
        val privHex = kp.privateKeyHex ?: error("Missing private key")
        prefs.edit()
            .putString(KEY_PRIVATE, privHex)
            .putString(KEY_PUBLIC, kp.publicKeyHex)
            .putString(KEY_METHOD, "GENERATED")
            .commitOrThrow()
    }

    fun generateAndSave(): KeyPair {
        val kp = generateEphemeral()
        saveGeneratedKeyPair(kp)
        return kp
    }

    fun importPrivateKey(input: String): KeyPair {
        // SECURITY: validazione rigorosa.
        //  - `isLetterOrDigit()` accettava a..z (non solo hex) → silently passavano
        //    chiavi invalide che producevano firme non verificabili.
        //  - Manca anche il check 1 ≤ k < n richiesto da BIP-340: una chiave fuori
        //    range produce signature non valide o (peggio) corner-case di sicurezza.
        val privHex = when {
            input.startsWith("nsec1") -> Bech32.decode(input).lowercase()
            input.matches(HEX_64_REGEX) -> input.lowercase()
            else -> throw IllegalArgumentException("Formato chiave non riconosciuto")
        }
        require(privHex.matches(HEX_64_REGEX)) { "Chiave privata non valida (32 byte hex)" }
        val privInt = BigInteger(privHex, 16)
        require(privInt > BigInteger.ZERO && privInt < NostrCurveParams.DOMAIN.n) {
            "Chiave fuori dal range secp256k1 (deve essere in [1, n-1])"
        }
        val privBytes = privHex.hexToBytes()
        val pubHex = try {
            derivePublicKey(privBytes)
        } finally {
            privBytes.fill(0)
        }
        prefs.edit()
            .putString(KEY_PRIVATE, privHex)
            .putString(KEY_PUBLIC, pubHex)
            .putString(KEY_METHOD, "NSEC")
            .commitOrThrow()
        return KeyPair(publicKeyHex = pubHex, privateKeyHex = privHex)
    }

    /**
     * SECURITY: il signerPackage ricevuto da Amber NON è da fidarsi così com'è.
     *  - Un'app malevola installata accanto a (o al posto di) Amber può
     *    rispondere al get_public_key dichiarando un altro package nell'extra
     *    "package" e dirottare tutte le future operazioni (firma + cifratura)
     *    sul proprio ContentProvider/Intent → vede plaintext rumor.
     * Filtriamo contro una allowlist statica dei signer fidati. Per ulteriore
     * difesa in profondità, verifichiamo che il package effettivamente
     * installato sia presente (se l'allowlist contiene un'entry rimossa
     * dal dispositivo, l'attaccante non può sostituirsi).
     */
    fun saveAmberLogin(pubkeyHex: String, signerPackage: String = AmberSignerUtil.PACKAGE_NAME): KeyPair {
        require(pubkeyHex.matches(HEX_64_REGEX)) { "pubkey non valida" }
        val trustedPackage = if (signerPackage in TRUSTED_SIGNER_PACKAGES) signerPackage else {
            throw SecurityException(
                "Signer NIP-55 non riconosciuto: '$signerPackage' (atteso uno di $TRUSTED_SIGNER_PACKAGES). " +
                "Possibile tentativo di impersonazione di Amber."
            )
        }
        // Verifica che il package sia installato E firmato col certificato
        // ufficiale pinnato di Amber (audit 2026-12-05, A-SEC-5).
        if (!AmberSignerUtil.isTrustedSignerInstalled(context, trustedPackage)) {
            throw SecurityException("Untrusted or missing Amber signer package: $trustedPackage")
        }
        prefs.edit()
            .putString(KEY_PUBLIC, pubkeyHex)
            .remove(KEY_PRIVATE)
            .putString(KEY_METHOD, "AMBER")
            .putString(KEY_SIGNER_PACKAGE, trustedPackage)
            .commitOrThrow()
        return KeyPair(publicKeyHex = pubkeyHex, privateKeyHex = null)
    }

    /**
     * Rimuove la passphrase del DB dallo store cifrato.
     * Chiamato quando si abilita il blocco biometrico: la passphrase viene
     * conservata SOLO nella forma cifrata biometricamente in BiometricRepository,
     * così non è accessibile senza verifica biometrica hardware.
     */
    fun removeDbPassphrase() {
        prefs.edit().remove(KEY_DB_PASSPHRASE).commit()
    }

    /**
     * Ripristina la passphrase del DB nello store cifrato.
     * Chiamato quando si disabilita il blocco biometrico: la passphrase torna
     * accessibile normalmente (protetta solo dall'AndroidKeyStore key standard).
     *
     * [passphrase] deve essere i byte UTF-8 della stringa hex a 64 caratteri,
     * esattamente come restituito da [getOrCreateDbPassphrase].
     */
    @android.annotation.SuppressLint("ApplySharedPref")
    fun restoreDbPassphrase(passphrase: ByteArray) {
        val hex = String(passphrase, Charsets.UTF_8)
        if (!prefs.edit().putString(KEY_DB_PASSPHRASE, hex).commit()) {
            throw java.io.IOException("Failed to persist restored DB passphrase")
        }
    }

    /**
     * Rende ATTIVA un'identità già conosciuta (switch multi-account): riscrive lo
     * slot attivo con le credenziali fornite dallo snapshot di AccountsRepository.
     * Dopo questa chiamata l'app va riavviata perché il DB (e i repo @Singleton che
     * cachano i DAO) puntino all'identità giusta.
     */
    fun activateAccount(
        pubkeyHex: String,
        method: LoginMethod,
        privateKeyHex: String?,
        signerPackage: String?,
        nip46ClientSecret: String?,
        nip46BunkerPubkey: String?,
        nip46RelayUrl: String?,
        nip46BunkerSecret: String?,
    ) {
        val e = prefs.edit()
            .putString(KEY_PUBLIC, pubkeyHex.lowercase())
            .putString(KEY_METHOD, method.name)
        if (privateKeyHex != null) e.putString(KEY_PRIVATE, privateKeyHex) else e.remove(KEY_PRIVATE)
        if (signerPackage != null) e.putString(KEY_SIGNER_PACKAGE, signerPackage) else e.remove(KEY_SIGNER_PACKAGE)
        if (nip46ClientSecret != null) e.putString(KEY_NIP46_CLIENT_SECRET, nip46ClientSecret) else e.remove(KEY_NIP46_CLIENT_SECRET)
        if (nip46BunkerPubkey != null) e.putString(KEY_NIP46_BUNKER_PUBKEY, nip46BunkerPubkey) else e.remove(KEY_NIP46_BUNKER_PUBKEY)
        if (nip46RelayUrl != null) e.putString(KEY_NIP46_RELAY_URL, nip46RelayUrl) else e.remove(KEY_NIP46_RELAY_URL)
        if (nip46BunkerSecret != null) e.putString(KEY_NIP46_BUNKER_SECRET, nip46BunkerSecret) else e.remove(KEY_NIP46_BUNKER_SECRET)
        e.commitOrThrow()
    }

    fun clear() {
        // commit() è sincrono: garantisce che le chiavi vengano cancellate
        // prima che il processo possa essere terminato post-logout.
        prefs.edit().clear().commit()
    }

    /**
     * Cancella SOLO le credenziali dell'identita' attiva, preservando la passphrase
     * condivisa del DB SQLCipher (`KEY_DB_PASSPHRASE`). Usato al logout di un account
     * quando sul dispositivo restano altri account nel registro multi-account (A-SEC-2):
     * senza questo, cancellare la passphrase rendeva illeggibili i DB degli altri account.
     */
    fun clearIdentityOnly(pubkeyHex: String? = getPublicKeyHex()) {
        val editor = prefs.edit()
            .remove(KEY_PRIVATE)
            .remove(KEY_PUBLIC)
            .remove(KEY_METHOD)
            .remove(KEY_SIGNER_PACKAGE)
            .remove(KEY_NIP46_CLIENT_SECRET)
            .remove(KEY_NIP46_BUNKER_PUBKEY)
            .remove(KEY_NIP46_RELAY_URL)
            .remove(KEY_NIP46_BUNKER_SECRET)
        if (!pubkeyHex.isNullOrBlank()) {
            editor.remove("drive_dbkey_${pubkeyHex.lowercase()}")
            editor.remove("drive_dbkey_$pubkeyHex")
        }
        editor.commit()
    }

    private fun generatePrivateKey(): ByteArray {
        val domain = NostrCurveParams.DOMAIN
        val gen    = ECKeyPairGenerator()
        gen.init(ECKeyGenerationParameters(domain, SecureRandom()))
        val raw = (gen.generateKeyPair().private as ECPrivateKeyParameters)
            .d.toByteArray()
        return when {
            raw.size == 33 && raw[0] == 0.toByte() -> raw.copyOfRange(1, 33)
            raw.size < 32 -> ByteArray(32 - raw.size) + raw
            else -> raw.copyOf(32)
        }
    }

    internal fun derivePublicKey(privBytes: ByteArray): String {
        val domain = NostrCurveParams.DOMAIN
        val pubParams = ECPublicKeyParameters(
            domain.g.multiply(BigInteger(1, privBytes)),
            domain
        )
        return pubParams.q.getEncoded(true).drop(1).toByteArray().toHex()
    }

    internal fun derivePublicKey(privHex: String): String {
        val clean = privHex.trim()
        require(clean.matches(HEX_64_REGEX)) { "Invalid hex64 private key" }
        val privBytes = clean.hexToBytes()
        return try {
            derivePublicKey(privBytes)
        } finally {
            privBytes.fill(0)
        }
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun String.hexToBytes() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /**
     * Scrittura SINCRONA delle credenziali di login.
     *
     * `apply()` è asincrono: se il processo viene ucciso prima del flush su disco,
     * il file di [SecurePreferences] resta scritto a metà e i blob non sono più
     * decifrabili → credenziali perse o stato incoerente all'avvio.
     * `commit()` garantisce che le chiavi siano su disco prima di proseguire, e
     * fallisce in modo esplicito invece di lasciare uno stato corrotto silenzioso.
     */
    private fun SecurePreferences.Editor.commitOrThrow() {
        if (!commit()) error("Impossibile persistere le credenziali sullo store cifrato")
    }
}
