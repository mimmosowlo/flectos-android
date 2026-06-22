package com.flectos.domain.crypto

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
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
    @ApplicationContext private val context: Context
) {
    private val prefs: SharedPreferences = openOrRecoverPrefs()

    /**
     * Crea le EncryptedSharedPreferences in modo resiliente.
     *
     * BUGFIX (crash loop all'avvio): `androidx.security:security-crypto` (qui 1.0.0,
     * libreria deprecata) può corrompere il keyset Tink o lasciare il file in stato
     * non decifrabile — tipicamente se il processo viene ucciso durante un `apply()`
     * asincrono, oppure se la master key nell'AndroidKeyStore viene invalidata da un
     * update OS / cambio lock screen. Da quel momento `create()` (o la prima lettura)
     * lancia `AEADBadTagException` / `InvalidProtocolBufferException` / `KeyStoreException`.
     *
     * Senza protezione questa eccezione si propaga da `onCreate` di MainActivity
     * (la prima chiamata è `keyManager.hasKeys()` dentro un `runBlocking`) → l'app
     * crasha a OGNI avvio e l'unico rimedio utente è "Cancella dati". Questo metodo
     * trasforma quel crash irreversibile in un reset automatico: cancella il file
     * corrotto e l'alias del master key, poi rigenera prefs vuote. L'utente perde le
     * chiavi (deve rifare login, come faceva manualmente) ma l'app riparte.
     */
    private fun openOrRecoverPrefs(): SharedPreferences {
        return try {
            createEncryptedPrefs()
        } catch (e: Throwable) {
            Log.e(TAG, "EncryptedSharedPreferences corrotte/illeggibili, reset automatico", e)
            // Cancella il file corrotto e l'alias del master key, poi riprova pulito.
            runCatching { context.deleteSharedPreferences(PREFS_NAME) }
            runCatching { deleteMasterKeyEntry() }
            try {
                createEncryptedPrefs()
            } catch (e2: Throwable) {
                Log.e(TAG, "Reset EncryptedSharedPreferences fallito anche dopo cleanup", e2)
                throw e2
            }
        }
    }

    private fun createEncryptedPrefs(): SharedPreferences {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        return EncryptedSharedPreferences.create(
            PREFS_NAME,
            masterKeyAlias,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    /** Rimuove l'alias del MasterKey dall'AndroidKeyStore, così `getOrCreate` lo rigenera. */
    private fun deleteMasterKeyEntry() {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (ks.containsAlias(MasterKeys.AES256_GCM_SPEC.keystoreAlias)) {
            ks.deleteEntry(MasterKeys.AES256_GCM_SPEC.keystoreAlias)
        }
    }

    companion object {
        private const val TAG                      = "KeyManager"
        private const val PREFS_NAME               = "flectos_keys"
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
        /** Allowlist di signer NIP-55 considerati fidati. */
        private val TRUSTED_SIGNER_PACKAGES = setOf(
            "com.greenart7c3.nostrsigner",
            "com.greenart7c3.nostrsigner.debug"
        )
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
     * - Persistita in EncryptedSharedPreferences (Android Keystore-backed,
     *   AES-256 GCM, hardware-backed dove disponibile).
     * - Cancellata su clear() (logout) insieme alle chiavi.
     * - Generata UNA volta sola: dopo, lo stesso DB si apre con la stessa key.
     * NON deriva dalla privkey utente: così possiamo logout/re-login senza
     * dover re-cifrare l'intero DB (e logout cancella comunque il DB).
     */
    fun getOrCreateDbPassphrase(): ByteArray {
        prefs.getString(KEY_DB_PASSPHRASE, null)?.let {
            return it.toByteArray(Charsets.UTF_8)
        }
        val random = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val hex = random.toHex()
        val persisted = prefs.edit()
            .putString(KEY_DB_PASSPHRASE, hex)
            .commit()
        if (!persisted) error("Impossibile persistere la passphrase del DB")
        return hex.toByteArray(Charsets.UTF_8)
    }

    fun hasKeys(): Boolean = prefs.contains(KEY_PUBLIC)

    fun getPublicKeyHex(): String? = prefs.getString(KEY_PUBLIC, null)

    fun getPrivateKeyHex(): String? = prefs.getString(KEY_PRIVATE, null)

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

    fun generateAndSave(): KeyPair {
        val privBytes = generatePrivateKey()
        val privHex   = privBytes.toHex()
        val pubHex    = derivePublicKey(privBytes)
        prefs.edit()
            .putString(KEY_PRIVATE, privHex)
            .putString(KEY_PUBLIC, pubHex)
            .putString(KEY_METHOD, "GENERATED")
            .commitOrThrow()
        return KeyPair(publicKeyHex = pubHex, privateKeyHex = privHex)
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
        val pubHex    = derivePublicKey(privBytes)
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
        // Verifica che il package sia davvero installato (chiunque potrebbe asserire
        // il package corretto, ma se non c'è installato, il ContentResolver
        // restituirebbe null per sempre).
        try {
            context.packageManager.getPackageInfo(trustedPackage, 0)
        } catch (_: Exception) {
            throw SecurityException("Signer '$trustedPackage' non installato.")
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
     * Rimuove la passphrase del DB da EncryptedSharedPreferences.
     * Chiamato quando si abilita il blocco biometrico: la passphrase viene
     * conservata SOLO nella forma cifrata biometricamente in BiometricRepository,
     * così non è accessibile senza verifica biometrica hardware.
     */
    fun removeDbPassphrase() {
        prefs.edit().remove(KEY_DB_PASSPHRASE).apply()
    }

    /**
     * Ripristina la passphrase del DB in EncryptedSharedPreferences.
     * Chiamato quando si disabilita il blocco biometrico: la passphrase torna
     * accessibile normalmente (protetta solo dall'AndroidKeyStore key standard).
     *
     * [passphrase] deve essere i byte UTF-8 della stringa hex a 64 caratteri,
     * esattamente come restituito da [getOrCreateDbPassphrase].
     */
    fun restoreDbPassphrase(passphrase: ByteArray) {
        val hex = String(passphrase, Charsets.UTF_8)
        prefs.edit().putString(KEY_DB_PASSPHRASE, hex).apply()
    }

    fun clear() {
        // commit() è sincrono: garantisce che le chiavi vengano cancellate
        // prima che il processo possa essere terminato post-logout.
        prefs.edit().clear().commit()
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

    internal fun derivePublicKey(privHex: String): String =
        derivePublicKey(privHex.hexToBytes())

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun String.hexToBytes() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /**
     * Scrittura SINCRONA delle credenziali di login.
     *
     * `apply()` è asincrono: se il processo viene ucciso prima del flush su disco,
     * il file EncryptedSharedPreferences resta scritto a metà e i blob AES-GCM/SIV
     * non sono più decifrabili → crash loop all'avvio (vedi openOrRecoverPrefs).
     * `commit()` garantisce che le chiavi siano su disco prima di proseguire, e
     * fallisce in modo esplicito invece di lasciare uno stato corrotto silenzioso.
     */
    private fun SharedPreferences.Editor.commitOrThrow() {
        if (!commit()) error("Impossibile persistere le credenziali su EncryptedSharedPreferences")
    }
}
