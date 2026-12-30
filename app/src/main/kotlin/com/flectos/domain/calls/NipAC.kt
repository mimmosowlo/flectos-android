package com.flectos.domain.calls

import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.UUID

/**
 * NIP-AC — "P2P Voice and Video calls over WebRTC".
 * Costruzione e validazione degli eventi di signaling (kind 25050-25055).
 *
 * Gemello di `src/lib/calls/nipAC.ts` sul web. I kind e i nomi dei tag sono
 * codificati SOLO qui: una divergenza della spec si corregge in un punto solo,
 * su entrambe le piattaforme.
 *
 * Spec: PR nostr-protocol/nips#2301, revisione fissata in
 * `Sito web/flectos-web-0.1.0.e/docs/nip-ac-pin.md`. È un draft NON mergiato:
 * prima di ogni release che tocca le chiamate va ri-diffato contro quel pin.
 *
 * Forma degli eventi:
 *   25050 offer        content = SDP    tag call-type = "voice" | "video"
 *   25051 answer       content = SDP
 *   25052 candidate    content = JSON {candidate, sdpMid, sdpMLineIndex}
 *   25053 hangup       content = ""
 *   25054 reject       content = ""
 *   25055 renegotiate  content = SDP
 * Tag obbligatori su tutti: ["p", destinatario], ["call-id", uuid], ["alt", testo].
 *
 * Questi eventi non vanno MAI pubblicati in chiaro: viaggiano dentro un wrap
 * ephemeral kind:21059 (vedi EphemeralWrap).
 */
object NipAC {

    const val KIND_OFFER = 25050
    const val KIND_ANSWER = 25051
    const val KIND_CANDIDATE = 25052
    const val KIND_HANGUP = 25053
    const val KIND_REJECT = 25054
    const val KIND_RENEGOTIATE = 25055

    val SIGNAL_KINDS = setOf(KIND_OFFER, KIND_ANSWER, KIND_CANDIDATE, KIND_HANGUP, KIND_REJECT, KIND_RENEGOTIATE)

    /**
     * Limiti difensivi: il contenuto arriva da un peer che non controlliamo e
     * finisce dentro setRemoteDescription/addIceCandidate. Un SDP reale sta sotto
     * i 10 KB anche con molti candidate in-band.
     */
    const val MAX_SDP_BYTES = 32 * 1024

    // Tetto sui candidate ICE infilati dentro l'SDP invece che via trickle: un
    // SDP pieno di vanilla-ICE ne ha poche decine; centinaia sono spazzatura.
    private const val MAX_INBAND_CANDIDATES = 50

    // Forma di una riga a=candidate: (foundation, component, protocol,
    // priority, address, port, typ) — la stessa famiglia di controlli di
    // parseCandidate, applicata ai candidate che arrivano dentro l'SDP.
    private val CANDIDATE_RIGA = Regex(
        """^(?:a=)?candidate:\S+\s+\d+\s+(?:udp|tcp)\s+\d+\s+\S+\s+\d+\s+typ\s+[a-z]+(?:\s|$)""",
        RegexOption.IGNORE_CASE,
    )
    private const val MAX_SDP_MID_LEN = 64
    private const val MAX_SDP_MLINE_INDEX = 16
    const val MAX_CANDIDATE_BYTES = 2 * 1024

    private val CALL_ID_RE = Regex("^[A-Za-z0-9._-]{8,64}$")
    private val HEX64_RE = Regex("^[0-9a-f]{64}$")

    // Stesso motivo del fix S58 in Nip17: il Gson di default fa l'HTML-escaping
    // di '=' e '&', e un SDP ha un '=' su OGNI riga. Con l'escaping attivo l'id
    // calcolato qui divergerebbe da quello del web e ogni evento di signaling
    // verrebbe rifiutato — non un caso limite, il 100% delle chiamate.
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    enum class CallType(val wire: String) {
        VOICE("voice"),
        VIDEO("video");

        companion object {
            fun fromWire(v: String?): CallType? = entries.firstOrNull { it.wire == v }
        }
    }

    /** Un candidate ICE nella forma prevista dalla spec. */
    data class IceCandidate(
        val candidate: String,
        val sdpMid: String?,
        val sdpMLineIndex: Int?
    )

    /** Evento di signaling già validato. */
    data class CallSignal(
        val kind: Int,
        val callId: String,
        /** Mittente reale: pubkey dell'evento interno firmato. */
        val senderPubkey: String,
        /** Destinatario dal tag "p". In 1:1 coincide con la nostra pubkey. */
        val recipientPubkey: String,
        val createdAt: Long,
        /** Solo 25050. */
        val callType: CallType? = null,
        /** 25050 | 25051 | 25055. */
        val sdp: String? = null,
        /** Solo 25052. */
        val candidate: IceCandidate? = null,
        /** ID dell'evento interno firmato (usato per deduplica breve). */
        val eventId: String = "",
    )

    /** Evento non firmato, pronto per il signer. */
    data class Template(
        val kind: Int,
        val content: String,
        val createdAt: Long,
        val tags: List<List<String>>
    )

    fun newCallId(): String = UUID.randomUUID().toString()

    fun isSignalKind(kind: Int): Boolean = kind in SIGNAL_KINDS

    // ── Costruzione ──────────────────────────────────────────────────────────
    //
    // createdAt = adesso, sempre. La randomizzazione all'indietro di NIP-59 qui
    // sarebbe attiva: gli eventi di signaling sono ordinati fra loro (offer
    // prima di answer prima dei candidate) e un timestamp inventato rompe sia
    // l'ordinamento sia la finestra di validità applicata dal ricevente.

    private fun nowSec(): Long = System.currentTimeMillis() / 1000

    private fun baseTags(callId: String, recipientPubkey: String, alt: String): List<List<String>> = listOf(
        listOf("p", recipientPubkey),
        listOf("call-id", callId),
        listOf("alt", alt)
    )

    fun buildOffer(callId: String, recipientPubkey: String, sdp: String, callType: CallType) = Template(
        kind = KIND_OFFER,
        content = sdp,
        createdAt = nowSec(),
        tags = baseTags(callId, recipientPubkey, "WebRTC call offer") + listOf(listOf("call-type", callType.wire))
    )

    fun buildAnswer(callId: String, recipientPubkey: String, sdp: String) = Template(
        kind = KIND_ANSWER,
        content = sdp,
        createdAt = nowSec(),
        tags = baseTags(callId, recipientPubkey, "WebRTC call answer")
    )

    fun buildCandidate(callId: String, recipientPubkey: String, candidate: IceCandidate): Template {
        // Solo i tre campi previsti dalla spec: un candidate della libreria
        // WebRTC porta con sé anche address/port già estratti, e serializzarli
        // duplicherebbe verso il peer dati che stanno già nella stringa.
        val payload = JsonObject().apply {
            addProperty("candidate", candidate.candidate)
            // JsonNull esplicito invece di null: il web serializza sempre le tre
            // chiavi, e un campo assente non è la stessa cosa di un campo nullo
            // per un parser severo dall'altra parte.
            if (candidate.sdpMid != null) addProperty("sdpMid", candidate.sdpMid) else add("sdpMid", JsonNull.INSTANCE)
            if (candidate.sdpMLineIndex != null) addProperty("sdpMLineIndex", candidate.sdpMLineIndex) else add("sdpMLineIndex", JsonNull.INSTANCE)
        }
        return Template(
            kind = KIND_CANDIDATE,
            content = gson.toJson(payload),
            createdAt = nowSec(),
            tags = baseTags(callId, recipientPubkey, "WebRTC ICE candidate")
        )
    }

    fun buildHangup(callId: String, recipientPubkey: String) = Template(
        kind = KIND_HANGUP,
        content = "",
        createdAt = nowSec(),
        tags = baseTags(callId, recipientPubkey, "WebRTC call hangup")
    )

    /**
     * La spec NON prevede un tag "reason": il motivo del rifiuto non va
     * inventato qui. Se serve distinguere "occupato" da "rifiutato", è UI locale
     * del chiamante.
     */
    fun buildReject(callId: String, recipientPubkey: String) = Template(
        kind = KIND_REJECT,
        content = "",
        createdAt = nowSec(),
        tags = baseTags(callId, recipientPubkey, "WebRTC call rejection")
    )

    fun buildRenegotiate(callId: String, recipientPubkey: String, sdp: String) = Template(
        kind = KIND_RENEGOTIATE,
        content = sdp,
        createdAt = nowSec(),
        tags = baseTags(callId, recipientPubkey, "WebRTC call renegotiation")
    )

    // ── Validazione ──────────────────────────────────────────────────────────

    class InvalidSignal(message: String) : IllegalArgumentException(message)

    private fun tagValue(tags: List<List<String>>, name: String): String? =
        tags.firstOrNull { it.firstOrNull() == name }?.getOrNull(1)

    private fun requireSdp(content: String, what: String): String {
        if (content.toByteArray(Charsets.UTF_8).size > MAX_SDP_BYTES) {
            throw InvalidSignal("$what: SDP oltre $MAX_SDP_BYTES byte")
        }
        // Ogni SDP valido inizia con la riga di versione "v=0". Controllo da due
        // soldi che scarta il grosso della spazzatura prima di WebRTC.
        if (!content.startsWith("v=0")) throw InvalidSignal("$what: contenuto non è un SDP")
        // F-47 (parità con assertSdp del web): pinning delle m-line e validazione
        // dei candidate in-band. L'SDP è firmato dal peer autenticato e il
        // fingerprint DTLS viaggia dentro di lui, quindi il media non si può
        // dirottare: ma un peer ostile può farci negoziare media che non
        // aspettavamo (m=application, o una terza m-line) o infilare candidate
        // nell'SDP, dietro il percorso trickle dove vengono controllati uno per
        // uno. Accettiamo solo audio e al più un video — ciò che NIP-AC produce —
        // e i candidate in-band (che un client ICE "vanilla" può legittimamente
        // usare) passano lo stesso controllo di forma del trickle.
        val visti = mutableSetOf<String>()
        var inBand = 0
        for (riga in content.split(Regex("\r\n|\r|\n"))) {
            if (riga.startsWith("a=candidate:")) {
                if (++inBand > MAX_INBAND_CANDIDATES) {
                    throw InvalidSignal("$what: troppi candidate in-band")
                }
                if (!CANDIDATE_RIGA.containsMatchIn(riga)) {
                    throw InvalidSignal("$what: candidate in-band malformato")
                }
                continue
            }
            if (!riga.startsWith("m=")) continue
            val media = riga.removePrefix("m=").split(" ").first()
            if (media != "audio" && media != "video") {
                throw InvalidSignal("$what: m-line non ammessa \"$media\"")
            }
            if (!visti.add(media)) throw InvalidSignal("$what: m-line \"$media\" duplicata")
        }
        if (visti.isEmpty()) throw InvalidSignal("$what: nessuna m-line nell'SDP")
        return content
    }

    private fun parseCandidate(content: String): IceCandidate {
        if (content.toByteArray(Charsets.UTF_8).size > MAX_CANDIDATE_BYTES) {
            throw InvalidSignal("candidate: oltre $MAX_CANDIDATE_BYTES byte")
        }
        val root = try {
            JsonParser.parseString(content)
        } catch (e: Exception) {
            throw InvalidSignal("candidate: contenuto non è JSON")
        }
        if (!root.isJsonObject) throw InvalidSignal("candidate: JSON non è un oggetto")
        val o = root.asJsonObject
        val c = o.get("candidate")
        if (c == null || !c.isJsonPrimitive || !c.asJsonPrimitive.isString) {
            throw InvalidSignal("candidate: campo \"candidate\" mancante")
        }
        val candStr = c.asString
        if (candStr.contains('\r') || candStr.contains('\n')) {
            throw InvalidSignal("candidate: newlines not allowed")
        }
        if (candStr.isNotEmpty() && !CANDIDATE_RIGA.containsMatchIn(candStr)) {
            throw InvalidSignal("candidate: invalid ICE format")
        }
        val mid = o.get("sdpMid")?.takeIf { !it.isJsonNull }
        if (mid != null) {
            if (!(mid.isJsonPrimitive && mid.asJsonPrimitive.isString)) {
                throw InvalidSignal("candidate: sdpMid non valido")
            }
            val midStr = mid.asString
            if (midStr.length > MAX_SDP_MID_LEN || midStr.contains('\r') || midStr.contains('\n')) {
                throw InvalidSignal("candidate: sdpMid non valido")
            }
        }
        val idx = o.get("sdpMLineIndex")?.takeIf { !it.isJsonNull }
        val parsedIdx = if (idx != null) {
            if (!(idx.isJsonPrimitive && idx.asJsonPrimitive.isNumber)) {
                throw InvalidSignal("candidate: sdpMLineIndex non valido")
            }
            val num = idx.asDouble
            if (!num.isFinite() || num != Math.rint(num) || num < 0.0 || num > MAX_SDP_MLINE_INDEX.toDouble()) {
                throw InvalidSignal("candidate: sdpMLineIndex non valido")
            }
            num.toInt()
        } else {
            null
        }
        // Un candidate vuoto ("") è legittimo: segnala la fine della raccolta ICE.
        return IceCandidate(
            candidate = candStr,
            sdpMid = mid?.asString,
            sdpMLineIndex = parsedIdx,
        )
    }

    /**
     * Valida un evento di signaling già decifrato e con firma verificata, e lo
     * traduce in [CallSignal]. Lancia [InvalidSignal] su qualsiasi anomalia: il
     * chiamante deve trattarlo come "evento da ignorare", non come errore da
     * mostrare — chiunque può spedirci spazzatura dentro un wrap.
     *
     * [selfPubkey] è la nostra identità: un evento non indirizzato a noi non va
     * processato nemmeno se il relay ce l'ha consegnato.
     */
    fun parseSignal(inner: NostrEvent, selfPubkey: String): CallSignal {
        if (!isSignalKind(inner.kind)) throw InvalidSignal("kind non di signaling: ${inner.kind}")
        if (!HEX64_RE.matches(inner.pubkey)) throw InvalidSignal("pubkey mittente non valida")

        val tags = inner.tags
        val callId = tagValue(tags, "call-id")
        if (callId == null || !CALL_ID_RE.matches(callId)) throw InvalidSignal("call-id assente o non valido")

        // In 1:1 il tag "p" è uno solo; la spec ne prevede uno per membro nelle
        // chiamate di gruppo, quindi si cerca la propria pubkey fra tutti invece
        // di leggere il primo.
        val recipients = tags.filter { it.firstOrNull() == "p" }.mapNotNull { it.getOrNull(1) }
        if (selfPubkey !in recipients) throw InvalidSignal("evento non indirizzato a noi")

        val content = inner.content

        return when (inner.kind) {
            KIND_OFFER -> {
                val type = CallType.fromWire(tagValue(tags, "call-type"))
                    ?: throw InvalidSignal("offer: call-type assente o non valido")
                CallSignal(inner.kind, callId, inner.pubkey, selfPubkey, inner.createdAt,
                    callType = type, sdp = requireSdp(content, "offer"), eventId = inner.id)
            }
            KIND_ANSWER -> CallSignal(inner.kind, callId, inner.pubkey, selfPubkey, inner.createdAt,
                sdp = requireSdp(content, "answer"), eventId = inner.id)
            KIND_RENEGOTIATE -> CallSignal(inner.kind, callId, inner.pubkey, selfPubkey, inner.createdAt,
                sdp = requireSdp(content, "renegotiate"), eventId = inner.id)
            KIND_CANDIDATE -> CallSignal(inner.kind, callId, inner.pubkey, selfPubkey, inner.createdAt,
                candidate = parseCandidate(content), eventId = inner.id)
            // hangup e reject: content vuoto per spec; se il peer ci mette
            // qualcosa lo si ignora.
            else -> CallSignal(inner.kind, callId, inner.pubkey, selfPubkey, inner.createdAt, eventId = inner.id)
        }
    }
}
