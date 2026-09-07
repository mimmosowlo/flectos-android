package com.flectos.domain.crypto

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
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
     * Signer NIP-55 fidati, nell'ordine in cui provarli. Deve restare allineata
     * a KeyManager.TRUSTED_SIGNER_PACKAGES: è quella a decidere se un login
     * viene accettato, questa a decidere a chi parliamo.
     */
    private val TRUSTED_PACKAGES = listOf(
        "com.greenart7c3.nostrsigner",
        "com.greenart7c3.nostrsigner.debug",
    )

    fun isAmberInstalled(context: Context): Boolean {
        val intent = Intent().apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse("nostrsigner:")
        }
        return context.packageManager.queryIntentActivities(intent, 0).isNotEmpty()
    }

    /**
     * Costruisce l'Intent per richiedere la pubkey.
     * Spec NIP-55: URI vuoto "nostrsigner:", type e permissions come extras.
     * I permessi richiesti consentono all'utente di concedere "remember my choice"
     * una volta, abilitando il path background (ContentResolver) per la messaggistica.
     */
    fun buildGetPublicKeyIntent(): Intent {
        val permissions = JSONArray().apply {
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 1059) })
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 13) })     // Seal NIP-17
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 22242) })  // NIP-42 AUTH
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 10050) })  // DM relay list
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 10000) })  // mute list NIP-51
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 30000) })  // rubrica NIP-51
            // NIP-98 (kind:27235): autorizza le chiamate /api/entitlement/* (stato del
            // piano inbox e Blossom). Senza il permesso qui, Amber apre una modale la
            // prima volta che si aprono le Impostazioni. Vale per i login NUOVI: chi è
            // già loggato concede al primo prompt e poi Amber ricorda.
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 27235) })
            // Chiamate NIP-AC (25050-25055). Senza questi permessi ogni singolo
            // segnale — offer, answer, OGNI candidate ICE, hangup — cade sul
            // percorso foreground: Amber apre una modale per ciascuno, e le
            // richieste concorrenti si rifiutano a vicenda. In pratica, con
            // Amber le chiamate non funzionano affatto.
            //
            // Sono sei kind espliciti e non un `sign_event` senza `kind`, che
            // vorrebbe dire chiedere il permesso di firmare QUALUNQUE cosa:
            // l'elenco puntuale e' verificabile dall'utente nella modale di
            // Amber, la delega in bianco no.
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 25050) })  // offer
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 25051) })  // answer
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 25052) })  // ICE candidate
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 25053) })  // hangup
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 25054) })  // reject
            put(JSONObject().apply { put("type", "sign_event"); put("kind", 25055) })  // renegotiate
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
     * Intent per sign_event (foreground fallback).
     * NIP-55 (Android) richiede l'evento JSON RAW nell'URI, NON URL-encoded.
     * Amber 3.x auto-rileva e decodifica `%XX` patterns, ma altri firmatari
     * NIP-55 non lo fanno; raw è la forma canonica della spec.
     */
    fun buildSignEventIntent(eventJson: String, pubkey: String, signerPackage: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("nostrsigner:$eventJson")).apply {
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
