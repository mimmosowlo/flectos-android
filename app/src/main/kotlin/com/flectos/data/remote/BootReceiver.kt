package com.flectos.data.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.flectos.di.KeyManagerEntryPoint
import dagger.hilt.android.EntryPointAccessors

/**
 * Riavvia il Foreground Service dopo il reboot del dispositivo, se l'utente è loggato.
 * I BroadcastReceiver dichiarati nel Manifest non supportano l'iniezione diretta Hilt,
 * quindi recuperiamo KeyManager via EntryPointAccessors sull'ApplicationContext.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val keyManager = EntryPointAccessors
            .fromApplication(context.applicationContext, KeyManagerEntryPoint::class.java)
            .keyManager()

        if (keyManager.hasKeys()) {
            NostrWebSocketService.start(context.applicationContext)
        }
    }
}
