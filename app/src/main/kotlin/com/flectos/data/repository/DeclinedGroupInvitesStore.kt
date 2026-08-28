package com.flectos.data.repository

import android.content.Context
import com.flectos.data.local.SecurePreferences
import com.flectos.domain.crypto.KeystoreSecretCrypto
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tombstone persistente degli inviti di gruppo rifiutati dall'utente, scoped per-pubkey.
 *
 * Serve perché una group_key arrivata via DM resta sui relay: rifiutare in memoria
 * non basta, al re-sync l'invito verrebbe ri-presentato. NIP-59 randomizza il
 * created_at dei gift wrap (fino a ~2 giorni indietro) per resistere all'analisi
 * temporale, quindi non si può distinguere un replay da un invito nuovo
 * confrontando le date: l'unica difesa affidabile è un marcatore persistente,
 * azzerato solo da un re-join esplicito (ri-accettazione dell'invuto).
 *
 * Sopravvive al logout (come [LeftGroupsRepository]): un marcatore in Room
 * verrebbe cancellato dal wipe di logout e l'invito rifiuato risorgerebbe dai
 * relay al re-login della stessa identità. Vive invece in un file di prefs
 * dedicato, cifrato AES-256-GCM via Keystore (SecurePreferences).
 *
 * Lo scoping per-pubkey è necessario perché lo stesso device può ospitare più
 * identità nel tempo.
 */
@Singleton
class DeclinedGroupInvitesStore @Inject constructor(
    @ApplicationContext context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
) {
    private val prefs = SecurePreferences(context, PREFS_NAME, keystoreCrypto)
    private val gson: Gson = GsonBuilder().create()
    private val mapType = object : TypeToken<MutableMap<String, MutableList<String>>>() {}.type

    private fun load(): MutableMap<String, MutableList<String>> {
        val raw = prefs.getString(KEY) ?: return mutableMapOf()
        return runCatching {
            gson.fromJson<MutableMap<String, MutableList<String>>>(raw, mapType)
        }.getOrNull() ?: mutableMapOf()
    }

    private fun save(map: Map<String, List<String>>) {
        prefs.edit().putString(KEY, gson.toJson(map)).apply()
    }

    /** Marca [groupId] come "invito rifiutato" per [pubkey]. Idempotente. */
    @Synchronized
    fun markDeclined(pubkey: String, groupId: String) {
        val map = load()
        val list = map.getOrPut(pubkey) { mutableListOf() }
        if (!list.contains(groupId)) {
            list.add(groupId)
            save(map)
        }
    }

    /** Rimuove il tombstone (ri-accettazione dell'invito). No-op se assente. */
    @Synchronized
    fun clearDeclined(pubkey: String, groupId: String) {
        val map = load()
        val list = map[pubkey] ?: return
        if (list.remove(groupId)) save(map)
    }

    @Synchronized
    fun isDeclined(pubkey: String, groupId: String): Boolean =
        load()[pubkey]?.contains(groupId) == true

    companion object {
        private const val PREFS_NAME = "flectos_declined_group_invites"
        private const val KEY = "declined"
    }
}