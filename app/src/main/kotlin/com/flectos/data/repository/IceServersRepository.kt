package com.flectos.data.repository

import android.util.Base64
import android.util.Log
import com.flectos.data.local.CallSettingsRepository
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.flectos.util.leggiCorpoConTetto
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import org.webrtc.PeerConnection
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Configurazione ICE (STUN/TURN) per le chiamate NIP-AC.
 * Gemello di `src/lib/calls/iceServers.ts` sul web.
 *
 * Perché il TURN non è un optional di comodo: un ICE candidate contiene indirizzo
 * IP e porta, e NIP-AC non prevede alcuna offuscazione. Senza un TURN utilizzabile
 * non esiste modo di nascondere il proprio indirizzo al peer — e, come si è visto
 * in campo, nemmeno di completare la chiamata quando entrambi i lati stanno
 * dietro un NAT che non collabora.
 *
 * Il TURN vede metadati (chi parla con chi, quanto a lungo, quanti byte) ma mai il
 * contenuto: il media è cifrato DTLS-SRTP fra i due dispositivi e il relay
 * inoltra ciphertext.
 */
@Singleton
class IceServersRepository @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val callSettingsRepository: CallSettingsRepository,
) {

    /** Perché il TURN non è disponibile. Serve alla UI per proporre l'acquisto
     *  invece di mostrare un guasto. */
    enum class Reason { NOT_ENTITLED, NOT_CONFIGURED, UPSTREAM_ERROR, OFFLINE;

        companion object {
            fun fromWire(v: String?): Reason? = when (v) {
                "not_entitled" -> NOT_ENTITLED
                "not_configured" -> NOT_CONFIGURED
                "upstream_error" -> UPSTREAM_ERROR
                "offline" -> OFFLINE
                else -> null
            }
        }
    }

    enum class Source { OVERRIDE, FLECTOS, STUN_ONLY }

    data class IceConfig(
        val iceServers: List<PeerConnection.IceServer>,
        /** Almeno un server TURN utilizzabile → "sempre relay" è possibile. */
        val hasRelay: Boolean,
        val source: Source,
        /** Presente solo quando hasRelay è false. */
        val reason: Reason? = null,
        /** Epoch ms oltre il quale questa configurazione va rifatta. */
        val expiresAtMs: Long,
    )

    /**
     * Client con un tetto di tempo PROPRIO.
     *
     * Quello condiviso ha `readTimeout(0)` — nessun timeout — ed è giusto così:
     * serve anche ai WebSocket dei relay, dove un'attesa lunga è la norma. Ma
     * questa richiesta gira DENTRO il mutex di CallManager: se il server accetta
     * la connessione e poi tace, resta appesa per sempre e con lei l'intero
     * instradamento dei segnali. Nessuna chiamata squillerebbe più, senza un
     * errore, fino al riavvio dell'app.
     *
     * `callTimeout` limita l'operazione INTERA (connessione, invio, lettura), che
     * è l'unica garanzia che serve qui. `newBuilder()` condivide pool di
     * connessioni e dispatcher: non è un secondo client, è lo stesso con un
     * limite in più.
     */
    private val httpClient: OkHttpClient by lazy {
        okHttpClient.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()
    }

    @Volatile private var cache: IceConfig? = null

    /**
     * Configurazione da passare alla PeerConnection. Va richiesta a OGNI chiamata,
     * non tenuta in una costante: le credenziali del TURN di Flectos sono effimere
     * (TTL ~10 minuti) e scadono fra una chiamata e l'altra.
     */
    suspend fun resolve(force: Boolean = false): IceConfig {
        val cached = cache
        if (!force && cached != null && System.currentTimeMillis() < cached.expiresAtMs) return cached
        // Override dell'utente (self-host o servizio terzo): ha precedenza su
        // Flectos e non tocca la rete (parita' web iceServers.ts).
        val override = overrideConfig()
        if (override != null) {
            cache = override
            return override
        }
        val risolta = fetchFlectosTurn() ?: stunOnly(Reason.OFFLINE)
        cache = risolta
        return risolta
    }

    private suspend fun overrideConfig(): IceConfig? {
        val s = runCatching { callSettingsRepository.current() }.getOrNull() ?: return null
        val url = s.turnUrl.trim()
        if (!isRelayUrl(url)) return null
        val turnBuilder = PeerConnection.IceServer.builder(url)
        if (s.turnUsername.isNotBlank()) turnBuilder.setUsername(s.turnUsername.trim())
        if (s.turnCredential.isNotBlank()) turnBuilder.setPassword(s.turnCredential.trim())
        val servers = listOf(
            PeerConnection.IceServer.builder(STUN_LADDER[0]).createIceServer(),
            turnBuilder.createIceServer(),
        )
        return IceConfig(
            iceServers = servers,
            hasRelay = true,
            source = Source.OVERRIDE,
            reason = null,
            expiresAtMs = System.currentTimeMillis() + OVERRIDE_TTL_MS,
        )
    }

    /** Configurazione gia' in cache se ancora valida, senza toccare la rete. */
    fun cachedOrNull(): IceConfig? =
        cache?.takeIf { System.currentTimeMillis() < it.expiresAtMs }

    /** Da chiamare al logout, al cambio identità e quando cambia il TURN in Impostazioni. */
    fun clearCache() {
        cache = null
    }

    // ── Endpoint Flectos ─────────────────────────────────────────────────────

    private suspend fun fetchFlectosTurn(): IceConfig? = withContext(Dispatchers.IO) {
        if (keyManager.getPublicKeyHex() == null) return@withContext null
        val url = BASE + TURN_CREDENTIALS_PATH
        // POST e non GET, come /api/entitlement/status: la verifica NIP-98 lega la
        // firma all'hash del body, quindi un body c'è comunque e conviene firmarlo.
        val body = "{}"
        try {
            val authEvent = nip17.createNip98AuthEventAny(url, "POST", sha256Hex(body.toByteArray(Charsets.UTF_8)))
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Authorization", authHeader(authEvent))
                .post(body.toRequestBody(JSON_MEDIA))
                .build()
            httpClient.newCall(req).execute().use { res ->
                val raw = leggiCorpoConTetto(res.body, 128L * 1024L, "TURN credentials").toString(Charsets.UTF_8)
                if (!res.isSuccessful || raw.isBlank()) return@withContext null
                parseResponse(raw)
            }
        } catch (e: Exception) {
            // Endpoint non raggiungibile o offline: si degrada a STUN e si riprova
            // più tardi. Non è un errore da mostrare — una chiamata diretta parte
            // lo stesso, e l'indicatore in UI dice la verità sul relay.
            Log.d(TAG, "credenziali TURN non ottenute: ${e.message}")
            null
        }
    }

    private fun parseResponse(raw: String): IceConfig? {
        val root = JsonParser.parseString(raw)
        if (!root.isJsonObject) return null
        val o = root.asJsonObject
        val servers = sanitizeServers(o.get("iceServers"))
        if (servers.isEmpty()) return null

        val hasRelay = servers.any { s -> s.urls.any(::isRelayUrl) }
        // Il TTL arriva dalla rete: se non è un numero non si prova a leggerlo
        // come tale, o `asLong` lancerebbe dentro il parsing di una risposta per
        // il resto valida.
        val ttlSec = o.get("ttl")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asLong?.takeIf { it > 0 } ?: 600L
        return IceConfig(
            iceServers = servers,
            hasRelay = hasRelay,
            // Senza relay la risposta è comunque utile: porta gli STUN e
            // soprattutto il motivo, che è quello che permette alla UI di
            // proporre l'acquisto invece di dire "non disponibile" e basta.
            source = if (hasRelay) Source.FLECTOS else Source.STUN_ONLY,
            reason = if (hasRelay) null else (Reason.fromWire(o.get("reason")?.asStringOrNull()) ?: Reason.UPSTREAM_ERROR),
            expiresAtMs = computeExpiresAtMs(
                nowMs = System.currentTimeMillis(),
                hasRelay = hasRelay,
                ttlSec = ttlSec,
            ),
        )
    }

    /**
     * Scarta tutto ciò che non è stun:/turn:/turns:.
     *
     * La risposta arriva dal nostro endpoint, ma è comunque input di rete: un URL
     * con uno scheme diverso finirebbe dritto nella PeerConnection, e un endpoint
     * compromesso o mal configurato non deve poter dettare a cosa si connette il
     * dispositivo.
     */
    private fun sanitizeServers(raw: com.google.gson.JsonElement?): List<PeerConnection.IceServer> {
        if (raw == null || !raw.isJsonArray) return emptyList()
        val out = mutableListOf<PeerConnection.IceServer>()
        for (item in raw.asJsonArray) {
            if (!item.isJsonObject) continue
            val o = item.asJsonObject
            val urlsEl = o.get("urls")
            val urls = when {
                urlsEl == null -> emptyList()
                urlsEl.isJsonArray -> urlsEl.asJsonArray.mapNotNull { it.asStringOrNull() }
                else -> listOfNotNull(urlsEl.asStringOrNull())
            }.filter(::isIceUrl)
            if (urls.isEmpty()) continue
            val builder = PeerConnection.IceServer.builder(urls)
            o.get("username")?.asStringOrNull()?.let { builder.setUsername(it) }
            o.get("credential")?.asStringOrNull()?.let { builder.setPassword(it) }
            out += builder.createIceServer()
        }
        return out
    }

    private fun stunOnly(reason: Reason): IceConfig = IceConfig(
        // Uno solo: i gradini successivi li mette CallSession, uno alla volta e
        // solo se questo non ha prodotto un indirizzo pubblico.
        iceServers = listOf(PeerConnection.IceServer.builder(STUN_LADDER[0]).createIceServer()),
        hasRelay = false,
        source = Source.STUN_ONLY,
        reason = reason,
        expiresAtMs = System.currentTimeMillis() + STUN_ONLY_RETRY_MS,
    )

    // ── Utilità ──────────────────────────────────────────────────────────────

    private fun com.google.gson.JsonElement.asStringOrNull(): String? =
        if (isJsonPrimitive && asJsonPrimitive.isString) asString else null

    private fun authHeader(authEvent: NostrEvent): String {
        val json = Gson().toJson(authEvent)
        return "Nostr " + Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "IceServers"
        const val BASE = "https://flectos.com"
        const val TURN_CREDENTIALS_PATH = "/api/turn/credentials"

        // STUN di Cloudflare: è l'infrastruttura che serve anche il TURN, e l'app
        // le parla già — nessun osservatore nuovo. Ogni server STUN impara il tuo
        // IP, quindi la lista si tiene corta di proposito.
        const val FALLBACK_STUN = "stun:stun.cloudflare.com:3478"

        /**
         * Porta 53: passa dove la 3478 è filtrata, ed è l'ULTIMA da provare.
         *
         * Non è il gradino innocuo che sembrava. Le reti che intercettano il DNS
         * — router domestici, hotel, quasi tutti gli operatori mobili —
         * dirottano al proprio resolver ogni pacchetto UDP verso la 53,
         * guardando solo il numero di porta. WebRTC interroga TUTTI i server
         * STUN dallo stesso socket, quindi la risposta fasulla del resolver
         * rompe quel socket e fa sparire anche le risposte degli altri server:
         * da candidate srflx in 65 ms si passa a nessun srflx, e la chiamata non
         * si aggancia più.
         *
         * Misurato il 2026-09-14 su rete reale, riproducibile: `3478+53` non
         * produce mai un srflx, `3478` da solo sempre, e la `53` accanto a un
         * altro server sano uccide anche quello. Un server semplicemente morto
         * NON fa danno: il guaio è specifico di chi risponde al posto tuo sullo
         * stesso socket.
         *
         * Quindi va usata da sola, su un gathering tutto suo. Mai in lista.
         */
        const val FILTERED_NET_STUN = "stun:stun.cloudflare.com:53"

        /**
         * I gradini, in ordine. Uno alla volta, MAI insieme: vedi
         * FILTERED_NET_STUN. Si sale solo quando il gradino corrente non ha
         * prodotto un indirizzo pubblico.
         */
        val STUN_LADDER = listOf(FALLBACK_STUN, FILTERED_NET_STUN)

        // Le credenziali effimere si rinnovano due minuti prima della scadenza
        // reale (o a meta' per TTL molto corti), cosi' sia le chiamate nuove
        // sia il rinnovo proattivo a chiamata in corso hanno margine per rinegoziare.
        private const val RENEW_MARGIN_MS = 120_000L
        // Senza TURN si riprova presto: l'utente può aver appena attivato
        // l'entitlement o essere rientrato online.
        private const val STUN_ONLY_RETRY_MS = 5 * 60_000L
        private const val OVERRIDE_TTL_MS = 60 * 60_000L

        internal fun computeExpiresAtMs(nowMs: Long, hasRelay: Boolean, ttlSec: Long): Long {
            if (!hasRelay) return nowMs + STUN_ONLY_RETRY_MS
            val ttlMs = ttlSec * 1000L
            val marginMs = minOf(RENEW_MARGIN_MS, ttlMs / 2L)
            return nowMs + maxOf(ttlMs - marginMs, 30_000L)
        }

        private val JSON_MEDIA = "application/json".toMediaType()

        fun isRelayUrl(u: String): Boolean = u.startsWith("turn:", true) || u.startsWith("turns:", true)

        private fun isIceUrl(u: String): Boolean =
            isRelayUrl(u) || u.startsWith("stun:", true) || u.startsWith("stuns:", true)

        /**
         * La stessa configurazione senza i server TURN.
         *
         * Serve a CHI RISPONDE: il relay lo mette chi chiama, e chi risponde non
         * deve allocarne uno che non gli serve. Non è una rinuncia alla
         * connettività — se ICE fallisce, CallSession lo rimette e fa un restart
         * (vedi addRelayAndRestart).
         */
        fun withoutRelay(servers: List<PeerConnection.IceServer>): List<PeerConnection.IceServer> =
            servers.mapNotNull { s ->
                // Si tiene SOLO `urls`: senza URL turn le credenziali non servono
                // più, e non vanno lasciate in giro in una configurazione che non
                // le userà.
                val urls = s.urls.filterNot(::isRelayUrl)
                if (urls.isEmpty()) null else PeerConnection.IceServer.builder(urls).createIceServer()
            }

        /**
         * Gli stessi server con UN SOLO STUN, quello del gradino chiesto.
         *
         * Tiene l'invariante che rende sicuro l'uso della porta 53: in una
         * configurazione ICE non c'è mai più di uno STUN, quindi un server che
         * risponde male non può portarsi dietro gli altri. I TURN restano dove
         * sono, credenziali comprese: fanno anche da STUN per conto loro.
         *
         * Oltre l'ultimo gradino restituisce i soli TURN: non è un errore, è la
         * constatazione che non resta nessuno STUN da provare.
         */
        fun withStunRung(servers: List<PeerConnection.IceServer>, rung: Int): List<PeerConnection.IceServer> {
            val soloTurn = servers.mapNotNull { s ->
                val urls = s.urls.filter(::isRelayUrl)
                if (urls.isEmpty()) {
                    null
                } else {
                    PeerConnection.IceServer.builder(urls)
                        .setUsername(s.username.orEmpty())
                        .setPassword(s.password.orEmpty())
                        .createIceServer()
                }
            }
            val scelto = STUN_LADDER.getOrNull(rung) ?: return soloTurn
            return listOf(PeerConnection.IceServer.builder(scelto).createIceServer()) + soloTurn
        }
    }
}
