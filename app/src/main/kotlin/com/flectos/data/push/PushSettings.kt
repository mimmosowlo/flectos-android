package com.flectos.data.push

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.flectos.BuildConfig
import com.flectos.data.local.SecurePreferences
import com.flectos.data.repository.AccountsRepository
import com.flectos.domain.crypto.KeystoreSecretCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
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
 * Preferenze push cifrate via [SecurePreferences] (AES-256-GCM su AndroidKeyStore,
 * PRIV-11) e non in DataStore: la modalita' va letta in modo sincrono da
 * [com.flectos.data.remote.NostrWebSocketService.start] e dai receiver, dove non
 * c'e' una coroutine. Un eventuale file legacy in chiaro `flectos_push` viene
 * migrato una tantum e cancellato solo dopo il `commit()` cifrato.
 */
@Singleton
class PushSettings internal constructor(
    private val context: Context,
    private val hasFcm: Boolean = BuildConfig.HAS_FCM,
    private val keystoreCrypto: KeystoreSecretCrypto = KeystoreSecretCrypto(),
) {

    @Inject constructor(
        @ApplicationContext context: Context,
        keystoreCrypto: KeystoreSecretCrypto,
    ) : this(context, BuildConfig.HAS_FCM, keystoreCrypto)

    private val _mode = MutableStateFlow(readMode())
    val mode: StateFlow<PushMode> = _mode.asStateFlow()

    private val _content = MutableStateFlow(readContent())
    val content: StateFlow<NotificationContent> = _content.asStateFlow()

    private val _onboardingPromptCompleted = MutableStateFlow(
        readBoolean(KEY_ONBOARDING_PROMPT_DONE, false)
    )
    val onboardingPromptCompleted: StateFlow<Boolean> = _onboardingPromptCompleted.asStateFlow()

    private val _batteryBannerDismissed = MutableStateFlow(
        readBoolean(KEY_BATTERY_BANNER_DISMISSED, false)
    )
    val batteryBannerDismissed: StateFlow<Boolean> = _batteryBannerDismissed.asStateFlow()

    fun setMode(v: PushMode) {
        update(commit = false) { it.put(KEY_MODE, v.name) }
        _mode.value = v
    }

    fun setContent(v: NotificationContent) {
        update(commit = false) { it.put(KEY_CONTENT, v.name) }
        _content.value = v
    }

    fun markOnboardingPromptCompleted() {
        update(commit = false) { it.put(KEY_ONBOARDING_PROMPT_DONE, true) }
        _onboardingPromptCompleted.value = true
    }

    fun setBatteryBannerDismissed(dismissed: Boolean) {
        update(commit = false) { it.put(KEY_BATTERY_BANNER_DISMISSED, dismissed) }
        _batteryBannerDismissed.value = dismissed
    }

    val pendingMigrationCleanupFrom: PushMode?
        get() = readString(KEY_PENDING_MIGRATION_CLEANUP_FROM)?.let { raw ->
            PushMode.entries.firstOrNull { it.name == raw }
        }

    fun clearPendingMigrationCleanup() {
        update(commit = false) { it.remove(KEY_PENDING_MIGRATION_CLEANUP_FROM) }
    }

    var unifiedPushEndpoint: UnifiedPushEndpoint?
        get() = synchronized(LOCK) {
            val json = loadSnapshotLocked(context, keystoreCrypto)
            val url = json.optStringOrNull(KEY_UP_URL) ?: return null
            val p = json.optStringOrNull(KEY_UP_P256DH) ?: return null
            val a = json.optStringOrNull(KEY_UP_AUTH) ?: return null
            UnifiedPushEndpoint(url, p, a)
        }
        set(v) {
            update(commit = false) {
                if (v == null) {
                    it.remove(KEY_UP_URL)
                    it.remove(KEY_UP_P256DH)
                    it.remove(KEY_UP_AUTH)
                } else {
                    it.put(KEY_UP_URL, v.url)
                    it.put(KEY_UP_P256DH, v.p256dh)
                    it.put(KEY_UP_AUTH, v.auth)
                }
            }
        }

    var registration: PushRegistration?
        get() = synchronized(LOCK) {
            val json = loadSnapshotLocked(context, keystoreCrypto)
            val pk = json.optStringOrNull(KEY_REG_PUBKEY) ?: return null
            val ep = json.optStringOrNull(KEY_REG_ENDPOINT) ?: return null
            PushRegistration(pk, ep, json.optStringOrNull(KEY_REG_FINGERPRINT) ?: "")
        }
        set(v) {
            // commit: dopo il logout il processo puo' morire subito.
            update(commit = true) {
                if (v == null) {
                    it.remove(KEY_REG_PUBKEY)
                    it.remove(KEY_REG_ENDPOINT)
                    it.remove(KEY_REG_FINGERPRINT)
                } else {
                    it.put(KEY_REG_PUBKEY, v.pubkey)
                    it.put(KEY_REG_ENDPOINT, v.endpoint)
                    it.put(KEY_REG_FINGERPRINT, v.fingerprint)
                }
            }
        }

    private fun readString(key: String): String? = synchronized(LOCK) {
        loadSnapshotLocked(context, keystoreCrypto).optStringOrNull(key)
    }

    private fun readBoolean(key: String, default: Boolean): Boolean = synchronized(LOCK) {
        val json = loadSnapshotLocked(context, keystoreCrypto)
        if (json.has(key)) json.optBoolean(key, default) else default
    }

    private fun readMode(): PushMode = parseMode(readString(KEY_MODE), hasFcm)

    private fun readContent(): NotificationContent =
        NotificationContent.entries.firstOrNull { it.name == readString(KEY_CONTENT) }
            ?: NotificationContent.NAME_ONLY

    private fun update(commit: Boolean, mutate: (JSONObject) -> Unit) {
        synchronized(LOCK) {
            val json = loadSnapshotLocked(context, keystoreCrypto)
            mutate(json)
            saveSnapshotLocked(context, keystoreCrypto, json, commit)
        }
    }

    companion object {
        private const val TAG = "PushSettings"
        internal const val FILE_ENC = "flectos_push_enc"
        internal const val LEGACY_FILE = "flectos_push"
        internal const val PAYLOAD_KEY = "payload"
        private const val KEY_MODE = "mode"
        private const val KEY_CONTENT = "content"
        private const val KEY_UP_URL = "up_url"
        private const val KEY_UP_P256DH = "up_p256dh"
        private const val KEY_UP_AUTH = "up_auth"
        private const val KEY_REG_PUBKEY = "reg_pubkey"
        private const val KEY_REG_ENDPOINT = "reg_endpoint"
        private const val KEY_REG_FINGERPRINT = "reg_fingerprint"
        internal const val KEY_MIGRATION_VERSION = "notif_migration_version"
        internal const val KEY_ONBOARDING_PROMPT_DONE = "notif_onboarding_prompt_done"
        internal const val KEY_BATTERY_BANNER_DISMISSED = "battery_banner_dismissed"
        internal const val KEY_PENDING_MIGRATION_CLEANUP_FROM = "notif_migration_cleanup_from"
        internal const val LEGACY_KEYS_PREFS = "flectos_keys_v2"
        internal const val LEGACY_KEY_PUBLIC = "public_key_hex"
        internal const val LEGACY_UI_PREFS = "flectos_ui"
        internal const val LEGACY_BATTERY_OPT_ASKED = "battery_opt_asked"

        private val LOCK = Any()

        private fun secureOf(context: Context, crypto: KeystoreSecretCrypto) =
            SecurePreferences(context, FILE_ENC, crypto)

        private fun legacyPrefsFile(context: Context): File =
            File(File(context.applicationInfo.dataDir, "shared_prefs"), "$LEGACY_FILE.xml")

        private fun JSONObject.optStringOrNull(key: String): String? =
            if (has(key) && !isNull(key)) optString(key) else null

        private fun readLegacySnapshot(context: Context): JSONObject? {
            val legacy = context.getSharedPreferences(LEGACY_FILE, Context.MODE_PRIVATE)
            if (legacy.all.isEmpty()) return null
            val out = JSONObject()
            listOf(
                KEY_MODE,
                KEY_CONTENT,
                KEY_UP_URL,
                KEY_UP_P256DH,
                KEY_UP_AUTH,
                KEY_REG_PUBKEY,
                KEY_REG_ENDPOINT,
                KEY_REG_FINGERPRINT,
                KEY_PENDING_MIGRATION_CLEANUP_FROM,
            ).forEach { key ->
                legacy.getString(key, null)?.let { out.put(key, it) }
            }
            if (legacy.contains(KEY_MIGRATION_VERSION)) {
                out.put(KEY_MIGRATION_VERSION, legacy.getInt(KEY_MIGRATION_VERSION, 0))
            }
            if (legacy.contains(KEY_ONBOARDING_PROMPT_DONE)) {
                out.put(KEY_ONBOARDING_PROMPT_DONE, legacy.getBoolean(KEY_ONBOARDING_PROMPT_DONE, false))
            }
            if (legacy.contains(KEY_BATTERY_BANNER_DISMISSED)) {
                out.put(KEY_BATTERY_BANNER_DISMISSED, legacy.getBoolean(KEY_BATTERY_BANNER_DISMISSED, false))
            }
            return out
        }

        private fun loadSnapshotLocked(context: Context, crypto: KeystoreSecretCrypto): JSONObject {
            val secure = runCatching { secureOf(context, crypto) }.getOrNull()
                ?: return runCatching { readLegacySnapshot(context) }.getOrNull() ?: JSONObject()
            val existing = runCatching { secure.getString(PAYLOAD_KEY, null) }.getOrNull()
            if (existing != null) {
                if (legacyPrefsFile(context).exists()) {
                    runCatching { context.deleteSharedPreferences(LEGACY_FILE) }
                }
                return runCatching { JSONObject(existing) }.getOrDefault(JSONObject())
            }
            val legacy = runCatching { readLegacySnapshot(context) }.getOrNull() ?: return JSONObject()
            val persisted = runCatching {
                secure.edit().putString(PAYLOAD_KEY, legacy.toString()).commit()
            }.getOrDefault(false)
            if (persisted) {
                runCatching { context.deleteSharedPreferences(LEGACY_FILE) }
            } else {
                Log.w(TAG, "Encrypted migration of flectos_push failed; keeping legacy file")
            }
            return legacy
        }

        @SuppressLint("ApplySharedPref")
        private fun saveSnapshotLocked(
            context: Context,
            crypto: KeystoreSecretCrypto,
            json: JSONObject,
            commit: Boolean,
        ): Boolean {
            return runCatching {
                val editor = secureOf(context, crypto).edit().putString(PAYLOAD_KEY, json.toString())
                if (commit) editor.commit() else {
                    editor.apply()
                    true
                }
            }.onFailure {
                Log.e(TAG, "Encrypted save of flectos_push failed", it)
            }.getOrDefault(false)
        }

        fun defaultMode(hasFcm: Boolean = BuildConfig.HAS_FCM): PushMode =
            NotificationDefaultsPolicy.defaultModeFor(hasFcm)

        /** Un valore sconosciuto o non supportato dal flavor torna al default del flavor. */
        internal fun parseMode(raw: String?, hasFcm: Boolean = BuildConfig.HAS_FCM): PushMode =
            NotificationDefaultsPolicy.parseMode(raw, hasFcm)

        /** Lettura sincrona per chi non ha l'iniezione (metodi statici, receiver). */
        fun modeOf(
            context: Context,
            keystoreCrypto: KeystoreSecretCrypto = KeystoreSecretCrypto(),
        ): PushMode = synchronized(LOCK) {
            val raw = runCatching { loadSnapshotLocked(context, keystoreCrypto).optStringOrNull(KEY_MODE) }.getOrNull()
            parseMode(raw, BuildConfig.HAS_FCM)
        }

        /**
         * Esegue in modo sincrono e atomico la migrazione una tantum verso la modalita'
         * predefinita del flavor, migrando anche eventuali file legacy in chiaro verso
         * `flectos_push_enc` (PRIV-11).
         */
        @SuppressLint("ApplySharedPref")
        fun migrateIfNeeded(
            context: Context,
            hasFcm: Boolean = BuildConfig.HAS_FCM,
            keystoreCrypto: KeystoreSecretCrypto = KeystoreSecretCrypto(),
        ): NotificationDefaultsPolicy.MigrationDecision = synchronized(LOCK) {
            val snapshot = runCatching { loadSnapshotLocked(context, keystoreCrypto) }.getOrDefault(JSONObject())
            val currentVersion = snapshot.optInt(KEY_MIGRATION_VERSION, 0)
            val storedRawMode = snapshot.optStringOrNull(KEY_MODE)
            val hasExistingPushPrefs = snapshot.has(KEY_MODE) ||
                snapshot.has(KEY_CONTENT) ||
                snapshot.has(KEY_UP_URL) ||
                snapshot.has(KEY_REG_PUBKEY)
            val hasExistingKeys = context
                .getSharedPreferences(LEGACY_KEYS_PREFS, Context.MODE_PRIVATE)
                .contains(LEGACY_KEY_PUBLIC)
            val hasExistingBatteryPromptPref = context
                .getSharedPreferences(LEGACY_UI_PREFS, Context.MODE_PRIVATE)
                .contains(LEGACY_BATTERY_OPT_ASKED)
            val hasExistingDatabase = context
                .getDatabasePath(AccountsRepository.LEGACY_DB_NAME)
                .exists()

            val decision = NotificationDefaultsPolicy.decideMigration(
                currentMigrationVersion = currentVersion,
                hasFcm = hasFcm,
                storedRawMode = storedRawMode,
                hasExistingPushPrefs = hasExistingPushPrefs,
                hasExistingKeys = hasExistingKeys,
                hasExistingBatteryPromptPref = hasExistingBatteryPromptPref,
                hasExistingDatabase = hasExistingDatabase,
            )
            if (decision.shouldRun) {
                snapshot.put(KEY_MODE, decision.targetMode.name)
                snapshot.put(KEY_MIGRATION_VERSION, NotificationDefaultsPolicy.CURRENT_MIGRATION_VERSION)
                snapshot.put(KEY_ONBOARDING_PROMPT_DONE, decision.markOnboardingPromptCompleted)
                if (decision.resetBatteryBannerDismissed) {
                    snapshot.put(KEY_BATTERY_BANNER_DISMISSED, false)
                }
                if (decision.cleanupPreviousMode != null) {
                    snapshot.put(KEY_PENDING_MIGRATION_CLEANUP_FROM, decision.cleanupPreviousMode.name)
                } else {
                    snapshot.remove(KEY_PENDING_MIGRATION_CLEANUP_FROM)
                }
                if (saveSnapshotLocked(context, keystoreCrypto, snapshot, commit = true)) {
                    runCatching { context.deleteSharedPreferences(LEGACY_FILE) }
                }
            }
            decision
        }
    }
}
