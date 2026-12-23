package com.flectos.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Da chi si accettano le chiamate.
 *
 * Non esiste un valore "nessuno": quello è già spegnere le chiamate, e due
 * interruttori per lo stesso stato mentono all'utente.
 */
enum class CallsAllowFrom { EVERYONE, CONTACTS }

private val Context.callSettingsDataStore: DataStore<Preferences>
    by preferencesDataStore(name = "flectos_calls")

/**
 * Preferenze delle chiamate. Gemelle delle voci in `settingsStore.ts` sul web, e
 * i DEFAULT devono restare identici: sono scelte di privacy, e un utente che
 * accende le chiamate sul web e poi installa l'app deve trovare la stessa
 * esposizione, non una diversa.
 *
 * Perché sono questi:
 *
 * - chiamate SPENTE. Non è prudenza, è privacy: finché è spento nessuno può far
 *   squillare il device, e quindi nessuno può usare una chiamata come sonda di
 *   presenza. Gli offer entranti vengono ignorati senza nemmeno un rifiuto — un
 *   rifiuto confermerebbe che sei online.
 * - video SPENTO e subordinato alle chiamate: spegnere le chiamate spegne anche
 *   il video, o riaccendendole ci si ritroverebbe con una videochiamata
 *   abilitata senza averlo chiesto.
 * - solo dai CONTATTI. Con le chiamate accese, chiunque conosca la tua pubkey
 *   potrebbe altrimenti farti squillare e capire dalla risposta se sei online.
 * - relay verso gli sconosciuti ACCESO. Difende dall'errore che non si può
 *   correggere: un indirizzo IP, una volta uscito, è uscito, e ricordarsi di
 *   accendere il toggle PRIMA di chiamare uno sconosciuto non è un'aspettativa
 *   ragionevole. Spegnibile, e non ha mai il potere di impedire una chiamata:
 *   senza un TURN disponibile si parte comunque in diretta.
 * - "sempre relay" SPENTO: costa latenza e fa passare tutto dal TURN.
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

@Singleton
class CallSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    val settings: Flow<CallSettings> = context.callSettingsDataStore.data.map { p ->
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
    }

    /** Lettura una-tantum: serve mentre squilla, dove un Flow non aiuta. */
    suspend fun current(): CallSettings = settings.first()

    /**
     * Spegnere le chiamate spegne anche il video: lasciarlo acceso significa che
     * riaccendendo le chiamate ci si ritrova con la videochiamata abilitata senza
     * averlo chiesto.
     */
    suspend fun setCallsEnabled(v: Boolean) {
        context.callSettingsDataStore.edit {
            it[ENABLED] = v
            if (!v) it[VIDEO] = false
        }
    }

    suspend fun setVideoCallsEnabled(v: Boolean) {
        context.callSettingsDataStore.edit { it[VIDEO] = v }
    }

    suspend fun setAllowFrom(v: CallsAllowFrom) {
        context.callSettingsDataStore.edit { it[ALLOW_FROM] = v.name }
    }

    /**
     * "Sempre relay" comprende per definizione gli sconosciuti: accendendolo si
     * accende anche l'altro, così i due interruttori non possono raccontare cose
     * diverse. Spegnendolo, la scelta sugli sconosciuti resta com'era.
     */
    suspend fun setForceRelay(v: Boolean) {
        context.callSettingsDataStore.edit {
            it[FORCE_RELAY] = v
            if (v) it[RELAY_STRANGERS] = true
        }
    }

    suspend fun setRelayStrangers(v: Boolean) {
        context.callSettingsDataStore.edit { it[RELAY_STRANGERS] = v }
    }

    /** Salva (o rimuove se url vuoto) il server TURN personalizzato dell'utente. */
    suspend fun setTurnOverride(url: String, username: String, credential: String) {
        val cleanUrl = url.trim()
        context.callSettingsDataStore.edit {
            if (cleanUrl.isEmpty()) {
                it.remove(TURN_URL)
                it.remove(TURN_USER)
                it.remove(TURN_CRED)
            } else {
                it[TURN_URL] = cleanUrl
                it[TURN_USER] = username.trim()
                it[TURN_CRED] = credential.trim()
            }
        }
    }

    private companion object {
        val ENABLED = booleanPreferencesKey("calls_enabled")
        val VIDEO = booleanPreferencesKey("video_calls_enabled")
        val ALLOW_FROM = stringPreferencesKey("calls_allow_from")
        val FORCE_RELAY = booleanPreferencesKey("calls_force_relay")
        val RELAY_STRANGERS = booleanPreferencesKey("calls_relay_strangers")
        val TURN_URL = stringPreferencesKey("calls_turn_url")
        val TURN_USER = stringPreferencesKey("calls_turn_username")
        val TURN_CRED = stringPreferencesKey("calls_turn_credential")
    }
}
