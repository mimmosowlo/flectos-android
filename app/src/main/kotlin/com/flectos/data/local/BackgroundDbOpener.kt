package com.flectos.data.local

import android.content.Context
import android.util.Log
import com.flectos.data.repository.AccountsRepository
import com.flectos.di.DatabaseModule
import com.flectos.domain.crypto.KeyManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Apre il database SENZA l'utente davanti: al riavvio del telefono e quando una
 * notifica push sveglia l'app chiusa.
 *
 * Si puo' solo se il blocco con la biometrica e' spento. Con il blocco acceso la
 * passphrase e' cifrata da una chiave hardware che si sblocca soltanto col dito
 * o col volto dell'utente: e' proprio la garanzia che il blocco offre, e qui non
 * la si aggira.
 */
@Singleton
class BackgroundDbOpener @Inject constructor(
    @ApplicationContext private val context: Context,
    private val keyManager: KeyManager,
    private val biometricRepository: BiometricRepository,
    private val databaseHolder: DatabaseHolder,
    private val accountsRepository: AccountsRepository,
) {
    /** True se il database e' aperto all'uscita. */
    suspend fun openIfAllowed(): Boolean {
        if (databaseHolder.isReady()) return true
        if (!keyManager.hasKeys()) return false
        if (biometricRepository.isEnabled.first() && biometricRepository.getEncryptedPassphrase() != null) return false
        // getDbPassphrase e NON getOrCreate: senza l'utente non si conia mai
        // niente. Se la passphrase non c'e', il database non e' nostro da aprire,
        // e coniarne una nuova lo renderebbe solo illeggibile.
        val passphrase = keyManager.getDbPassphrase() ?: run {
            Log.w(TAG, "Passphrase DB assente: si aspetta che l'utente apra l'app")
            return false
        }
        return try {
            // DB dell'account attivo (fallback "flectos.db" se il registro e'
            // vuoto: utente single-account non ancora grandfatherato).
            databaseHolder.supply(DatabaseModule.openDatabase(context, passphrase, accountsRepository.activeDbName()))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Database non apribile in background: ${e.message}")
            false
        }
    }

    private companion object { const val TAG = "BackgroundDbOpener" }
}
