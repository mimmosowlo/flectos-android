package com.flectos.data.local

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.flectos.data.repository.AccountsRepository
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.KeystoreSecretCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ReadStatus"

internal val Context.readStatusDataStore: DataStore<Preferences>
        by preferencesDataStore(name = "flectos_read_status")

/**
 * Persiste l'epoch (secondi) dell'ultima volta che l'utente ha aperto ogni
 * conversazione. Usato da ConversationViewModel per calcolare i messaggi
 * non letti e da ChatViewModel per aggiornare il timestamp all'apertura.
 *
 * Le chiavi sono isolate per `pubkey` attiva così lo switch multi-account non
 * espone il grafo sociale dell'altro account e non azzera i badge «già letto»
 * degli account salvati ([PRIV-08]). Le vecchie chiavi globali vengono lette
 * una sola volta (e migrate alla prima scrittura) solo per l'account legacy.
 */
@Singleton
class ReadStatusRepository internal constructor(
    private val context: Context,
    private val keystoreCrypto: KeystoreSecretCrypto,
    private val ownerProvider: () -> String?,
    private val canInheritLegacy: (String) -> Boolean,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        keystoreCrypto: KeystoreSecretCrypto,
        keyManager: KeyManager,
        accountsRepository: AccountsRepository,
    ) : this(
        context = context,
        keystoreCrypto = keystoreCrypto,
        ownerProvider = { keyManager.getPublicKeyHex()?.lowercase() },
        canInheritLegacy = { owner ->
            val acc = accountsRepository.get(owner)
            acc?.dbName == AccountsRepository.LEGACY_DB_NAME ||
                (acc == null && accountsRepository.count() <= 1)
        },
    )

    companion object {
        private val LEGACY_KEY = stringPreferencesKey("read_timestamps")
        private val LEGACY_CALLS_TAB_SEEN_KEY = stringPreferencesKey("calls_tab_seen_at")
        /** Marcatore del formato cifrato: distingue i valori nuovi dai vecchi in chiaro. */
        private const val ENC_PREFIX = "enc:"

        private fun readKeyFor(owner: String) = stringPreferencesKey("read_timestamps_${owner.lowercase()}")
        private fun callsSeenKeyFor(owner: String) = stringPreferencesKey("calls_tab_seen_at_${owner.lowercase()}")
    }

    private fun rawForOwner(
        prefs: Preferences,
        scopedKey: Preferences.Key<String>,
        legacyKey: Preferences.Key<String>,
        owner: String,
    ): String? = prefs[scopedKey] ?: if (canInheritLegacy(owner)) prefs[legacyKey] else null

    private fun parse(raw: String?): Map<String, Long> {
        val testo = decodifica(raw) ?: return emptyMap()
        if (testo.isBlank()) return emptyMap()
        return testo.split('|').mapNotNull { entry ->
            val idx = entry.indexOf(':')
            if (idx > 0) entry.substring(0, idx) to (entry.substring(idx + 1).toLongOrNull() ?: 0L)
            else null
        }.toMap()
    }

    /**
     * Legge il valore memorizzato. Con il prefisso `enc:` decifra; senza, è un
     * valore scritto da una versione precedente e va letto così com'è —
     * verrà riscritto cifrato al primo `markAsRead`.
     */
    private fun decodifica(raw: String?): String? {
        if (raw == null) return null
        if (!raw.startsWith(ENC_PREFIX)) return raw
        return runCatching {
            String(keystoreCrypto.decrypt(Base64.decode(raw.removePrefix(ENC_PREFIX), Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrElse {
            // Chiave Keystore invalidata o blob corrotto: si perdono i timestamp
            // di lettura, cioè al più qualche badge "non letto" di troppo. Meglio
            // che propagare un errore nel flusso della UI.
            Log.w(TAG, "Timestamp di lettura non decifrabili, riparto da zero: ${it.message}")
            null
        }
    }

    private fun serialize(map: Map<String, Long>): String {
        val testo = map.entries.joinToString("|") { "${it.key}:${it.value}" }
        return ENC_PREFIX + Base64.encodeToString(
            keystoreCrypto.encrypt(testo.toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP,
        )
    }

    fun getAllLastRead(): Flow<Map<String, Long>> =
        context.readStatusDataStore.data.map { prefs ->
            val owner = ownerProvider() ?: return@map emptyMap()
            parse(rawForOwner(prefs, readKeyFor(owner), LEGACY_KEY, owner))
        }

    fun observeCallsTabSeenAt(): Flow<Long> =
        context.readStatusDataStore.data.map { prefs ->
            val owner = ownerProvider() ?: return@map 0L
            decodifica(rawForOwner(prefs, callsSeenKeyFor(owner), LEGACY_CALLS_TAB_SEEN_KEY, owner))?.toLongOrNull() ?: 0L
        }

    suspend fun markCallsTabSeen(timestampSec: Long = System.currentTimeMillis() / 1000L) {
        val owner = ownerProvider() ?: return
        val scopedKey = callsSeenKeyFor(owner)
        val migrateLegacy = canInheritLegacy(owner)
        context.readStatusDataStore.edit { prefs ->
            val prev = decodifica(rawForOwner(prefs, scopedKey, LEGACY_CALLS_TAB_SEEN_KEY, owner))?.toLongOrNull() ?: 0L
            if (timestampSec > prev) {
                prefs[scopedKey] = ENC_PREFIX + Base64.encodeToString(
                    keystoreCrypto.encrypt(timestampSec.toString().toByteArray(Charsets.UTF_8)),
                    Base64.NO_WRAP,
                )
                if (migrateLegacy) prefs.remove(LEGACY_CALLS_TAB_SEEN_KEY)
            }
        }
    }

    suspend fun markAsRead(pubkey: String) {
        markAsReadAt(pubkey, System.currentTimeMillis() / 1000)
    }

    /**
     * Aggiornamento monotono del timestamp di lettura: usato quando arriva sui
     * relay un nostro messaggio inviato da un altro dispositivo (es. Web).
     * Non retrocede mai rispetto a una lettura più recente già registrata.
     */
    suspend fun markAsReadAt(pubkey: String, timestampSec: Long) {
        val owner = ownerProvider() ?: return
        val scopedKey = readKeyFor(owner)
        val migrateLegacy = canInheritLegacy(owner)
        context.readStatusDataStore.edit { prefs ->
            val current = parse(rawForOwner(prefs, scopedKey, LEGACY_KEY, owner)).toMutableMap()
            val prev = current[pubkey] ?: 0L
            if (timestampSec > prev) {
                current[pubkey] = timestampSec
                prefs[scopedKey] = serialize(current)
                if (migrateLegacy) prefs.remove(LEGACY_KEY)
            }
        }
    }

    /**
     * Azzera solo i timestamp di lettura dell'account indicato, lasciando intatti
     * quelli degli altri account presenti sul dispositivo ([PRIV-08]).
     */
    suspend fun clearOwner(pubkeyHex: String) {
        val owner = pubkeyHex.lowercase()
        context.readStatusDataStore.edit { prefs ->
            prefs.remove(readKeyFor(owner))
            prefs.remove(callsSeenKeyFor(owner))
            if (canInheritLegacy(owner)) {
                prefs.remove(LEGACY_KEY)
                prefs.remove(LEGACY_CALLS_TAB_SEEN_KEY)
            }
        }
    }

    /**
     * Azzera TUTTI i timestamp di lettura (logout ultimo account o wipe di recupero).
     */
    suspend fun clear() {
        context.readStatusDataStore.edit { prefs ->
            prefs.clear()
        }
    }
}
