package com.flectos.data.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.flectos.di.DatabaseModule
import com.flectos.di.KeyManagerEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val TAG = "BootReceiver"

/**
 * Riavvia il Foreground Service dopo il reboot, se l'utente è loggato
 * e la biometrica NON è attiva.
 *
 * Se la biometrica è abilitata, il Service non può avviarsi al boot perché
 * la passphrase del DB è cifrata con una chiave hardware biometrica, non
 * decifrabile senza l'intervento fisico dell'utente. Il Service partirà da
 * MainActivity dopo che l'utente si sarà autenticato.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val ep = EntryPointAccessors
            .fromApplication(context.applicationContext, KeyManagerEntryPoint::class.java)

        val keyManager     = ep.keyManager()
        val biometricRepo  = ep.biometricRepository()
        val databaseHolder = ep.databaseHolder()
        val accountsRepo   = ep.accountsRepository()

        if (!keyManager.hasKeys()) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val biometricEnabled = biometricRepo.isEnabled.first()
                val hasEncryptedPass = biometricRepo.getEncryptedPassphrase() != null

                if (biometricEnabled && hasEncryptedPass) {
                    // Il Service partirà da MainActivity dopo lo sblocco biometrico.
                    return@launch
                }

                if (!databaseHolder.isReady()) {
                    // getDbPassphrase e NON getOrCreate: al boot non si conia mai
                    // niente. Se la passphrase non c'è, il database non è nostro da
                    // aprire — e coniarne una nuova lo renderebbe solo illeggibile.
                    // Si lascia decidere all'utente al prossimo avvio dell'app.
                    val passphrase = keyManager.getDbPassphrase()
                    if (passphrase == null) {
                        Log.w(TAG, "Passphrase DB assente al boot: il Service parte quando l'utente apre l'app")
                        return@launch
                    }
                    // DB dell'account attivo (fallback "flectos.db" se il registro è
                    // vuoto: utente single-account non ancora grandfatherato).
                    databaseHolder.supply(
                        DatabaseModule.openDatabase(context.applicationContext, passphrase, accountsRepo.activeDbName())
                    )
                }

                NostrWebSocketService.start(context.applicationContext)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
