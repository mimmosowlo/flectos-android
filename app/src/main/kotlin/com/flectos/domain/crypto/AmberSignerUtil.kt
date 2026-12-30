package com.flectos.domain.crypto

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/**
 * Utility per comunicare con Amber (external signer NIP-55) via Intent.
 *
 * Spec NIP-55 per Android:
 * - get_public_key: URI "nostrsigner:" + type/permissions come Intent extras
 * - sign_event:    URI "nostrsigner:$eventJson" + type/current_user come extras
 * - nip44_encrypt/decrypt: URI "nostrsigner:$payload" + type/pubkey/current_user come extras
 *
 * NOTA AMBER-SPECIFICA: per get_public_key Amber restituisce la pubkey nel campo
 * "signature" come npub1..., non in "result" come hex. extractPublicKey gestisce
 * entrambi i formati con fallback.
 *
 * Le operazioni di messaggistica passano PRIMA da AmberCryptoProvider (ContentResolver,
 * background); SOLO in fallback (permesso non memorizzato) usano gli Intent di questo
 * util, lanciati da MainActivity.
 */
object AmberSignerUtil {

    const val PACKAGE_NAME = "com.greenart7c3.nostrsigner"

    /**
     * Signer NIP-55 fidati, nell'ordine in cui provarli. UNA sola lista, usata
     * anche da KeyManager per decidere se un login viene accettato: prima erano
     * due copie da tenere allineate a mano.
     *
     * La build `.debug` di Amber solo nelle NOSTRE build di debug (audit
     * 2026-12-05, A-SEC-5): in release un'app qualsiasi installata a mano col
     * nome `com.greenart7c3.nostrsigner.debug` veniva trattata come Amber e
     * riceveva in chiaro tutto ciò che le chiediamo di firmare e cifrare.
     */
    val TRUSTED_PACKAGES: List<String> = buildList {
        add("com.greenart7c3.nostrsigner")
        if (com.flectos.BuildConfig.DEBUG) add("com.greenart7c3.nostrsigner.debug")
    }

    /**
     * Impronta SHA-256 (lowercase, senza ':') del certificato di firma ufficiale
     * di Amber (`com.greenart7c3.nostrsigner`, GitHub / F-Droid reproducible / Zapstore).
     * Audit 2026-12-05, A-SEC-5: impedisce a un APK sideloaded con lo stesso package
     * name di spacciarsi per Amber e ricevere in chiaro eventi e plaintext NIP-44.
     */
    internal val OFFICIAL_CERT_SHA256_PINS: Set<String> = setOf(
        "e8ab8c69333b68636dd46ce242408c79553a7fd9055d054d61daababada53bbf",
    )

    internal fun normalizeCertDigest(digest: String): String =
        digest.replace(":", "").trim().lowercase()

    /** Decisione pura (per test): almeno un certificato dell'APK coincide col pin. */
    internal fun matchesPinnedCert(
        certDigestsHex: Collection<String>,
        expectedPins: Set<String> = OFFICIAL_CERT_SHA256_PINS,
    ): Boolean {
        if (certDigestsHex.isEmpty()) return false
        val normalizedPins = expectedPins.mapTo(HashSet()) { normalizeCertDigest(it) }
        return certDigestsHex.any { normalizeCertDigest(it) in normalizedPins }
    }

    /** Estrae gli SHA-256 hex dei certificati di firma di [packageName], o vuoto se assente. */
    @Suppress("DEPRECATION")
    private fun signingCertDigests(context: Context, packageName: String): List<String> {
        val pm = context.packageManager
        val certs = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val si = info.signingInfo ?: return emptyList()
                (if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory)
                    ?.map { it.toByteArray() }
                    .orEmpty()
            } else {
                val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                info.signatures?.map { it.toByteArray() }.orEmpty()
            }
        }.getOrElse { return emptyList() }

        val md = MessageDigest.getInstance("SHA-256")
        return certs.map { bytes ->
            md.digest(bytes).joinToString("") { "%02x".format(it) }
        }
    }

    /**
     * Verifica che [packageName] sia nell'allowlist, realmente installato e — per la
     * build di release (`com.greenart7c3.nostrsigner`) — firmato col certificato
     * ufficiale di Amber (A-SEC-5). La build `.debug` e' ammessa solo in Flectos DEBUG.
     */
    fun isTrustedSignerInstalled(context: Context, packageName: String): Boolean {
        if (packageName !in TRUSTED_PACKAGES) return false
        val digests = signingCertDigests(context, packageName)
        if (digests.isEmpty()) return false
        if (com.flectos.BuildConfig.DEBUG && packageName == "com.greenart7c3.nostrsigner.debug") {
            return true
        }
        return matchesPinnedCert(digests)
    }

    fun isAmberInstalled(context: Context): Boolean {
        val pm = context.packageManager
        return TRUSTED_PACKAGES.any { pkg ->
            isTrustedSignerInstalled(context, pkg) &&
                pm.queryIntentActivities(
                    Intent(Intent.ACTION_VIEW, Uri.parse("nostrsigner:")).apply { `package` = pkg },
                    0,
                ).isNotEmpty()
        }
    }

    /**
     * Costruisce l'Intent per richiedere la pubkey.
     * Spec NIP-55: URI vuoto "nostrsigner:", type e permissions come extras.
     * I permessi richiesti consentono all'utente di concedere "remember my choice"
     * una volta, abilitando il path background (ContentResolver) per la messaggistica.
     */
    fun buildGetPublicKeyIntent(): Intent {
        // I kind vengono da [SignerPermissions], la stessa lista che dichiara il
        // percorso NIP-46. Erano due elenchi scritti a mano in due file diversi,
        // e infatti erano diversi fra loro: quello di Amber non aveva profilo,
        // gruppi, Blossom ne' i puntatori NIP-78, quello del bunker nemmeno le
        // chiamate. Ogni voce mancante e' una funzione che, per chi firma da
        // fuori, non va — o una modale per ogni singola firma.
        val permissions = JSONArray().apply {
            for (kind in SignerPermissions.KINDS) {
                put(JSONObject().apply { put("type", "sign_event"); put("kind", kind) })
            }
            put(JSONObject().apply { put("type", "nip44_encrypt") })
            put(JSONObject().apply { put("type", "nip44_decrypt") })
        }

        // `package` esplicito, come negli altri tre builder di questo file.
        //
        // Era l'unico intent implicito rimasto: qualunque app che registri lo
        // schema `nostrsigner:` poteva presentarsi come signer e rispondere con
        // una pubkey scelta da lei. Il danno è contenuto — `saveAmberLogin`
        // rifiuta i pacchetti fuori da TRUSTED_SIGNER_PACKAGES e verifica che
        // siano installati — ma il momento in cui l'utente sceglie la propria
        // identità non è il posto in cui lasciare spazio a un'ambiguità.
        //
        // Pinniamo la build di release; se non c'è si ripiega su quella debug,
        // che è l'altro pacchetto nell'allowlist. Non si torna mai all'implicito:
        // senza signer fidato installato l'intent fallisce, ed è giusto così.
        return Intent(Intent.ACTION_VIEW, Uri.parse("nostrsigner:")).apply {
            putExtra("type", "get_public_key")
            putExtra("permissions", permissions.toString())
        }
    }

    /**
     * Come [buildGetPublicKeyIntent] ma vincolato a un signer INSTALLATO e
     * fidato. `null` se non ce n'è nessuno: il chiamante mostra "installa Amber"
     * invece di aprire un selettore di app arbitrarie.
     */
    fun buildGetPublicKeyIntentFor(context: Context): Intent? {
        val pm = context.packageManager
        val pkg = TRUSTED_PACKAGES.firstOrNull { p ->
            isTrustedSignerInstalled(context, p) &&
                pm.queryIntentActivities(
                    Intent(Intent.ACTION_VIEW, Uri.parse("nostrsigner:")).apply { `package` = p },
                    0,
                ).isNotEmpty()
        } ?: return null
        return buildGetPublicKeyIntent().apply { `package` = pkg }
    }

    /**
     * Flag standard NIP-55: SINGLE_TOP+CLEAR_TOP riusano la stessa istanza di
     * SignerActivity quando si firmano più eventi consecutivi, invece di
     * riaprire la modale ogni volta. Amber stesso lo raccomanda nei suoi docs.
     */
    private fun Intent.applyNip55Flags() = apply {
        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    /**
     * Encodes `#` as `%23` so hashtags in event content/tags cannot truncate
     * opaque `nostrsigner:` URIs as fragments, while keeping the rest of the
     * JSON raw as required by NIP-55.
     */
    internal fun encodeSignEventUriPayload(eventJson: String): String =
        eventJson.replace("#", "%23")

    /**
     * Intent per sign_event (foreground fallback).
     * NIP-55 (Android) richiede l'evento JSON RAW nell'URI, NON URL-encoded.
     * Codifichiamo solo `#` in `%23` per evitare troncatura come frammento URI;
     * Amber 3.x decodifica `%23` correttamente.
     */
    fun buildSignEventIntent(eventJson: String, pubkey: String, signerPackage: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("nostrsigner:${encodeSignEventUriPayload(eventJson)}")).apply {
            `package` = signerPackage
            putExtra("type", "sign_event")
            putExtra("current_user", pubkey)
            putExtra("id", UUID.randomUUID().toString())
        }.applyNip55Flags()

    /** Intent per nip44_encrypt (foreground fallback). pubkey = destinatario. */
    fun buildNip44EncryptIntent(
        plaintext: String, recipientPubkey: String, currentUser: String, signerPackage: String
    ): Intent =
        // Uri.encode() previene la troncatura del payload quando il testo contiene '#'
        // (fragment separator valido anche negli URI opachi). '?' non è un problema
        // negli URI opachi (nostrsigner: senza //), ma codificarlo non rompe nulla.
        // Amber 3.x decodifica i pattern %XX automaticamente.
        Intent(Intent.ACTION_VIEW, Uri.parse("nostrsigner:${Uri.encode(plaintext)}")).apply {
            `package` = signerPackage
            putExtra("type", "nip44_encrypt")
            putExtra("pubkey", recipientPubkey)
            putExtra("current_user", currentUser)
            putExtra("id", UUID.randomUUID().toString())
        }.applyNip55Flags()

    /** Intent per nip44_decrypt (foreground fallback). pubkey = mittente. */
    fun buildNip44DecryptIntent(
        ciphertext: String, senderPubkey: String, currentUser: String, signerPackage: String
    ): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("nostrsigner:$ciphertext")).apply {
            `package` = signerPackage
            putExtra("type", "nip44_decrypt")
            putExtra("pubkey", senderPubkey)
            putExtra("current_user", currentUser)
            putExtra("id", UUID.randomUUID().toString())
        }.applyNip55Flags()

    /**
     * Estrae la pubkey dal risultato get_public_key e la restituisce in hex.
     * Amber restituisce la pubkey in "signature" come npub1... (non in "result" come hex).
     */
    fun extractPublicKey(resultData: Intent?): String? {
        val raw = resultData?.getStringExtra("signature")
            ?: resultData?.getStringExtra("result")
            ?: return null

        return if (raw.startsWith("npub1")) {
            runCatching { Bech32.decode(raw) }.getOrNull()
        } else {
            raw
        }
    }

    /** Estrae il packageName del signer dalla risposta get_public_key. */
    fun extractSignerPackage(resultData: Intent?): String? =
        resultData?.getStringExtra("package")

    /**
     * Estrae il risultato di un'operazione foreground.
     * sign_event → "event" (JSON firmato completo).
     * encrypt/decrypt → "result" (testo cifrato/decifrato).
     *
     * Amber popola SEMPRE tutti gli extra ("event", "result", "signature") con
     * varianti del valore. Per le operazioni di encrypt/decrypt il campo "event"
     * può essere una stringa vuota o null: usiamo `takeIf { isNotBlank() }`
     * così la chain Elvis cade correttamente sul prossimo extra.
     */
    fun extractEventOrResult(resultData: Intent?): String? {
        val event = resultData?.getStringExtra("event")?.takeIf { it.isNotBlank() }
        val result = resultData?.getStringExtra("result")?.takeIf { it.isNotBlank() }
        val signature = resultData?.getStringExtra("signature")?.takeIf { it.isNotBlank() }
        return event ?: result ?: signature
    }
}
