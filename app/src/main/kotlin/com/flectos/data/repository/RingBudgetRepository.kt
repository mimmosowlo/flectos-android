package com.flectos.data.repository

import android.content.Context
import android.util.Log
import com.flectos.data.local.SecurePreferences
import com.flectos.domain.calls.RingBudgetPolicy
import com.flectos.domain.calls.StatoSquilli
import com.flectos.domain.crypto.KeystoreSecretCrypto
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "RingBudget"
private const val PREFS_NAME = "flectos_ring_budget"
private const val KEY = "budget"

/** Pubkey ricordate al massimo, per non far crescere il file senza fine. */
private const val MAX_PUBKEY = 200

/**
 * Quante volte una stessa persona può far squillare il telefono.
 *
 * ── Perché esiste ───────────────────────────────────────────────────────────
 *
 * Non c'era alcun limite: bastava richiamare con un `callId` nuovo per far
 * ripartire tutto, all'infinito. E su Android "tutto" è parecchio — suoneria in
 * loop con `USAGE_NOTIFICATION_RINGTONE`, vibrazione ripetuta e una notifica a
 * schermo intero con `IMPORTANCE_HIGH`. Il filtro "solo contatti" non protegge:
 * chi molesta di solito è già in rubrica. Non è un problema crittografico, è
 * molestia, e si risolve con un budget.
 *
 * ── Come ────────────────────────────────────────────────────────────────────
 *
 * Finestra scorrevole per-chiamante: [MAX_SQUILLI] squilli in [FINESTRA_MS].
 * Esaurita, le chiamate di quella pubkey non fanno squillare nulla, e il
 * silenzio RADDOPPIA a ogni esaurimento consecutivo fino a [SILENZIO_MAX_MS].
 * Chi insiste smette di essere efficace in fretta; chi ha davvero bisogno — tre
 * o quattro tentativi e poi si ferma — non incontra mai il limite. Rispondere
 * azzera tutto.
 *
 * ── Perché cifrato ──────────────────────────────────────────────────────────
 *
 * Il contenuto è "chi ti ha chiamato e quando": grafo sociale più orari, la
 * stessa categoria di dati per cui i timestamp di lettura sono stati spostati
 * su storage cifrato. Sta quindi in [SecurePreferences] come gli altri store
 * comparabili, non in un file in chiaro.
 *
 * Gemello di `src/lib/calls/ringBudget.ts` sul web, stessi parametri.
 */
@Singleton
class RingBudgetRepository @Inject constructor(
    @ApplicationContext context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
) {
    private val prefs = SecurePreferences(context, PREFS_NAME, keystoreCrypto)
    private val gson: Gson = GsonBuilder().create()
    private val mapType = object : TypeToken<MutableMap<String, StatoSquilli>>() {}.type

    // Copia in memoria: il file è la persistenza fra un avvio e l'altro, ma un
    // budget che dipende SOLO dal file sparirebbe se la chiave Keystore fosse
    // invalidata — e sparirebbe in silenzio, proprio quando serve.
    private var memoria: MutableMap<String, StatoSquilli>? = null

    @Synchronized
    private fun leggi(): MutableMap<String, StatoSquilli> {
        memoria?.let { return it }
        val caricata = runCatching {
            prefs.getString(KEY)?.let { gson.fromJson<MutableMap<String, StatoSquilli>>(it, mapType) }
        }.getOrNull() ?: mutableMapOf()
        memoria = caricata
        return caricata
    }

    @Synchronized
    private fun scrivi(m: MutableMap<String, StatoSquilli>) {
        memoria = m
        if (m.size > MAX_PUBKEY) {
            // Pota i più vecchi: chi ha chiamato una volta sei mesi fa non serve.
            val daTogliere = m.entries
                .sortedBy { maxOf(it.value.silenzioFinoA, it.value.squilli.maxOrNull() ?: 0L) }
                .take(m.size - MAX_PUBKEY)
                .map { it.key }
            for (k in daTogliere) m.remove(k)
        }
        runCatching { prefs.edit().putString(KEY, gson.toJson(m)).apply() }
            .onFailure { Log.w(TAG, "budget non persistito: ${it.message}") }
    }

    /**
     * Questa chiamata può far squillare?
     *
     * Da invocare UNA volta per offer entrante, prima di far partire la
     * suoneria: consuma il budget. `false` = si ignora in silenzio.
     */
    @Synchronized
    fun consumaSquillo(pubkey: String, ora: Long = System.currentTimeMillis()): Boolean {
        val stato = leggi()
        val esito = RingBudgetPolicy.decidi(stato[pubkey] ?: StatoSquilli(), ora)
        // Si riscrive anche quando si nega: il nuovo stato porta la finestra
        // potata e l'inizio del silenzio. L'unico caso senza modifiche è "già
        // in silenzio", e lì `decidi` restituisce lo stato invariato.
        if (esito.nuovoStato != stato[pubkey]) {
            stato[pubkey] = esito.nuovoStato
            scrivi(stato)
        }
        return esito.consenti
    }

    /**
     * Azzera il budget di una pubkey. Da chiamare quando si RISPONDE: una
     * chiamata accettata dice che quella persona è la benvenuta, e il conto non
     * deve seguirla nella conversazione successiva.
     */
    @Synchronized
    fun azzeraSquilli(pubkey: String) {
        val stato = leggi()
        if (stato.remove(pubkey) != null) scrivi(stato)
    }

    /** Quanto manca alla fine del silenzio (ms), 0 se non è in silenzio. */
    @Synchronized
    fun silenzioResiduo(pubkey: String, ora: Long = System.currentTimeMillis()): Long {
        val v = leggi()[pubkey] ?: return 0
        return if (v.silenzioFinoA > ora) v.silenzioFinoA - ora else 0
    }

    /** Svuota tutto. Usato al logout. */
    @Synchronized
    fun azzeraTutto() {
        memoria = mutableMapOf()
        runCatching { prefs.edit().putString(KEY, "{}").apply() }
    }
}
