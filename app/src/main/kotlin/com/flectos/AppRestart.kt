package com.flectos

import android.content.Context
import android.content.Intent

/**
 * Riavvio completo del processo. Usato dal multi-account: cambiare identità
 * significa cambiare DB SQLCipher, ma i repository @Singleton cachano i DAO del
 * DB corrente (via DatabaseHolder, che non consente lo swap a caldo). Riavviare
 * il processo ricostruisce il grafo Hilt da zero sull'identità attiva — stesso
 * modello del "switch → re-login" del sito web.
 */
object AppRestart {
    fun restart(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(intent)
        }
        Runtime.getRuntime().exit(0)
    }
}
