package com.flectos.data.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "NetworkMonitor"

/**
 * Avvisa quando la connettività predefinita cambia o torna validata (es. ritorno
 * da offline o passaggio Wi-Fi ⇄ 4G/5G).
 *
 * Usa `registerDefaultNetworkCallback` (disponibile da API 24; `minSdk = 26`):
 * a differenza di `registerNetworkCallback`, notifica anche gli handover in cui
 * la rete cellulare era già pronta mentre il Wi-Fi cade, evitando WebSocket
 * half-open appesi fino al timeout TCP.
 *
 * Usa solo ACCESS_NETWORK_STATE (permesso "normal"): nessun accesso al traffico
 * né a dati personali.
 */
@Singleton
class NetworkMonitor @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private var registered = false
    private val listeners = mutableListOf<(Boolean) -> Unit>()
    private var lastNetwork: Network? = null
    private var lastValidated = false
    private var lastNotifyMs = 0L
    private var lastNotifySwitched = false

    /**
     * Registra un'azione da eseguire a ogni ritorno o cambio di rete validata.
     * `networkSwitched == true` indica un handover reale fra due reti diverse
     * (es. Wi-Fi <-> 4G/5G), utile per riciclare eventuali socket half-open.
     */
    @Synchronized
    fun onAvailable(action: (networkSwitched: Boolean) -> Unit) {
        listeners.add(action)
        register()
    }

    private fun notifyListeners(switched: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val snapshot = synchronized(this) {
            // Debounce 1s: durante un handover Android può emettere onAvailable +
            // onCapabilitiesChanged a distanza di pochi millisecondi. Un vero
            // cambio rete (switched=true) non viene pero' mai soppresso da una
            // notifica non-handover recente.
            if (now - lastNotifyMs < 1_000L && !(switched && !lastNotifySwitched)) return
            lastNotifyMs = now
            lastNotifySwitched = switched
            listeners.toList()
        }
        Log.d(TAG, "Connettività disponibile/cambiata (switched=$switched): sveglio le riconnessioni")
        snapshot.forEach { runCatching { it(switched) } }
    }

    @Synchronized
    private fun register() {
        if (registered) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                var switched = false
                val changed = synchronized(this@NetworkMonitor) {
                    val prev = lastNetwork
                    lastNetwork = network
                    val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                    val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                    lastValidated = validated
                    switched = prev != null && prev != network
                    validated && prev != network
                }
                if (changed) notifyListeners(switched)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                var networkSwitched = false
                val becameReady = synchronized(this@NetworkMonitor) {
                    val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    val prev = lastNetwork
                    networkSwitched = prev != null && prev != network
                    val flippedToValidated = validated && !lastValidated
                    lastNetwork = network
                    lastValidated = validated
                    validated && (prev != network || flippedToValidated)
                }
                if (becameReady) notifyListeners(networkSwitched)
            }

            override fun onLost(network: Network) {
                synchronized(this@NetworkMonitor) {
                    if (lastNetwork == network) {
                        lastNetwork = null
                        lastValidated = false
                    }
                }
            }
        }
        // Non fatale: su alcuni dispositivi/ROM la registrazione può fallire. In quel
        // caso restano i timer del backoff, solo più lenti a recuperare.
        runCatching { cm.registerDefaultNetworkCallback(callback) }
            .onSuccess { registered = true }
            .onFailure { Log.w(TAG, "registerDefaultNetworkCallback fallita: ${it.message}") }
    }
}
