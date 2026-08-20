package com.flectos.data.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "NetworkMonitor"

/**
 * Avvisa quando la connettività torna disponibile.
 *
 * Serve al backoff dei relay: dopo alcuni fallimenti consecutivi si passa a una
 * fascia lenta (minuti) per non sprecare batteria su relay irraggiungibili. Ma senza
 * un segnale di rete, al ritorno della connettività si resta ad aspettare la
 * scadenza del timer — su un dispositivo reale, con rete mobile che va e viene,
 * fino a 5 minuti senza ricevere messaggi. Qui invece la riconnessione riparte
 * subito.
 *
 * Usa solo ACCESS_NETWORK_STATE (permesso "normal"): nessun accesso al traffico né
 * a dati personali, solo la notifica che esiste una rete con Internet validato.
 */
@Singleton
class NetworkMonitor @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private var registered = false
    private val listeners = mutableListOf<() -> Unit>()

    /** Registra un'azione da eseguire a ogni ritorno della connettività. */
    @Synchronized
    fun onAvailable(action: () -> Unit) {
        listeners.add(action)
        register()
    }

    @Synchronized
    private fun register() {
        if (registered) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        // NET_CAPABILITY_VALIDATED: non basta che esista un'interfaccia, deve avere
        // Internet davvero raggiungibile — altrimenti su captive portal e wifi senza
        // uscita scatterebbero riconnessioni destinate a fallire.
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Log.d(TAG, "Connettività disponibile: sveglio le riconnessioni")
                val snapshot = synchronized(this@NetworkMonitor) { listeners.toList() }
                snapshot.forEach { runCatching { it() } }
            }
        }
        // Non fatale: su alcuni dispositivi/ROM la registrazione può fallire. In quel
        // caso restano i timer del backoff, solo più lenti a recuperare.
        runCatching { cm.registerNetworkCallback(request, callback) }
            .onSuccess { registered = true }
            .onFailure { Log.w(TAG, "registerNetworkCallback fallita: ${it.message}") }
    }
}
