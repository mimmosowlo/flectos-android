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

    /** Marca [groupId] come "uscito" per [pubkey]. Idempotente. */
    @Synchronized
    fun markLeft(pubkey: String, groupId: String) {
        val map = load()
        val list = map.getOrPut(pubkey) { mutableListOf() }
        if (!list.contains(groupId)) {
            list.add(groupId)
            save(map)
        }
    }

    /** Rimuove il tombstone (re-join esplicito). No-op se assente. */
    @Synchronized
    fun clearLeft(pubkey: String, groupId: String) {
        val map = load()
        val list = map[pubkey] ?: return
        if (list.remove(groupId)) save(map)
    }

    @Synchronized
    fun isLeft(pubkey: String, groupId: String): Boolean =
        load()[pubkey]?.contains(groupId) == true

    companion object {
        private const val PREFS_NAME = "flectos_left_groups"
        private const val KEY = "left"
    }
}
