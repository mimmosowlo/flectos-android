package com.flectos.domain.calls

import com.flectos.domain.crypto.AmberSignerManager
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.crypto.Nip44
import com.flectos.domain.crypto.Nip46SignerManager
import com.flectos.domain.model.NostrEvent
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gift wrap EPHEMERAL kind:21059 per il signaling delle chiamate (NIP-AC).
 * Gemello di `src/lib/calls/ephemeralWrap.ts` sul web.
 *
 * Differenze rispetto a [Nip17] — sono tre, e sono il motivo per cui questa
 * classe esiste invece di riusare createGiftWraps:
 *
 * 1. NESSUN seal kind:13. NIP-AC dice: firma l'evento di signaling con la
 *    chiave del mittente, poi wrappalo in un 21059 cifrato NIP-44 con chiave
 *    effimera. Un solo strato. L'identità del mittente sta nella firma
 *    dell'evento interno, non in un seal.
 * 2. kind del wrap 21059 (ephemeral), non 1059. I relay non lo conservano: o
 *    arriva a una subscription viva, o è perso. Voluto — con l'eccezione
 *    dell'inbox relay, che lo tiene poco più di un minuto per far squillare
 *    dopo un risveglio da push.
 * 3. createdAt = ADESSO, non randomizzato all'indietro. Vedi la nota sotto.
 *
 * Effetto collaterale positivo del punto 1: con Amber e NIP-46 serve UNA sola
 * operazione col signer per evento (la firma), non due. Durante la raccolta ICE
 * — decine di eventi in pochi secondi — la differenza fra uno e due round-trip
 * verso un signer esterno è la differenza fra una chiamata che si aggancia e una
 * che va in timeout.
 */
@Singleton
class EphemeralWrap @Inject constructor(
    private val nip44: Nip44,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val amber: AmberSignerManager,
    private val nip46: Nip46SignerManager
) {

    // Stesso fix S58 di Nip17, qui obbligatorio: un SDP ha un '=' su ogni riga,
    // e con l'HTML-escaping l'id divergerebbe su OGNI evento di signaling.
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    companion object {
        const val WRAP_KIND = 21059

        /**
         * Finestra di validità dell'evento INTERNO. Un offer di dieci minuti fa
         * non deve far squillare niente: gli ephemeral non si recuperano, quindi
         * un evento vecchio o è un replay o è un orologio sballato. 60s copre lo
         * skew normale fra dispositivi.
         */
        const val SIGNAL_MAX_AGE_SEC = 60L

        /**
         * Tolleranza sul createdAt del WRAP, in LETTURA.
         *
         * NIP-59 randomizza il created_at del gift wrap fino a 2 giorni nel
         * passato. Noi non lo facciamo (vedi sotto), ma un altro client conforme
         * alla lettera sì: la subscription deve usare `since = adesso - questo`,
         * altrimenti il relay scarterebbe i suoi wrap e la chiamata non
         * squillerebbe mai.
         */
        const val WRAP_BACKDATE_TOLERANCE_SEC = 2L * 24 * 60 * 60

        /** Cap difensivo: un wrap con dentro un SDP sta sotto i 16 KB. */
        const val MAX_WRAP_BYTES = 128 * 1024
    }

    // createdAt: perché adesso e non la randomizzazione NIP-59.
    //
    // La ragione è la consegna: la subscription del ricevente ha un `since`, e
    // ogni relay applica i filtri anche agli eventi live. Un wrap datato -37h
    // contro `since: adesso` viene scartato dal relay — la chiamata non squilla
    // mai. E il beneficio privacy qui non c'è: un ephemeral esiste solo mentre
    // sei connesso al relay, quindi il relay sa già che sei online.
    //
    // Asimmetria voluta: SCRIVIAMO con createdAt = adesso, LEGGIAMO tollerando i
    // backdate. La validità temporale vera si controlla sull'evento INTERNO.

    class InvalidWrap(message: String) : IllegalArgumentException(message)

    private fun nowSec(): Long = System.currentTimeMillis() / 1000

    /**
     * Firma l'evento di signaling e lo wrappa in un kind:21059 per
     * [recipientPubkeyHex].
     *
     * La cifratura del wrap usa una chiave effimera monouso generata QUI: non
     * passa dal signer, quindi con Amber/NIP-46 il costo è una sola operazione
     * esterna (la firma dell'evento interno).
     */
    suspend fun createWrap(template: NipAC.Template, recipientPubkeyHex: String): NostrEvent {
        val inner = signInner(template)

        val ephemeral = nip17.newEphemeralKeypair()
        val ephemeralPriv = ephemeral.privateKeyHex ?: error("Chiave effimera senza parte privata")
        val content = nip44.encrypt(gson.toJson(inner), ephemeralPriv, recipientPubkeyHex)

        val wrap = NostrEvent(
            id = "",
            pubkey = ephemeral.publicKeyHex,
            createdAt = nowSec(),
            kind = WRAP_KIND,
            tags = listOf(listOf("p", recipientPubkeyHex)),
            content = content,
            sig = ""
        )
        val withId = wrap.copy(id = nip17.eventIdOf(wrap))
        return withId.copy(sig = nip17.signWith(withId, ephemeralPriv))
    }

    /**
     * Decifra un kind:21059 e restituisce l'evento di signaling interno,
     * verificato.
     *
     * Lancia su qualunque anomalia. Il chiamante deve trattarlo come "ignora
     * questo evento": chiunque conosca la nostra pubkey può spedirci un wrap, e
     * un wrap malformato è la norma, non un guasto da mostrare all'utente.
     */
    suspend fun unwrap(wrap: NostrEvent): NostrEvent {
        if (wrap.kind != WRAP_KIND) throw InvalidWrap("wrap: kind ${wrap.kind}, atteso $WRAP_KIND")
        if (wrap.content.length > MAX_WRAP_BYTES) throw InvalidWrap("wrap: oltre $MAX_WRAP_BYTES byte")

        val innerJson = decryptWrap(wrap)

        val parsed: NostrEvent? = try {
            gson.fromJson(innerJson, NostrEvent::class.java)
        } catch (e: Exception) {
            throw InvalidWrap("wrap: contenuto decifrato non è JSON")
        }
        val inner = parsed ?: throw InvalidWrap("wrap: contenuto decifrato vuoto")

        if (!NipAC.isSignalKind(inner.kind)) {
            throw InvalidWrap("wrap: evento interno di kind ${inner.kind}, non è signaling")
        }

        // Verifica COMPLETA (id ricalcolato + firma), non la sola firma
        // sull'id dichiarato: senza il seal, l'evento interno sta in chiaro
        // dentro un wrap che chiunque può costruire. Vedi Nip17.verifyEventFully.
        if (!nip17.verifyEventFully(inner)) {
            throw InvalidWrap("wrap: evento interno con id o firma non validi")
        }

        val age = nowSec() - inner.createdAt
        if (age > SIGNAL_MAX_AGE_SEC) throw InvalidWrap("wrap: evento interno vecchio di ${age}s")
        if (age < -SIGNAL_MAX_AGE_SEC) throw InvalidWrap("wrap: evento interno datato nel futuro")

        return inner
    }

    // ── Instradamento per metodo di login ────────────────────────────────────

    private suspend fun signInner(template: NipAC.Template): NostrEvent {
        val pubHex = keyManager.getPublicKeyHex() ?: error("Nessuna pubkey")
        val unsigned = NostrEvent("", pubHex, template.createdAt, template.kind, template.tags, template.content, "")
        return when {
            keyManager.isAmberLogin() ->
                gson.fromJson(amber.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            keyManager.isNip46Login() ->
                gson.fromJson(nip46.signEvent(gson.toJson(unsigned)), NostrEvent::class.java)
            else -> {
                val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
                val withId = unsigned.copy(id = nip17.eventIdOf(unsigned))
                withId.copy(sig = nip17.signWith(withId, priv))
            }
        }
    }

    private suspend fun decryptWrap(wrap: NostrEvent): String = when {
        keyManager.isAmberLogin() -> amber.nip44Decrypt(wrap.content, wrap.pubkey)
        keyManager.isNip46Login() -> nip46.nip44Decrypt(wrap.content, wrap.pubkey)
        else -> {
            val priv = keyManager.getPrivateKeyHex() ?: error("Nessuna chiave privata")
            nip44.decrypt(wrap.content, priv, wrap.pubkey)
        }
    }
}
