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
    private val listeners = mutableListOf<() -> Unit>()
    private var lastNetwork: Network? = null
    private var lastValidated = false
    private var lastNotifyMs = 0L

    /** Registra un'azione da eseguire a ogni ritorno o cambio di rete validata. */
    @Synchronized
    fun onAvailable(action: () -> Unit) {
        listeners.add(action)
        register()
    }

    private fun notifyListeners() {
        val now = SystemClock.elapsedRealtime()
        val snapshot = synchronized(this) {
            // Debounce 1s: durante un handover Android può emettere onAvailable +
            // onCapabilitiesChanged a distanza di pochi millisecondi.
            if (now - lastNotifyMs < 1_000L) return
            lastNotifyMs = now
            listeners.toList()
        }
        Log.d(TAG, "Connettività disponibile/cambiata: sveglio le riconnessioni")
        snapshot.forEach { runCatching { it() } }
    }

    @Synchronized
    private fun register() {
        if (registered) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val changed = synchronized(this@NetworkMonitor) {
                    val prev = lastNetwork
                    lastNetwork = network
                    val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                    val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                    lastValidated = validated
                    validated && prev != network
                }
                if (changed) notifyListeners()
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val becameReady = synchronized(this@NetworkMonitor) {
                    val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    val networkSwitched = lastNetwork != network
                    val flippedToValidated = validated && !lastValidated
                    lastNetwork = network
                    lastValidated = validated
                    validated && (networkSwitched || flippedToValidated)
                }
                if (becameReady) notifyListeners()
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
