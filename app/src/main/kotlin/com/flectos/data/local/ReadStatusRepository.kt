package com.flectos.data.local

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.flectos.domain.crypto.KeystoreSecretCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ReadStatus"

private val Context.readStatusDataStore: DataStore<Preferences>
        by preferencesDataStore(name = "flectos_read_status")

/**
 * Persiste l'epoch (secondi) dell'ultima volta che l'utente ha aperto ogni
 * conversazione. Usato da ConversationViewModel per calcolare i messaggi
 * non letti e da ChatViewModel per aggiornare il timestamp all'apertura.
 *
 * ── Perché è cifrato ────────────────────────────────────────────────────────
 *
 * Il contenuto è `pubkey1:ts1|pubkey2:ts2|…`: cioè CON CHI si parla e QUANDO si
 * è letto l'ultima volta. Il grafo sociale più i tempi di lettura — esattamente
 * i metadati che il resto del prodotto spende molta fatica a non far uscire —
 * stavano in chiaro in un file DataStore, mentre ogni store confrontabile
 * (LeftGroupsRepository, AccountsRepository, ReplaceableSyncStore,
 * DeclinedGroupInvitesStore) passa da SecurePreferences. E `allowBackup="false"`
 * era stato messo proprio per impedire l'estrazione offline.
 *
 * Il blob viaggia cifrato AES-256-GCM sotto la chiave Keystore condivisa; resta
 * su DataStore perché l'API reattiva (`Flow`) serve alla UI e cambiarla
 * significherebbe toccare i ViewModel senza motivo. Un valore vecchio in chiaro
 * viene letto una volta sola e riscritto cifrato alla prima modifica.
 */
@Singleton
class ReadStatusRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val keystoreCrypto: KeystoreSecretCrypto,
) {
    companion object {
        private val KEY = stringPreferencesKey("read_timestamps")
        private val CALLS_TAB_SEEN_KEY = stringPreferencesKey("calls_tab_seen_at")
        /** Marcatore del formato cifrato: distingue i valori nuovi dai vecchi in chiaro. */
        private const val ENC_PREFIX = "enc:"
    }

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
        context.readStatusDataStore.data.map { prefs -> parse(prefs[KEY]) }

    fun observeCallsTabSeenAt(): Flow<Long> =
        context.readStatusDataStore.data.map { prefs ->
            decodifica(prefs[CALLS_TAB_SEEN_KEY])?.toLongOrNull() ?: 0L
        }

    suspend fun markCallsTabSeen(timestampSec: Long = System.currentTimeMillis() / 1000L) {
        context.readStatusDataStore.edit { prefs ->
            val prev = decodifica(prefs[CALLS_TAB_SEEN_KEY])?.toLongOrNull() ?: 0L
            if (timestampSec > prev) {
                prefs[CALLS_TAB_SEEN_KEY] = ENC_PREFIX + Base64.encodeToString(
                    keystoreCrypto.encrypt(timestampSec.toString().toByteArray(Charsets.UTF_8)),
                    Base64.NO_WRAP,
                )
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
        context.readStatusDataStore.edit { prefs ->
            val current = parse(prefs[KEY]).toMutableMap()
            val prev = current[pubkey] ?: 0L
            if (timestampSec > prev) {
                current[pubkey] = timestampSec
                prefs[KEY] = serialize(current)
            }
        }
    }

    /**
     * Azzera i timestamp di lettura. Da chiamare al logout: sono il grafo sociale
     * dell'identità che se ne va, e sopravvivevano a tutto — anche al passaggio a
     * un'altra identità sullo stesso dispositivo.
     */
    suspend fun clear() {
        context.readStatusDataStore.edit { prefs ->
            prefs.remove(KEY)
            prefs.remove(CALLS_TAB_SEEN_KEY)
        }
    }
}
