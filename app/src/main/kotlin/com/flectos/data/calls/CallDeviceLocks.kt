package com.flectos.data.calls

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tiene sveglio il dispositivo per la durata di una chiamata.
 *
 * ── Perché non basta il foreground service ──────────────────────────────────
 *
 * Il servizio in foreground impedisce al SISTEMA di sospendere il processo, ed è
 * la difesa strutturale che una web app non ha: è per questo che lo stesso guasto
 * (microfono che cade a schermo spento) sul web si aggira tenendo acceso lo
 * schermo, mentre qui si risolve lasciandolo spegnere.
 *
 * Non impedisce però che il SoC vada in sospensione profonda e che la scheda
 * Wi-Fi entri in risparmio energetico: con lo schermo spento e il telefono
 * fermo, i pacchetti RTP possono accumulare ritardo o fermarsi, e la chiamata si
 * sente a scatti. È il motivo per cui ogni client VoIP tiene questi due lock:
 * senza, la chiamata "funziona" ma non è affidabile, e il difetto si manifesta
 * solo in certe condizioni — il tipo di guasto che non si riesce a riprodurre.
 *
 * ── Cosa NON si prende ──────────────────────────────────────────────────────
 *
 * Nessun lock sullo SCHERMO. `PARTIAL_WAKE_LOCK` tiene sveglia la CPU e lascia
 * spegnere il display, che è esattamente ciò che deve succedere in una chiamata
 * vocale: sui telefoni la gente parla con lo schermo spento, e un lock sullo
 * schermo consumerebbe la batteria per un problema che qui non esiste.
 *
 * Il rilascio è SEMPRE responsabilità di chi chiama `acquire`: un lock
 * dimenticato non si nota (nessuna spia dice "CPU bloccata") e consuma la
 * batteria di chi lo lascia in giro.
 */
@Singleton
class CallDeviceLocks @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private var sveglia: PowerManager.WakeLock? = null
    private var prossimita: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    /** Vero se il lock della CPU è preso adesso. Per i test e per la diagnosi. */
    val attivo: Boolean get() = sveglia?.isHeld == true

    /** Vero se il lock di prossimità (schermo spento all'orecchio) è preso adesso. */
    val prossimitaAttiva: Boolean get() = prossimita?.isHeld == true

    /**
     * Prende i lock. Idempotente: due chiamate consecutive non ne prendono due.
     *
     * `setReferenceCounted(false)` è deliberato. Con il conteggio attivo, un
     * `release()` in più di un `acquire()` non sbloccherebbe mai e la batteria
     * resterebbe impegnata fino al riavvio; con il conteggio spento il primo
     * `release()` libera, che è il comportamento che si vuole per una risorsa
     * legata alla vita di una chiamata.
     *
     * SENZA TIMEOUT, ed è una scelta. L'avviso di lint («provide a timeout»)
     * protegge dal caso classico: un lock dimenticato da un processo ancora vivo.
     * Qui il lock vive quanto il servizio, che lo rilascia SEMPRE in `onDestroy`,
     * e se il processo muore il sistema rilascia i suoi wake lock — la rete di
     * sicurezza c'è. Un timeout, invece, avrebbe un modo di fallire peggiore:
     * scadrebbe a metà di una telefonata lunga, lasciando la CPU libera di
     * sospendersi proprio durante la conversazione, cioè esattamente il guasto
     * che questa classe esiste per evitare. Sarebbe un rimedio che si manifesta
     * come il male.
     */
    @SuppressLint("WakelockTimeout")
    fun acquire() {
        if (attivo) return
        try {
            val pm = context.getSystemService(PowerManager::class.java)
            sveglia = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            // Un rifiuto del sistema non deve far cadere la chiamata: si rinuncia
            // all'affidabilità in background, non alla conversazione.
            Log.w(TAG, "wake lock non concesso: ${e.message}")
        }

        try {
            val wm = context.applicationContext.getSystemService(WifiManager::class.java)
            wifi = wm?.createWifiLock(modoWifiLock(Build.VERSION.SDK_INT), TAG)?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "wifi lock non concesso: ${e.message}")
        }
    }

    /**
     * Attiva o disattiva il lock di prossimità (`PROXIMITY_SCREEN_OFF_WAKE_LOCK`).
     *
     * Va tenuto acceso SOLO durante una chiamata vocale in auricolare (niente
     * video, niente vivavoce o cuffie): quando il telefono si avvicina
     * all'orecchio il sensore spegne lo schermo evitando tocchi accidentali con
     * la guancia su Muto o Riaggancia.
     */
    @SuppressLint("WakelockTimeout", "Wakelock")
    fun setProximityEnabled(enabled: Boolean) {
        if (enabled) {
            if (prossimitaAttiva) return
            try {
                val pm = context.getSystemService(PowerManager::class.java) ?: return
                if (!pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
                prossimita = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, PROXIMITY_TAG)?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (e: Exception) {
                Log.w(TAG, "proximity lock non concesso: ${e.message}")
            }
        } else {
            runCatching {
                prossimita?.takeIf { it.isHeld }?.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
            }
            prossimita = null
        }
    }

    /** Rilascia i lock. Chiamabile più volte senza danno. */
    fun release() {
        setProximityEnabled(false)
        runCatching { wifi?.takeIf { it.isHeld }?.release() }
        wifi = null
        runCatching { sveglia?.takeIf { it.isHeld }?.release() }
        sveglia = null
    }

    companion object {
        private const val TAG = "flectos:call"
        private const val PROXIMITY_TAG = "flectos:call-proximity"

        /**
         * Il modo del WifiLock per questa versione di Android.
         *
         * `WIFI_MODE_FULL_LOW_LATENCY` esiste da Android 10 ed è quello pensato
         * per voce e video in tempo reale: tiene la radio sveglia senza il
         * risparmio energetico che aggiunge jitter. Sotto si ripiega sul modo
         * "high performance", che fa la stessa cosa con un nome vecchio.
         *
         * Funzione pura e separata perché è una decisione, non una chiamata: il
         * modo sbagliato non si vede in un test di fumo, si sente come una
         * chiamata che va a scatti.
         *
         * `InlinedApi`: la costante è nota al compilatore, quindi il suo valore è
         * scritto nel bytecode e leggerla su Android 9 non esegue nulla di
         * inesistente. Il controllo a runtime sceglie comunque il modo giusto.
         */
        @SuppressLint("InlinedApi")
        fun modoWifiLock(sdk: Int): Int = if (sdk >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
    }
}
