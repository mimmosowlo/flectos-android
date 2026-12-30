package com.flectos.domain.crypto

import android.util.Log
import com.flectos.domain.model.NostrEvent
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import org.bouncycastle.crypto.generators.ECKeyPairGenerator
import org.bouncycastle.crypto.params.ECKeyGenerationParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import java.math.BigInteger
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "Nip46Signer"

/** Transient NIP-46 transport failure (timeout or disconnected bunker relay). */
class Nip46TransientException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)
private const val REQUEST_TIMEOUT_MS = 30_000L
private const val CONNECT_TIMEOUT_MS = 120_000L
private const val NOSTRCONNECT_RELAY = "wss://relay.nsec.app"
private const val MAX_NIP46_INFLIGHT_MESSAGES = 32

internal const val MAX_NIP46_FRAME_CHARS = 256 * 1024

internal fun nip46FrameAllowed(length: Int): Boolean = length in 1..MAX_NIP46_FRAME_CHARS

// Permessi dichiarati al connect: il signer li approva UNA volta sola.
// L'elenco vive in [SignerPermissions], condiviso col percorso Amber (NIP-55):
// erano due copie scritte a mano in due file, e infatti divergevano.
private val NIP46_PERMS = SignerPermissions.NIP46

/**
 * Client NIP-46 (Nostr Connect / remote signer / bunker).
 *
 * Supporta due flussi di accoppiamento:
 *  - bunker:// (URI incollato dall'utente): il client invia `connect` al bunker.
 *  - nostrconnect:// (QR/link generato dall'app): il signer si collega attivamente.
 *
 * Il canale di trasporto è kind:24133, payload cifrato NIP-44 con la chiave
 * effimera del client (clientSecretKey). La chiave privata dell'utente NON
 * entra mai in Flectos.
 *
 * Thread-safety: [connectMutex] serializza le aperture di sessione concorrenti;
 * [pending] è thread-safe per le richieste parallele (es. AUTH NIP-42 da più relay).
 */
@Singleton
class Nip46SignerManager @Inject constructor(
    private val keyManager: KeyManager,
    private val nip44: Nip44,
    @javax.inject.Named("websocket") private val okHttpClient: OkHttpClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inflightMessages = Semaphore(MAX_NIP46_INFLIGHT_MESSAGES)
    private val gson = GsonBuilder().disableHtmlEscaping().create()
    private val random = SecureRandom()
    private val connectMutex = Mutex()

    // Stato sessione (volatile: aggiornati su thread IO, letti da coroutine qualsiasi)
    @Volatile private var clientSecretHex: String? = null
    @Volatile private var clientPubHex: String? = null
    @Volatile private var bunkerPubHex: String? = null

    // WebSocket verso il relay del bunker
    @Volatile private var ws: WebSocket? = null
    @Volatile private var isConnected = false
    @Volatile private var openDeferred: CompletableDeferred<Unit>? = null

    // Correlazione request/response per id (può ci essere più di una richiesta pendente)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String>>()

    // nostrconnect://: deferred che si risolve quando il signer invia `connect`
    @Volatile private var nostrConnectWaiter: CompletableDeferred<String>? = null

    /**
     * Secret del pairing nostrconnect:// in corso.
     *
     * Sta nell'URI che l'utente mostra al proprio signer, quindi solo quel
     * signer lo conosce: è ciò che impedisce a un estraneo di vincere la corsa
     * e presentarsi al posto suo. Non persistito, monouso.
     */
    @Volatile private var pairingSecret: String? = null

    /** Emette l'auth_url quando il signer chiede approvazione interattiva. */
    private val _authUrl = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val authUrl: SharedFlow<String> = _authUrl

    fun isActive(): Boolean = keyManager.isNip46Login()

    // ── bunker:// ─────────────────────────────────────────────────────────────

    /**
     * Connette al bunker tramite URI bunker:// o indirizzo NIP-05.
     * Restituisce la pubkey dell'utente dopo handshake riuscito.
     */
    suspend fun connectBunker(input: String): String {
        val bunker = BunkerUri.parse(input)
            ?: throw IllegalArgumentException(
                "URI non valido. Formato atteso: bunker://<pubkey>?relay=<wss://...>"
            )
        val (sec, pub) = generateClientKey()
        setSession(sec, pub, bunker.pubkey)
        openSocket(bunker.relay, pub)
        // connect: [bunkerPubkey, secret, perms]
        sendRequest("connect", listOf(bunker.pubkey, bunker.secret ?: "", NIP46_PERMS.joinToString(",")))
        val pubkey = sendRequest("get_public_key", emptyList())
        requireValidPubkey(pubkey)
        keyManager.saveNip46Login(pubkey, sec, bunker.pubkey, bunker.relay, bunker.secret ?: "")
        return pubkey
    }

    // ── nostrconnect:// ───────────────────────────────────────────────────────

    /**
     * Genera l'URI nostrconnect:// da mostrare come QR/link, e restituisce
     * una Deferred che si risolve con la pubkey quando il signer si collega.
     */
    fun startNostrConnect(): Pair<String, Deferred<String>> {
        val (sec, pub) = generateClientKey()
        clientSecretHex = sec
        clientPubHex = pub
        val secret = generateToken()
        pairingSecret = secret
        val waiter = CompletableDeferred<String>()
        nostrConnectWaiter = waiter
        val uri = buildNostrConnectUri(pub, NOSTRCONNECT_RELAY, secret)

        val deferred: Deferred<String> = scope.async {
            openSocket(NOSTRCONNECT_RELAY, pub)
            val bunkerPub = withTimeout(CONNECT_TIMEOUT_MS) { waiter.await() }
            setSession(sec, pub, bunkerPub)
            val pubkey = sendRequest("get_public_key", emptyList())
            requireValidPubkey(pubkey)
            keyManager.saveNip46Login(pubkey, sec, bunkerPub, NOSTRCONNECT_RELAY, secret)
            pubkey
        }
        return uri to deferred
    }

    // ── Operazioni crittografiche (chiamate da Nip17) ─────────────────────────

    /**
     * Firma un evento delegando al bunker, e LEGA la risposta alla richiesta.
     *
     * FL-38 (audit 2026-09-21): `sendRequest` garantisce solo che la risposta
     * arrivi cifrata e firmata dal bunker giusto, con l'id della richiesta
     * (vedi [parseDecrypted]). Non garantisce che l'evento firmato sia QUELLO
     * che abbiamo chiesto: un bunker che restituisse un altro `kind`, un altro
     * `content` o un evento di un'ALTRA chiave non verrebbe notato da nessuno,
     * e lo pubblicheremmo come la richiesta che credevamo di aver fatto.
     * [firmaLegata] applica il confronto e fallisce chiuso; vedi
     * `SignerLegame.kt` per cosa si accetta e cosa no (in particolare:
     * `created_at` riscritto e i tag in più sono leciti).
     */
    suspend fun signEvent(eventJson: String): String {
        val risposta = ensureConnectedThen("sign_event", listOf(eventJson))
        firmaLegata(
            template = gson.fromJson(eventJson, NostrEvent::class.java),
            firmato = gson.fromJson(risposta, NostrEvent::class.java),
            pubkeyAttesa = identitaAttiva(),
        )
        return risposta
    }

    suspend fun nip44Encrypt(plaintext: String, recipientPubkeyHex: String): String =
        ensureConnectedThen("nip44_encrypt", listOf(recipientPubkeyHex, plaintext))

    suspend fun nip44Decrypt(ciphertext: String, senderPubkeyHex: String): String =
        ensureConnectedThen("nip44_decrypt", listOf(senderPubkeyHex, ciphertext))

    /** Chiude il WebSocket e azzera lo stato. Chiamato su logout. */
    fun disconnect() {
        ws?.close(1000, null)
        ws = null
        isConnected = false
        val ex = CancellationException("Logout NIP-46")
        pending.values.forEach { it.cancel(ex) }
        pending.clear()
        nostrConnectWaiter?.cancel(ex)
        nostrConnectWaiter = null
        pairingSecret = null
        clientSecretHex = null
        clientPubHex = null
        bunkerPubHex = null
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private fun setSession(sec: String, pub: String, bunkerPub: String) {
        clientSecretHex = sec
        clientPubHex = pub
        bunkerPubHex = bunkerPub
    }

    /** Ripristina la sessione lazy: riconnette al relay del bunker se necessario. */
    private suspend fun ensureConnectedThen(method: String, params: List<String>): String {
        if (!isConnected) {
            connectMutex.withLock {
                if (!isConnected) restoreSessionInternal()
            }
        }
        return sendRequest(method, params)
    }

    private suspend fun restoreSessionInternal() {
        val sec    = clientSecretHex ?: keyManager.getNip46ClientSecret()
            ?: error("NIP-46: sessione non trovata — ri-accedi")
        val bPub   = bunkerPubHex ?: keyManager.getNip46BunkerPubkey()
            ?: error("NIP-46: bunker pubkey mancante")
        val relay  = keyManager.getNip46RelayUrl()
            ?: error("NIP-46: relay URL mancante")
        val cPub   = keyManager.derivePublicKey(sec)
        setSession(sec, cPub, bPub)
        openSocket(relay, cPub)
    }

    private suspend fun openSocket(relayUrl: String, clientPub: String) {
        ws?.close(1000, null)
        ws = null
        isConnected = false
        val deferred = CompletableDeferred<Unit>()
        openDeferred = deferred

        val request = Request.Builder().url(relayUrl).build()
        ws = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "Relay NIP-46 connesso: $relayUrl")
                isConnected = true
                // Sottoscriviamo kind:24133 indirizzati al nostro clientPubkey
                val sub = gson.toJson(listOf("REQ", "nip46-${clientPub.take(8)}", mapOf(
                    "kinds" to listOf(24133),
                    "#p"    to listOf(clientPub)
                )))
                webSocket.send(sub)
                deferred.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!nip46FrameAllowed(text.length)) {
                    Log.w(TAG, "NIP-46: oversized frame ignored (${text.length} chars)")
                    return
                }
                if (!inflightMessages.tryAcquire()) {
                    Log.w(TAG, "NIP-46: frame dropped due to backpressure")
                    return
                }
                val job = scope.launch { handleMessage(text) }
                job.invokeOnCompletion { inflightMessages.release() }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "Relay NIP-46 errore: ${t.message}")
                isConnected = false
                deferred.completeExceptionally(t)
                failAllPending("Relay NIP-46 disconnesso")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "Relay NIP-46 chiuso ($code)")
                isConnected = false
            }
        })

        withTimeout(10_000L) { deferred.await() }
    }

    private suspend fun sendRequest(method: String, params: List<String>): String {
        val sec     = clientSecretHex ?: error("NIP-46: nessuna sessione attiva")
        val cPub    = clientPubHex ?: error("NIP-46: client pubkey mancante")
        val bPub    = bunkerPubHex ?: error("NIP-46: bunker pubkey non impostata")
        val id      = UUID.randomUUID().toString()
        val reqJson = gson.toJson(Nip46Request(id, method, params))
        val enc     = nip44.encrypt(reqJson, sec, bPub)
        val event   = buildTransportEvent(enc, cPub, bPub, sec)

        val deferred = CompletableDeferred<String>()
        pending[id] = deferred
        ws?.send(gson.toJson(listOf("EVENT", event))) ?: run {
            pending.remove(id)
            throw Nip46TransientException("NIP-46: WebSocket non aperto per '$method'")
        }

        return try {
            withTimeout(REQUEST_TIMEOUT_MS) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            pending.remove(id)
            throw Nip46TransientException("NIP-46 timeout per '$method' (${REQUEST_TIMEOUT_MS / 1000}s)", e)
        } catch (e: CancellationException) {
            pending.remove(id)
            throw e
        }
    }

    private suspend fun handleMessage(text: String) {
        try {
            val array = JsonParser.parseString(text).asJsonArray
            if (array[0].asString != "EVENT") return
            val event = gson.fromJson(array[2], NostrEvent::class.java)
            if (event.kind != 24133) return

            // BINDING DEL MITTENTE E FIRMA DEL TRASPORTO.
            //
            // La conversation key veniva derivata da `event.pubkey`, cioè da
            // CHIUNQUE avesse spedito l'evento. E `clientPubHex` non è un
            // segreto: è la pubkey di ogni evento di trasporto che pubblichiamo
            // ed è dentro l'URI nostrconnect://. Quindi bastava costruire un
            // kind:24133 con `#p = clientPub` per farsi decifrare — e, da lì,
            // farsi ascoltare come se si fosse il signer dell'utente.
            //
            // Con un bunker già stabilito la regola è secca: parla solo lui.
            // Durante il pairing il bunker ancora non lo conosciamo, e lì a
            // proteggere è il secret validato in `parseDecrypted`.
            //
            // FL-44 (audit 2026-09-21): il solo confronto su `pubkey` non
            // autentica niente, perché `pubkey` è un campo che il mittente
            // scrive. `trasportoAttendibile` verifica PRIMA la firma sull'id
            // ricalcolato (la stessa verifica applicata agli eventi dei relay) e
            // POI l'autore. Durante il pairing l'autore non è confrontabile, ma
            // la firma sì: si verifica lo stesso.
            when (val esito = trasportoAttendibile(event, bunkerPubHex)) {
                EsitoTrasporto.Ok -> Unit
                is EsitoTrasporto.Rifiutato -> {
                    Log.w(TAG, "NIP-46: trasporto scartato (${esito.motivo.name.lowercase()}) da ${event.pubkey.take(8)}")
                    return
                }
            }

            val sec = clientSecretHex ?: return
            val decrypted = try {
                nip44.decrypt(event.content, sec, event.pubkey)
            } catch (e: Exception) {
                Log.w(TAG, "NIP-46: decrypt fallito da ${event.pubkey.take(8)}: ${e.message}")
                return
            }
            parseDecrypted(decrypted, event.pubkey)
        } catch (_: Exception) { }
    }

    /**
     * Il secret di pairing compare fra i `params` di un `connect`?
     *
     * `true` anche quando non c'è un pairing in corso (`pairingSecret == null`):
     * lì il secret non è la difesa — è il flusso bunker://, dove a proteggere è
     * il binding sul mittente in [handleMessage].
     */
    private fun secretCombacia(params: com.google.gson.JsonArray?): Boolean {
        val atteso = pairingSecret ?: return true
        if (params == null) return false
        return (0 until params.size()).any { i ->
            params[i]?.takeIf { !it.isJsonNull }?.asString == atteso
        }
    }

    private fun parseDecrypted(raw: String, senderPubkey: String) {
        try {
            val obj = JsonParser.parseString(raw).asJsonObject
            val hasMethod = obj.has("method") && !obj.get("method").isJsonNull
            val hasResult = obj.has("result") || obj.has("error")

            if (hasMethod) {
                // Richiesta in entrata dal signer (flusso nostrconnect://)
                val id     = obj.get("id")?.takeIf { !it.isJsonNull }?.asString ?: ""
                val method = obj.get("method").asString
                if (method == "connect") {
                    // VALIDAZIONE DEL SECRET DI PAIRING.
                    //
                    // Prima il waiter veniva completato con la pubkey del
                    // mittente senza mai leggere `params`. Durante un pairing
                    // nostrconnect:// bastava quindi arrivare primi: il
                    // successivo `get_public_key` tornava l'identità
                    // dell'ATTACCANTE e l'utente si ritrovava loggato in un
                    // account non suo, convinto del contrario — con tutti i
                    // messaggi "sicuri" indirizzati altrove.
                    //
                    // Il secret sta nell'URI che l'utente ha appena mostrato al
                    // proprio signer: chi non l'ha visto non può rispondere.
                    // È il controllo che nostr-tools fa lato web.
                    // Il secret si cerca in QUALUNQUE posizione di `params`, non
                    // solo nella prima: la convenzione varia. nostr-tools manda
                    // `connect` con `[pubkey, secret]`, altri signer mandano il
                    // solo `[secret]`. Fissare l'indice 0 avrebbe rifiutato un
                    // signer legittimo che usa la prima forma — cioè avrebbe
                    // rotto il login invece di proteggerlo.
                    if (!secretCombacia(obj.getAsJsonArray("params"))) {
                        Log.w(TAG, "NIP-46: connect senza il secret di pairing da ${senderPubkey.take(8)}, ignorato")
                        return
                    }

                    // Invia ack e notifica il waiter
                    scope.launch {
                        val sec  = clientSecretHex ?: return@launch
                        val cPub = clientPubHex ?: return@launch
                        val ack  = gson.toJson(Nip46Response(id, "ack", ""))
                        val enc  = nip44.encrypt(ack, sec, senderPubkey)
                        val ev   = buildTransportEvent(enc, cPub, senderPubkey, sec)
                        ws?.send(gson.toJson(listOf("EVENT", ev)))
                    }
                    pairingSecret = null // monouso
                    nostrConnectWaiter?.complete(senderPubkey)
                    nostrConnectWaiter = null
                }
                return
            }

            if (hasResult) {
                // Risposta dal signer a una nostra richiesta
                val id     = obj.get("id")?.takeIf { !it.isJsonNull }?.asString ?: ""
                val result = obj.get("result")?.takeIf { !it.isJsonNull }?.asString
                val error  = obj.get("error")?.takeIf { !it.isJsonNull }?.asString

                // Pairing nostrconnect:// nella forma prevista dalla SPEC: il
                // signer non manda una richiesta `connect`, manda una RISPOSTA il
                // cui `result` è il secret dell'URI. È quello che verifica
                // nostr-tools (nip46.js: `response.result === secret`), e Android
                // non lo gestiva affatto — un signer conforme alla spec restava
                // appeso finché il pairing non andava in timeout.
                //
                // Vale solo mentre un pairing è davvero in corso, e il secret
                // deve combaciare: è la stessa prova di "hai visto l'URI".
                val inAttesaDiPairing = nostrConnectWaiter != null
                if (inAttesaDiPairing && pairingSecret != null && result != null && result == pairingSecret) {
                    Log.i(TAG, "NIP-46: pairing completato da ${senderPubkey.take(8)} (forma a risposta)")
                    pairingSecret = null // monouso
                    nostrConnectWaiter?.complete(senderPubkey)
                    nostrConnectWaiter = null
                    return
                }

                // auth_url: callback UI, mantieni il deferred in attesa.
                //
                // L'URL arriva dal signer, che NON è fidato, e a valle finiva in
                // uno startActivity(ACTION_VIEW) senza alcun controllo di schema.
                // Bastava quindi far arrivare un auth_url per aprire sul telefono
                // una pagina scelta da altri — nell'istante esatto in cui l'utente
                // si aspetta la richiesta di approvazione del proprio signer, che
                // è il momento perfetto per una pagina di phishing — o un deep
                // link verso qualunque app che registri uno schema.
                //
                // Solo https://, come fa già il web (remoteSigner.ts).
                if (result == "auth_url") {
                    val url = error
                    if (url == null) return
                    if (!url.startsWith("https://", ignoreCase = true)) {
                        Log.w(TAG, "NIP-46: auth_url con schema non consentito, ignorato")
                        return
                    }
                    scope.launch { _authUrl.emit(url) }
                    return
                }

                // FL-38 (attribuzione): la risposta vale solo se il suo `id` è
                // quello di una richiesta ANCORA in attesa. Prima lo si faceva
                // solo con `pending.remove(id)`, cioè implicitamente: ora la
                // decisione è una funzione pura e testabile ([rispostaCorrelata]),
                // e `remove` resta l'unico punto che la consuma (atomico, per le
                // richieste concorrenti). Una risposta con un id mai emesso non
                // deve completare una richiesta diversa.
                val inAttesa = rispostaCorrelata(id, pending.keys)
                val deferred = if (inAttesa) pending.remove(id) else null
                if (deferred == null) {
                    Log.w(TAG, "NIP-46: risposta con id non richiesto, ignorata")
                    return
                }
                if (!error.isNullOrBlank() && error != "null" && error.isNotEmpty()) {
                    deferred.completeExceptionally(Exception("NIP-46 error: $error"))
                } else {
                    deferred.complete(result ?: "")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "NIP-46 parseDecrypted: ${e.message}")
        }
    }

    private fun failAllPending(reason: String) {
        val ex = Nip46TransientException(reason)
        pending.values.forEach { it.completeExceptionally(ex) }
        pending.clear()
    }

    // ── Firma del trasporto kind:24133 ────────────────────────────────────────

    private fun buildTransportEvent(
        content: String,
        pubkey: String,
        recipientPubkey: String,
        privkeyHex: String
    ): NostrEvent {
        val event = NostrEvent(
            id = "", pubkey = pubkey, createdAt = System.currentTimeMillis() / 1000,
            kind = 24133, tags = listOf(listOf("p", recipientPubkey)), content = content, sig = ""
        )
        val withId = event.copy(id = computeEventId(event))
        return withId.copy(sig = schnorrSign(withId.id, privkeyHex))
    }

    // ── Generazione chiavi ────────────────────────────────────────────────────

    private fun generateClientKey(): Pair<String, String> {
        val domain = NostrCurveParams.DOMAIN
        val gen = ECKeyPairGenerator()
        gen.init(ECKeyGenerationParameters(domain, random))
        val raw = (gen.generateKeyPair().private as ECPrivateKeyParameters).d.toByteArray()
        val privBytes = when {
            raw.size == 33 && raw[0] == 0.toByte() -> raw.copyOfRange(1, 33)
            raw.size < 32 -> ByteArray(32 - raw.size) + raw
            else -> raw.copyOf(32)
        }
        val privHex = privBytes.toHex()
        val pubHex  = keyManager.derivePublicKey(privBytes)
        return privHex to pubHex
    }

    private fun generateToken(): String =
        ByteArray(16).also { random.nextBytes(it) }.toHex()

    private fun buildNostrConnectUri(clientPub: String, relay: String, secret: String): String {
        val encodedRelay = URLEncoder.encode(relay, "UTF-8")
        val encodedPerms = URLEncoder.encode(NIP46_PERMS.joinToString(","), "UTF-8")
        return "nostrconnect://$clientPub?relay=$encodedRelay&secret=$secret" +
            "&perms=$encodedPerms&name=FLECTOS"
    }

    private fun requireValidPubkey(pubkey: String) {
        require(pubkey.matches(Regex("^[0-9a-f]{64}$"))) {
            "Il signer ha restituito una pubkey non valida: $pubkey"
        }
    }

    /**
     * La pubkey dell'identità con cui stiamo firmando.
     *
     * È il termine di paragone di [firmaLegata]: senza identità non si firma,
     * quindi l'assenza è un'invariante di programmazione, non un errore utente.
     */
    private fun identitaAttiva(): String =
        keyManager.getPublicKeyHex() ?: error("NIP-46: nessuna identita' attiva")

    // ── Crypto primitivi (inline per evitare dipendenza circolare con Nip17) ──

    /**
     * Id dell'evento da far firmare al signer.
     *
     * FL-78 (audit 2026-09-21): si usa il serializzatore CANONICO, non
     * `gson.toJson(...)`. Due motivi, e il secondo è il più importante:
     *
     *  1. Gson applica le sue regole — HTML-escaping, formato dei numeri, ordine
     *     dei campi dell'oggetto — invece di quelle di NIP-01. Su un content con
     *     caratteri da escapare (il padding base64 `=`, `<`, `&`) l'id calcolato
     *     qui NON è quello che calcolano i relay e gli altri client: la firma
     *     risulta valida solo per noi, e il relay risponde "invalid: event id
     *     does not match". È la stessa causa (FIX S58) che in `Nip17.kt` è già
     *     stata corretta con `disableHtmlEscaping()`.
     *  2. `NostrEventVerifier.serialize` esiste, è testato contro i vettori d'oro
     *     di nostr-tools, ed è la stessa funzione con cui VERIFICHIAMO gli eventi
     *     in ingresso. Calcolare con un'implementazione e verificare con un'altra
     *     è il modo per non accorgersi di una divergenza.
     */
    private fun computeEventId(event: NostrEvent): String = NostrEventVerifier.computeId(event)

    private fun schnorrSign(eventIdHex: String, privkeyHex: String): String {
        val domain = NostrCurveParams.DOMAIN
        val n = domain.n
        val G = domain.g

        val privBytes  = privkeyHex.hexToBytes()
        val msgBytes   = eventIdHex.hexToBytes()
        val privInt    = BigInteger(1, privBytes)
        val pubPoint   = G.multiply(privInt).normalize()
        val privScalar = if (pubPoint.yCoord.encoded.last().toInt() and 1 == 1)
            n.subtract(privInt) else privInt
        val Px = pubPoint.xCoord.encoded
        val privScalarBytes = privScalar.toByteArray32()

        val rand = ByteArray(32).also { random.nextBytes(it) }
        val auxHash = taggedHash("BIP0340/aux", rand)
        val t = ByteArray(32) { i -> (privScalarBytes[i].toInt() xor auxHash[i].toInt()).toByte() }
        val k0 = BigInteger(1, taggedHash("BIP0340/nonce", t + Px + msgBytes)).mod(n)
        require(k0 != BigInteger.ZERO) { "Nonce zero" }

        val R = G.multiply(k0).normalize()
        val k = if (R.yCoord.encoded.last().toInt() and 1 == 1) n.subtract(k0) else k0
        val Rx = R.xCoord.encoded
        val e = BigInteger(1, taggedHash("BIP0340/challenge", Rx + Px + msgBytes)).mod(n)
        val s = k.add(e.multiply(privScalar)).mod(n)
        return (Rx.toHex() + s.toByteArray32().toHex())
    }

    private fun taggedHash(tag: String, data: ByteArray): ByteArray {
        val h = sha256(tag.toByteArray(Charsets.UTF_8))
        return sha256(h + h + data)
    }

    private fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)


    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private fun String.hexToBytes() =
        ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun BigInteger.toByteArray32(): ByteArray {
        val raw = toByteArray()
        return when {
            raw.size == 33 && raw[0] == 0.toByte() -> raw.copyOfRange(1, 33)
            raw.size < 32 -> ByteArray(32 - raw.size) + raw
            else -> raw.copyOf(32)
        }
    }
}
