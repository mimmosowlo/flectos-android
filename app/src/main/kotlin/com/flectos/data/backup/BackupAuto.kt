package com.flectos.data.backup

import android.util.Log
import com.flectos.data.local.RelayRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "BackupAuto"

/**
 * Auto-backup on app open (scelta utente: NON WorkManager).
 *
 * Hook: `BackupAuto.onAppOpen()` viene chiamato dal MainActivity quando l'utente
 * porta l'app in foreground. Se l'ultimo backup è più vecchio di AUTO_INTERVAL_MS,
 * ne lancia uno nuovo in background. Nessuna attesa per l'utente (fire-and-forget).
 *
 * Razionale "solo on app open": niente WorkManager = niente permission aggiuntive
 * (Android 13+ le tratta male), niente background task quando l'app è chiusa,
 * comportamento predicibile. Chi vuole backup più frequenti può forzarlo da UI.
 */
@Singleton
class BackupAuto @Inject constructor(
    private val backupRepository: BackupRepository,
    private val relayRepository: RelayRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun onAppOpen() {
        val last = try {
            backupRepository.lastBackupInfo()
        } catch (e: Exception) {
            Log.w(TAG, "lettura ultimo backup fallita: ${e.message}")
            null
        }
        val nowSec = System.currentTimeMillis() / 1000
        val lastSec = last?.createdAt ?: 0L
        val isStale = (nowSec - lastSec) > AUTO_INTERVAL_SEC
        if (!isStale) {
            Log.d(TAG, "ultimo backup recente (${nowSec - lastSec}s fa), niente da fare")
            return
        }
        // Auto-backup ON: serve il flag per rispettare la scelta dell'utente.
        val autoOn = relayRepository.autoBackupOn.first()
        if (!autoOn) {
            Log.d(TAG, "auto-backup OFF nelle impostazioni")
            return
        }
        scope.launch {
            try {
                val res = backupRepository.doBackup()
                Log.i(TAG, "auto-backup OK: sha=${res.sha256.take(12)}… size=${res.size}")
            } catch (e: Exception) {
                // Auto-backup è best-effort: NON bloccare l'app se Blossom è giù.
                // Il prossimo onAppOpen riproverà.
                Log.w(TAG, "auto-backup fallito: ${e.message}")
            }
        }
    }

    companion object {
        // 24h come il web. Il primo avvio dopo l'installazione NON ha un
        // puntatore precedente → lastSec=0 → isStale=true → parte il backup.
        private const val AUTO_INTERVAL_SEC = 24L * 60 * 60
    }
}
