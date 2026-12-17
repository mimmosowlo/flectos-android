package com.flectos.data.local

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Holder lazy per [AppDatabase].
 *
 * Il DB viene aperto esplicitamente da MainActivity dopo che la passphrase è disponibile:
 * - Subito all'avvio se la biometrica non è abilitata (usa la passphrase da EncryptedSharedPreferences).
 * - Dopo lo sblocco biometrico se è abilitata (passphrase decifrata tramite CryptoObject).
 *
 * Questo garantisce che il DB non sia mai accessibile senza aver soddisfatto il vincolo
 * biometrico, rendendo il blocco crittograficamente necessario e non solo un gate UI.
 */
@Singleton
class DatabaseHolder @Inject constructor() {

    @Volatile private var db: AppDatabase? = null

    @Synchronized
    fun supply(database: AppDatabase) {
        if (db == null) db = database
    }

    fun get(): AppDatabase =
        db ?: error("Database non ancora inizializzato — attendere sblocco biometrico")

    fun isReady(): Boolean = db != null

    /**
     * Chiude il database attivo e svuota il riferimento (logout / A-SEC-2).
     * Dopo questa chiamata il file su disco puo' essere cancellato in sicurezza
     * e il processo va riavviato per ricostruire i repository @Singleton.
     */
    @Synchronized
    fun closeAndReset() {
        runCatching { db?.close() }
        db = null
    }
}
