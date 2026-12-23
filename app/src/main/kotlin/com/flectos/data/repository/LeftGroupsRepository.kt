package com.flectos.data.repository

import android.content.Context
import com.flectos.data.local.SecurePreferences
import com.flectos.domain.crypto.KeystoreSecretCrypto
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tombstone persistente dei gruppi da cui l'utente è uscito, scoped per-pubkey.
 *
 * Serve perché l'invito (gift wrap NIP-59 kind:1059 / distribuzione della group key)
 * resta sui relay: uscire da un gruppo cancella solo i dati locali, ma al re-sync
 * l'app ri-riceve l'invito e ricrea il gruppo. NIP-59 randomizza il created_at dei
 * gift wrap (fino a ~2 giorni indietro) per resistere all'analisi temporale, quindi
 * non si può distinguere un replay da un invito nuovo confrontando le date: l'unica
 * difesa affidabile è un marcatore persistente, azzerato solo da un re-join
 * esplicito via link.
 *
 * DEVE sopravvivere al logout (che azzera l'intero DB SQLCipher): altrimenti dopo
 * logout + re-login della STESSA identità il gruppo lasciato risorgerebbe dai relay.
 * Per questo vive in un file di prefs dedicato, NON incluso nel wipe di logout.
 *
 * Il contenuto è cifrato (AES-256-GCM via Keystore, vedi [SecurePreferences]) in un
 * unico blob `pubkey -> [groupId]`: così a device rubato non si rivela quali gruppi
 * un'identità ha lasciato — a differenza del localStorage in chiaro del web.
 *
 * Lo scoping per-pubkey è necessario perché lo stesso device può ospitare più
 * identità nel tempo: il leave dell'identità A non deve sopprimere il gruppo di B.
 */
@Singleton
class LeftGroupsRepository @Inject constructor(
    @ApplicationContext context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
) {
    private val prefs = SecurePreferences(context, PREFS_NAME, keystoreCrypto)
    // Same encrypted namespace and JSON format as earlier app versions.
    private val rawPrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val store = IdentityTombstoneStore(
        revision = { rawPrefs.getString(KEY, null) },
        read = { prefs.getString(KEY) },
        write = { prefs.edit().putString(KEY, it).apply() },
    )

    fun markLeft(pubkey: String, groupId: String) = store.add(pubkey, groupId)

    fun clearLeft(pubkey: String, groupId: String) = store.remove(pubkey, groupId)

    fun isLeft(pubkey: String, groupId: String): Boolean = store.contains(pubkey, groupId)

    companion object {
        private const val PREFS_NAME = "flectos_left_groups"
        private const val KEY = "left"
    }
}
