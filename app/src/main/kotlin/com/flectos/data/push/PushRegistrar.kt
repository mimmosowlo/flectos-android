package com.flectos.data.push

import android.util.Log
import com.flectos.data.local.RelayRepository
import com.flectos.data.remote.SignedHttpTransport
import com.flectos.domain.crypto.KeyManager
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

enum class PushSyncResult {
    /** Registrazione allineata (o niente da registrare). */
    OK,
    /** Google non disponibile su questo telefono o in questa versione. */
    NOT_AVAILABLE,
    /** UnifiedPush scelto, ma il distributore non ha ancora dato un indirizzo. */
    WAITING_DISTRIBUTOR,
    /** Il server non ha ancora le notifiche Google configurate. */
    SERVER_NOT_CONFIGURED,
    /** Rete o server: si riprova al prossimo avvio. */
    FAILED,
}

enum class PushTestResult { SCHEDULED, NOT_REGISTERED, FAILED }

/**
 * Tiene allineato cio' che il server sa di questo dispositivo con la modalita'
 * scelta e l'identita' attiva.
 *
 * Una sola identita' per dispositivo, come sul web: lo stesso token legato a due
 * pubkey direbbe al server che sono la stessa persona. Per questo l'identita'
 * che si lascia (logout, cambio account) va [deregister]ata PRIMA, finche' la
 * sua chiave puo' ancora firmare.
 */
@Singleton
class PushRegistrar @Inject constructor(
    private val settings: PushSettings,
    private val fcm: FcmTokenSource,
    private val http: SignedHttpTransport,
    private val keyManager: KeyManager,
    private val relayRepository: RelayRepository,
) {
    private val mutex = Mutex()

    suspend fun sync(): PushSyncResult = mutex.withLock {
        val pubkey = keyManager.getPublicKeyHex()
        // Modalita' scelta ma non realizzabile: si prosegue con "niente da
        // registrare", cosi' la registrazione di prima (un'altra modalita')
        // viene tolta dal server invece di restare attiva di nascosto.
        var outcome = PushSyncResult.OK
        val desired: Desired? = when (settings.mode.value) {
            PushMode.GOOGLE -> when {
                !fcm.available -> null.also { outcome = PushSyncResult.NOT_AVAILABLE }
                else -> runCatching { fcm.token() }.getOrNull()
                    ?.let { Desired(FCM_PREFIX + it, mapOf("fcm" to mapOf("token" to it))) }
                    ?: null.also { outcome = PushSyncResult.FAILED }
            }
            PushMode.UNIFIED_PUSH -> settings.unifiedPushEndpoint
                ?.let { Desired(it.url, mapOf("subscription" to mapOf("endpoint" to it.url, "keys" to mapOf("p256dh" to it.p256dh, "auth" to it.auth)))) }
                ?: null.also { outcome = PushSyncResult.WAITING_DISTRIBUTOR }
            PushMode.DIRECT, PushMode.OFF -> null
        }
        val relays = pushRelays(relayRepository.relays.first())
        val fingerprint = desired?.let { "${it.endpoint}|${relays.joinToString(",")}" } ?: ""
        val plan = planRegistration(settings.registration, pubkey, desired?.endpoint, fingerprint)

        plan.delete?.let { deleteOnServer(it) }
        if (plan.clear) settings.registration = null
        if (!plan.post || desired == null || pubkey == null) return@withLock outcome

        val body = desired.body + mapOf("relays" to relays, "exclusive" to true)
        try {
            http.post("$BASE/api/push/register", body, JsonObject::class.java) { m, c -> PushHttpException(m, c) }
            settings.registration = PushRegistration(pubkey, desired.endpoint, fingerprint)
            PushSyncResult.OK
        } catch (e: PushHttpException) {
            Log.w(TAG, "registrazione push rifiutata: ${e.code}")
            if (e.code == 503 && settings.mode.value == PushMode.GOOGLE) PushSyncResult.SERVER_NOT_CONFIGURED else PushSyncResult.FAILED
        } catch (e: Exception) {
            Log.w(TAG, "registrazione push fallita: ${e.message}")
            PushSyncResult.FAILED
        }
    }

    /**
     * Toglie dal server la registrazione dell'identita' ATTIVA. Va chiamata
     * prima di lasciarla. Ha un tetto di tempo: un server irraggiungibile non
     * deve bloccare un logout.
     */
    suspend fun deregister() {
        mutex.withLock {
            val reg = settings.registration ?: return@withLock
            if (reg.pubkey == keyManager.getPublicKeyHex()) {
                withTimeoutOrNull(DEREGISTER_TIMEOUT_MS) { deleteOnServer(reg) }
            }
            settings.registration = null
        }
    }

    /** Il token Google non serve piu' a nessuno: lo si butta. */
    suspend fun dropFcmToken() {
        if (fcm.available) runCatching { fcm.delete() }
    }

    /**
     * Richiede al gateway una sveglia push di prova verso questo dispositivo,
     * dopo aver verificato che la registrazione locale sia allineata.
     */
    suspend fun sendTestPush(delaySec: Int = 5): PushTestResult {
        if (sync() != PushSyncResult.OK) return PushTestResult.FAILED
        val reg = settings.registration ?: return PushTestResult.NOT_REGISTERED
        if (reg.pubkey != keyManager.getPublicKeyHex()) return PushTestResult.NOT_REGISTERED
        val body = mapOf("endpoint" to reg.endpoint, "delaySec" to delaySec.coerceIn(0, 10))
        return try {
            http.post("$BASE/api/push/test", body, JsonObject::class.java) { m, c -> PushHttpException(m, c) }
            PushTestResult.SCHEDULED
        } catch (e: PushHttpException) {
            Log.w(TAG, "test push rifiutato: ${e.code}")
            if (e.code == 404) PushTestResult.NOT_REGISTERED else PushTestResult.FAILED
        } catch (e: Exception) {
            Log.w(TAG, "test push fallito: ${e.message}")
            PushTestResult.FAILED
        }
    }

    private suspend fun deleteOnServer(reg: PushRegistration) {
        try {
            http.delete("$BASE/api/push/register", mapOf("endpoint" to reg.endpoint), JsonObject::class.java) { m, c -> PushHttpException(m, c) }
        } catch (e: Exception) {
            // Si dimentica comunque: la riga orfana sul server viene potata al
            // primo invio fallito (token o endpoint non piu' validi).
            Log.w(TAG, "deregistrazione push fallita: ${e.message}")
        }
    }

    private data class Desired(val endpoint: String, val body: Map<String, Any>)

    class PushHttpException(message: String, val code: Int) : Exception(message)

    internal data class Plan(val delete: PushRegistration?, val clear: Boolean, val post: Boolean)

    companion object {
        private const val TAG = "PushRegistrar"
        private const val BASE = "https://flectos.com"
        const val FCM_PREFIX = "fcm:"
        private const val DEREGISTER_TIMEOUT_MS = 4_000L
        /** Lo stesso tetto del server (`MAX_PUSH_RELAYS`): oltre, rifiuta tutto. */
        private const val MAX_RELAYS = 8

        /**
         * Solo relay wss scelti dall'utente. Il server rifiuta l'intera
         * registrazione se un relay non passa i suoi controlli, quindi qui si
         * scarta prima cio' che di sicuro non passerebbe.
         */
        internal fun pushRelays(relays: List<String>): List<String> =
            relays.filter { it.startsWith("wss://") && it.length <= 2048 }.distinct().take(MAX_RELAYS)

        /**
         * Decisione pura. La registrazione vecchia si cancella dal server solo
         * se e' dell'identita' attiva (l'unica che puo' firmare); si dimentica
         * comunque se non corrisponde piu'. Si (ri)registra quando cambia
         * qualcosa, anche solo i relay: il server li usa per sapere dove
         * guardare.
         */
        internal fun planRegistration(current: PushRegistration?, pubkey: String?, desiredEndpoint: String?, fingerprint: String): Plan {
            val stale = current != null && (pubkey == null || current.pubkey != pubkey || current.endpoint != desiredEndpoint)
            val delete = if (stale && current!!.pubkey == pubkey) current else null
            val upToDate = current != null && !stale && current.fingerprint == fingerprint
            val post = pubkey != null && desiredEndpoint != null && !upToDate
            return Plan(delete, stale, post)
        }
    }
}
