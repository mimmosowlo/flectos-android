package com.flectos.data.repository

import android.content.Context
import android.util.Base64
import com.flectos.R
import com.flectos.data.remote.CodiciApi
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.model.NostrEvent
import com.flectos.domain.crypto.Nip17
import com.flectos.util.leggiCorpoConTetto
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Errore dei due endpoint GDPR: porta il motivo gia' tradotto e lo stato HTTP. */
class AccountDataException(message: String, val code: Int? = null) : Exception(message)

/**
 * I dati che l'OPERATORE conserva sulla tua pubkey: export (art. 15 e 20) e
 * cancellazione (art. 17).
 *
 * Da non confondere col backup, che e' un'altra cosa e vive altrove: quello
 * esporta i dati LOCALI (messaggi, gruppi, Drive) ed e' cifrato con la tua
 * chiave. Qui ci sono i dati che stanno sui nostri server e che non puoi vedere
 * da nessun'altra parte — registro dei nomi NIP-05, abbonamenti con i
 * riferimenti di pagamento, dispositivi registrati per le notifiche.
 *
 * PERCHE' ESISTE. L'informativa privacy promette che export e cancellazione si
 * fanno «dalla schermata impostazioni». Era vero sul web e non sull'app: la
 * stessa promessa, mantenuta su un client solo, e' una promessa non mantenuta.
 *
 * PERCHE' IL CORPO RESTA TESTO. L'export e' un documento da consegnare
 * all'utente, non dati da usare: mapparlo su classi Kotlin significherebbe
 * dichiarare una forma che il server puo' cambiare, e alla prima colonna nuova
 * l'app la butterebbe via in silenzio. Qui il JSON si tocca SOLO per tradurre
 * le `note` (che arrivano come codici) e si riscrive: cio' che non conosciamo
 * passa intatto.
 *
 * PERCHE' NESSUN PARAMETRO `pubkey`. E' la FIRMA NIP-98 a dire di chi sono i
 * dati, quindi non esiste il caso «ho chiesto i dati di un altro»: il server
 * risponde sempre e solo sulla chiave che ha firmato. Il body vuoto c'e'
 * comunque perche' la firma lo lega al proprio hash.
 */
@Singleton
class AccountDataRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val gson: Gson,
) {

    /**
     * Il JSON dell'export, pronto da salvare.
     *
     * Le `note` arrivano come codici (`ACCOUNT_EXPORT_NOTE_BLOBS`, ...) e qui
     * diventano prose nella lingua dell'app: senza questo passaggio l'utente
     * aprirebbe il proprio export e troverebbe un identificatore al posto della
     * spiegazione, in un documento scritto per una persona.
     */
    suspend fun esporta(): String = withContext(Dispatchers.IO) {
        val corpo = postFirmato("/api/account/export", "{}")
        conNoteTradotte(corpo)
    }

    /** Il riepilogo di cio' che e' stato cancellato, piu' la copia finale da salvare. */
    data class Eliminazione(
        /** Quante righe sono state rimosse, per categoria. Le chiavi le decide il server. */
        val cancellato: Map<String, Int>,
        /** L'export finale, gia' con le note tradotte: dopo non c'e' piu' modo di saperlo. */
        val copiaFinale: String,
    )

    /**
     * Cancella tutto cio' che l'operatore conserva. Irreversibile.
     *
     * La conferma NON e' una spunta nella UI: e' una stringa che viaggia nel
     * body e che il server confronta. Cosi' una richiesta costruita per sbaglio
     * — un retry, un client di terzi, una chiamata copiata da un esempio — non
     * puo' cancellare un account senza averla scritta apposta.
     */
    suspend fun elimina(): Eliminazione = withContext(Dispatchers.IO) {
        val body = gson.toJson(mapOf("conferma" to CONFERMA))
        val corpo = postFirmato("/api/account/delete", body)
        val radice = JsonParser.parseString(corpo).asJsonObject

        val cancellato = LinkedHashMap<String, Int>()
        radice.getAsJsonObject("cancellato")?.entrySet()?.forEach { (k, v) ->
            runCatching { cancellato[k] = v.asInt }
        }
        val copia = radice.getAsJsonObject("copia_finale")
        // `note` sta sia nella risposta sia dentro la copia finale, e sono due
        // elenchi diversi: il primo dice cosa e' stato cancellato, il secondo
        // cosa non c'era nell'export. Si traducono entrambi.
        traduciNoteIn(radice)
        if (copia != null) traduciNoteIn(copia)
        Eliminazione(
            cancellato = cancellato,
            copiaFinale = gson.toJson(copia ?: radice),
        )
    }

    // --- Interni --------------------------------------------------------------

    /**
     * POST firmato NIP-98, con il corpo dell'errore gia' tradotto.
     *
     * Restituisce il TESTO e non un oggetto: vedi il commento in testa alla
     * classe sul perche' la forma dell'export non si dichiara.
     */
    private suspend fun postFirmato(percorso: String, body: String): String {
        keyManager.getPublicKeyHex()
            ?: throw AccountDataException(context.getString(R.string.nip05_error_no_identity))
        val url = BASE + percorso
        val payloadHash = sha256Hex(body.toByteArray(Charsets.UTF_8))
        val authEvent = nip17.createNip98AuthEventAny(url, "POST", payloadHash)
        val req = Request.Builder()
            .url(url)
            .header("Authorization", authHeader(authEvent))
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        okHttpClient.newCall(req).execute().use { res ->
            val raw = leggiCorpoConTetto(res.body, 8L * 1024L * 1024L, "Account export").toString(Charsets.UTF_8)
            if (!res.isSuccessful) {
                throw AccountDataException(
                    CodiciApi.messaggio(context, raw)
                        ?: context.getString(R.string.nip05_error_http, res.code),
                    res.code,
                )
            }
            if (raw.isEmpty()) {
                throw AccountDataException(
                    context.getString(R.string.nip05_error_empty_response, res.code),
                    res.code,
                )
            }
            return raw
        }
    }

    /** Riscrive il JSON con le `note` tradotte, lasciando intatto tutto il resto. */
    private fun conNoteTradotte(corpo: String): String {
        val radice = runCatching { JsonParser.parseString(corpo).asJsonObject }.getOrNull()
            ?: return corpo
        traduciNoteIn(radice)
        return gson.toJson(radice)
    }

    /**
     * Sostituisce in loco i codici dell'array `note` con le loro frasi.
     *
     * Un elemento che non e' un codice noto resta com'e': non sparisce, e chi
     * legge l'export ha comunque qualcosa da cercare. E' la stessa scelta del
     * client web (`traduciNote` in `src/lib/api/errori.ts`).
     */
    private fun traduciNoteIn(oggetto: JsonObject) {
        val note = oggetto.getAsJsonArray("note") ?: return
        for (i in 0 until note.size()) {
            val codice = runCatching { note[i].asString }.getOrNull() ?: continue
            val res = CodiciApi.risorsa(codice) ?: continue
            note.set(i, com.google.gson.JsonPrimitive(context.getString(res)))
        }
    }

    private fun authHeader(authEvent: NostrEvent): String {
        val json = gson.toJson(authEvent)
        val b64 = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "Nostr $b64"
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val BASE = "https://flectos.com"
        private val JSON_MEDIA = "application/json".toMediaType()

        /**
         * Deve combaciare ALLA LETTERA con `CONFERMA` in
         * `functions/api/account/delete.ts`.
         *
         * Non si traduce, e non e' una dimenticanza: e' un valore di protocollo
         * che il server confronta con `===`. Tradurlo renderebbe la
         * cancellazione impossibile dall'app italiana e possibile da quella
         * inglese — il tipo di guasto che si scopre da un utente arrabbiato.
         * L'utente non la digita: la scrive il client dopo una conferma
         * esplicita a schermo.
         */
        const val CONFERMA = "ELIMINA IL MIO ACCOUNT"
    }
}
