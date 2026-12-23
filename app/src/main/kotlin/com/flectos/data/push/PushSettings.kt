package com.flectos.data.push

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Come arrivano le notifiche quando l'app non e' aperta.
 *
 *  - DIRECT: il servizio in primo piano tiene aperti i relay (com'era prima).
 *    Nessun terzo coinvolto, ma consuma batteria e da Android 15 il sistema lo
 *    ferma dopo circa sei ore al giorno.
 *  - GOOGLE: il server Flectos manda una sveglia vuota tramite Google (FCM).
 *    Solo nella versione play.
 *  - UNIFIED_PUSH: la stessa sveglia, tramite il distributore scelto
 *    dall'utente (ntfy, Sunup...).
 *  - OFF: nessuna notifica con l'app chiusa.
 *
 * In GOOGLE e UNIFIED_PUSH il server vede il dispositivo e la pubkey, e il
 * servizio di push vede solo "c'e' qualcosa": il messaggio si scarica e si
 * decifra sul telefono.
 */
enum class PushMode {
    DIRECT, GOOGLE, UNIFIED_PUSH, OFF;

    /** Solo la connessione diretta tiene il servizio sempre acceso. */
    val keepsServiceRunning: Boolean get() = this == DIRECT
}

/**
 * Cosa mostra la notifica di un messaggio. Il default e' quello di sempre:
 * il nome, mai il testo.
 */
enum class NotificationContent { NAME_AND_TEXT, NAME_ONLY, NOTHING }

/** Endpoint UnifiedPush ricevuto dal distributore, con le chiavi Web Push. */
data class UnifiedPushEndpoint(val url: String, val p256dh: String, val auth: String)

/** Cosa il server ha registrato per questo dispositivo, l'ultima volta. */
data class PushRegistration(val pubkey: String, val endpoint: String, val fingerprint: String)

/**
 * Preferenze in SharedPreferences e non in DataStore: la modalita' va letta in
 * modo sincrono da [com.flectos.data.remote.NostrWebSocketService.start] e dai
 * receiver, dove non c'e' una coroutine. Non contengono segreti.
 */
@Singleton
class PushSettings internal constructor(private val prefs: SharedPreferences) {

    @Inject constructor(@ApplicationContext context: Context) : this(prefsOf(context))

    private val _mode = MutableStateFlow(readMode())
    val mode: StateFlow<PushMode> = _mode.asStateFlow()

    private val _content = MutableStateFlow(readContent())
    val content: StateFlow<NotificationContent> = _content.asStateFlow()

    fun setMode(v: PushMode) {
        prefs.edit().putString(KEY_MODE, v.name).apply()
        _mode.value = v
    }

    fun setContent(v: NotificationContent) {
        prefs.edit().putString(KEY_CONTENT, v.name).apply()
        _content.value = v
    }

    var unifiedPushEndpoint: UnifiedPushEndpoint?
        get() {
            val url = prefs.getString(KEY_UP_URL, null) ?: return null
            val p = prefs.getString(KEY_UP_P256DH, null) ?: return null
            val a = prefs.getString(KEY_UP_AUTH, null) ?: return null
            return UnifiedPushEndpoint(url, p, a)
        }
        set(v) {
            prefs.edit().apply {
                if (v == null) remove(KEY_UP_URL).remove(KEY_UP_P256DH).remove(KEY_UP_AUTH)
                else putString(KEY_UP_URL, v.url).putString(KEY_UP_P256DH, v.p256dh).putString(KEY_UP_AUTH, v.auth)
            }.apply()
        }

    var registration: PushRegistration?
        get() {
            val pk = prefs.getString(KEY_REG_PUBKEY, null) ?: return null
            val ep = prefs.getString(KEY_REG_ENDPOINT, null) ?: return null
            return PushRegistration(pk, ep, prefs.getString(KEY_REG_FINGERPRINT, null) ?: "")
        }
        @SuppressLint("ApplySharedPref")
        set(v) {
            prefs.edit().apply {
                if (v == null) remove(KEY_REG_PUBKEY).remove(KEY_REG_ENDPOINT).remove(KEY_REG_FINGERPRINT)
                else putString(KEY_REG_PUBKEY, v.pubkey).putString(KEY_REG_ENDPOINT, v.endpoint).putString(KEY_REG_FINGERPRINT, v.fingerprint)
            }.commit() // commit: dopo il logout il processo puo' morire subito
        }

    private fun readMode(): PushMode = parseMode(prefs.getString(KEY_MODE, null))
    private fun readContent(): NotificationContent =
        NotificationContent.entries.firstOrNull { it.name == prefs.getString(KEY_CONTENT, null) } ?: NotificationContent.NAME_ONLY

    companion object {
        private const val FILE = "flectos_push"
        private const val KEY_MODE = "mode"
        private const val KEY_CONTENT = "content"
        private const val KEY_UP_URL = "up_url"
        private const val KEY_UP_P256DH = "up_p256dh"
        private const val KEY_UP_AUTH = "up_auth"
        private const val KEY_REG_PUBKEY = "reg_pubkey"
        private const val KEY_REG_ENDPOINT = "reg_endpoint"
        private const val KEY_REG_FINGERPRINT = "reg_fingerprint"

        private fun prefsOf(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

        /** Un valore sconosciuto (versione futura, file rovinato) torna al comportamento di sempre. */
        internal fun parseMode(raw: String?): PushMode = PushMode.entries.firstOrNull { it.name == raw } ?: PushMode.DIRECT

        /** Lettura sincrona per chi non ha l'iniezione (metodi statici, receiver). */
        fun modeOf(context: Context): PushMode = parseMode(prefsOf(context).getString(KEY_MODE, null))
    }
}
