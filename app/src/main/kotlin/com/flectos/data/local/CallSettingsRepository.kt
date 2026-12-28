package com.flectos.data.local

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.flectos.domain.crypto.KeystoreSecretCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Da chi si accettano le chiamate.
 *
 * Non esiste un valore "nessuno": quello è già spegnere le chiamate, e due
 * interruttori per lo stesso stato mentono all'utente.
 */
enum class CallsAllowFrom { EVERYONE, CONTACTS }

internal val Context.legacyCallSettingsDataStore: DataStore<Preferences>
    by preferencesDataStore(name = CallSettingsRepository.LEGACY_STORE_NAME)

/**
 * Preferenze delle chiamate. Gemelle delle voci in `settingsStore.ts` sul web, e
 * i DEFAULT devono restare identici: sono scelte di privacy, e un utente che
 * accende le chiamate sul web e poi installa l'app deve trovare la stessa
 * esposizione, non una diversa.
 */
data class CallSettings(
    val callsEnabled: Boolean = false,
    val videoCallsEnabled: Boolean = false,
    val allowFrom: CallsAllowFrom = CallsAllowFrom.CONTACTS,
    /** Nascondi sempre il proprio indirizzo, anche ai contatti. */
    val forceRelay: Boolean = false,
    /** Relay automatico verso chi non è in rubrica. */
    val relayStrangers: Boolean = true,
    /** Override TURN self-hosted / di terzi (parita' web turnOverrideStore). */
    val turnUrl: String = "",
    val turnUsername: String = "",
    val turnCredential: String = "",
)

/**
 * Persistenza cifrata via [SecurePreferences] (AES-256-GCM su AndroidKeyStore, PRIV-11):
 * protegge anche le credenziali TURN personalizzate. Eventuali dati legacy in
 * `files/datastore/flectos_calls.preferences_pb` vengono migrati una tantum ed
 * eliminati solo dopo il `commit()` cifrato.
 */
@Singleton
class CallSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
) {
    private val secure = SecurePreferences(context, PREFS_NAME_ENC, keystoreCrypto)
    private val mutex = Mutex()
    private val _settings = MutableStateFlow(CallSettings())
    @Volatile private var loaded = false

    val settings: Flow<CallSettings> = flow {
        ensureLoaded()
        emitAll(_settings)
    }

    /** Lettura una-tantum: serve mentre squilla, dove un Flow non aiuta. */
    suspend fun current(): CallSettings {
        ensureLoaded()
        return _settings.value
    }

    private suspend fun ensureLoaded() {
        if (loaded) return
        mutex.withLock {
            if (loaded) return
            val resolved = withContext(Dispatchers.IO) { loadOrMigrate() }
            _settings.value = resolved
            loaded = true
        }
    }

    private suspend fun loadOrMigrate(): CallSettings {
        val existing = secure.getString(PAYLOAD_KEY, null)
        if (existing != null) {
            if (legacyDataStoreFile(context).exists()) {
                deleteLegacyDataStoreFiles(context)
            }
            return runCatching { fromJson(JSONObject(existing)) }.getOrDefault(CallSettings())
        }
        val legacyFile = legacyDataStoreFile(context)
        if (!legacyFile.exists()) return CallSettings()
        val migrated = runCatching {
            val p = context.legacyCallSettingsDataStore.data.first()
            CallSettings(
                callsEnabled = p[ENABLED] ?: false,
                videoCallsEnabled = p[VIDEO] ?: false,
                allowFrom = if (p[ALLOW_FROM] == CallsAllowFrom.EVERYONE.name) CallsAllowFrom.EVERYONE else CallsAllowFrom.CONTACTS,
                forceRelay = p[FORCE_RELAY] ?: false,
                relayStrangers = p[RELAY_STRANGERS] ?: true,
                turnUrl = p[TURN_URL].orEmpty(),
                turnUsername = p[TURN_USER].orEmpty(),
                turnCredential = p[TURN_CRED].orEmpty(),
            )
        }.onFailure {
            Log.w(TAG, "Failed to read legacy flectos_calls", it)
        }.getOrDefault(CallSettings())
        val committed = runCatching {
            secure.edit().putString(PAYLOAD_KEY, toJson(migrated).toString()).commit()
        }.getOrDefault(false)
        if (committed) {
            deleteLegacyDataStoreFiles(context)
        }
        return migrated
    }

    private suspend fun mutate(transform: (CallSettings) -> CallSettings) {
        mutex.withLock {
            if (!loaded) {
                val resolved = withContext(Dispatchers.IO) { loadOrMigrate() }
                _settings.value = resolved
                loaded = true
            }
            val next = transform(_settings.value)
            withContext(Dispatchers.IO) {
                secure.edit().putString(PAYLOAD_KEY, toJson(next).toString()).commit()
            }
            _settings.value = next
        }
    }

    /**
     * Spegnere le chiamate spegne anche il video: lasciarlo acceso significa che
     * riaccendendo le chiamate ci si ritrova con la videochiamata abilitata senza
     * averlo chiesto.
     */
    suspend fun setCallsEnabled(v: Boolean) = mutate { cur ->
        cur.copy(callsEnabled = v, videoCallsEnabled = if (!v) false else cur.videoCallsEnabled)
    }

    suspend fun setVideoCallsEnabled(v: Boolean) = mutate { cur ->
        cur.copy(videoCallsEnabled = v)
    }

    suspend fun setAllowFrom(v: CallsAllowFrom) = mutate { cur ->
        cur.copy(allowFrom = v)
    }

    /**
     * "Sempre relay" comprende per definizione gli sconosciuti: accendendolo si
     * accende anche l'altro, così i due interruttori non possono raccontare cose
     * diverse. Spegnendolo, la scelta sugli sconosciuti resta com'era.
     */
    suspend fun setForceRelay(v: Boolean) = mutate { cur ->
        cur.copy(forceRelay = v, relayStrangers = if (v) true else cur.relayStrangers)
    }

    suspend fun setRelayStrangers(v: Boolean) = mutate { cur ->
        cur.copy(relayStrangers = v)
    }

    /** Salva (o rimuove se url vuoto) il server TURN personalizzato dell'utente. */
    suspend fun setTurnOverride(url: String, username: String, credential: String) = mutate { cur ->
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) {
            cur.copy(turnUrl = "", turnUsername = "", turnCredential = "")
        } else {
            cur.copy(
                turnUrl = cleanUrl,
                turnUsername = username.trim(),
                turnCredential = credential.trim(),
            )
        }
    }

    companion object {
        private const val TAG = "CallSettingsRepo"
        internal const val PREFS_NAME_ENC = "flectos_calls_enc"
        internal const val LEGACY_STORE_NAME = "flectos_calls"
        internal const val PAYLOAD_KEY = "payload"

        private val ENABLED = booleanPreferencesKey("calls_enabled")
        private val VIDEO = booleanPreferencesKey("video_calls_enabled")
        private val ALLOW_FROM = stringPreferencesKey("calls_allow_from")
        private val FORCE_RELAY = booleanPreferencesKey("calls_force_relay")
        private val RELAY_STRANGERS = booleanPreferencesKey("calls_relay_strangers")
        private val TURN_URL = stringPreferencesKey("calls_turn_url")
        private val TURN_USER = stringPreferencesKey("calls_turn_username")
        private val TURN_CRED = stringPreferencesKey("calls_turn_credential")

        internal fun legacyDataStoreFile(context: Context): File =
            File(context.filesDir, "datastore/$LEGACY_STORE_NAME.preferences_pb")

        internal fun deleteLegacyDataStoreFiles(context: Context) {
            val dir = File(context.filesDir, "datastore")
            dir.listFiles { _, name -> name.startsWith("$LEGACY_STORE_NAME.preferences_pb") }
                ?.forEach { runCatching { it.delete() } }
        }

        private fun toJson(s: CallSettings): JSONObject = JSONObject().apply {
            put("calls_enabled", s.callsEnabled)
            put("video_calls_enabled", s.videoCallsEnabled)
            put("calls_allow_from", s.allowFrom.name)
            put("calls_force_relay", s.forceRelay)
            put("calls_relay_strangers", s.relayStrangers)
            put("calls_turn_url", s.turnUrl)
            put("calls_turn_username", s.turnUsername)
            put("calls_turn_credential", s.turnCredential)
        }

        private fun fromJson(j: JSONObject): CallSettings = CallSettings(
            callsEnabled = j.optBoolean("calls_enabled", false),
            videoCallsEnabled = j.optBoolean("video_calls_enabled", false),
            allowFrom = if (j.optString("calls_allow_from") == CallsAllowFrom.EVERYONE.name) {
                CallsAllowFrom.EVERYONE
            } else {
                CallsAllowFrom.CONTACTS
            },
            forceRelay = j.optBoolean("calls_force_relay", false),
            relayStrangers = j.optBoolean("calls_relay_strangers", true),
            turnUrl = j.optString("calls_turn_url", ""),
            turnUsername = j.optString("calls_turn_username", ""),
            turnCredential = j.optString("calls_turn_credential", ""),
        )
    }
}
