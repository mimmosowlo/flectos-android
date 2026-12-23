package com.flectos.data.repository

import android.content.Context
import com.flectos.data.local.SecurePreferences
import com.flectos.domain.crypto.KeystoreSecretCrypto
import com.flectos.domain.groups.nextRosterCreatedAt
import com.flectos.domain.groups.groupReplaceableKey
import com.flectos.domain.groups.shouldApplyReplaceable
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Anti-rollback per eventi replaceable/addressable, parità web
 * (`src/store/replaceableSyncStore.ts`, fix F4).
 *
 * Un relay può ri-servire una VECCHIA versione firmata di un evento replaceable
 * — kind:39100/39101 di gruppo, mute list NIP-51 kind:10000, rubrica kind:30000,
 * nickname kind:30078 — e un client che la ri-applica torna a uno stato superato
 * (un membro rimosso che "rientra" nella lista, un blocco annullato che ricompare).
 * Regola: una versione si adotta solo se il suo `created_at` è STRETTAMENTE
 * maggiore dell'ultimo applicato per quella chiave (decisione pura in
 * [com.flectos.domain.groups.shouldApplyReplaceable]).
 *
 * PERSISTENZA: senza persistenza l'ultimo applied si azzera ad ogni reload e il
 * rollback torna possibile proprio al riavvio, quando i relay ri-consegnano la
 * history. Pattern identico a [LeftGroupsRepository]: SecurePreferences cifrato
 * AES-256-GCM via Keystore, blob JSON unico. Sopravvive al logout (i replaceable
 * keys sono metadati dell'identità, non dello storage cifrato che il logout azzera).
 *
 * CHIAVI:
 *  - `${groupId}:39100` / `${groupId}:39101` per i gruppi (timeline UNICA per
 *    gruppo, volutamente SENZA componente autore — vedi
 *    [com.flectos.domain.groups.groupReplaceableKey]).
 *  - `${ownerPubkey}:${kind}` o `${ownerPubkey}:${kind}:${dTag}` per i
 *    replaceable NIP-51 (scoping per owner, multi-account).
 *
 * Limite noto (cfr. kimi_fix.md sezione "Limiti"): la protezione vale solo DOPO
 * un primo fetch onesto. Un device fresco (o storage perso) parte con applied={}
 * e la PRIMA versione ricevuta diventa la baseline. Il fetch multi-relay mitiga,
 * non elimina: agire sullo stato stale PRIMA che arrivi la versione nuova resta
 * possibile. È il limite intrinseco di qualunque anti-rollback local-first senza
 * anchor esterna.
 */
@Singleton
class ReplaceableSyncStore @Inject constructor(
    @ApplicationContext context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
) {
    private val prefs = SecurePreferences(context, PREFS_NAME, keystoreCrypto)
    private val gson: Gson = GsonBuilder().create()
    private val mapType = object : TypeToken<MutableMap<String, Long>>() {}.type
    private val ioMutex = Mutex()
    private val writeMutex = Mutex()

    private suspend fun load(): MutableMap<String, Long> = ioMutex.withLock {
        val raw = prefs.getString(KEY) ?: return@withLock mutableMapOf()
        runCatching {
            gson.fromJson<MutableMap<String, Long>>(raw, mapType)
        }.getOrNull() ?: mutableMapOf()
    }

    private suspend fun save(map: Map<String, Long>) = ioMutex.withLock {
        withContext(Dispatchers.IO) {
            check(prefs.edit().putString(KEY, gson.toJson(map)).commit()) { "Roster timeline persistence failed" }
        }
    }

    /**
     * True se [createdAt] supera l'ultimo adottato per [key]. False altrimenti
     * (rollback o replay della stessa versione).
     *
     * NON marca l'adozione: il chiamante decide se chiamare [markApplied] dopo
     * che l'evento è stato effettivamente applicato (es. dopo un upsert in Room
     * andato a buon fine — vedi commento in handleGroupMemberList/Metadata sul
     * perché mark-after-apply e non prima).
     */
    suspend fun shouldApply(key: String, createdAt: Long): Boolean =
        shouldApplyReplaceable(load()[key], createdAt)

    /** Registra l'adozione di [key] al [createdAt]. No-op se non più nuovo. */
    suspend fun markApplied(key: String, createdAt: Long) = writeMutex.withLock {
        // Il blob contiene TUTTI i gruppi: read-modify-write va serializzato,
        // o due gruppi aggiornati insieme si cancellerebbero la baseline a vicenda.
        val map = load()
        if (shouldApplyReplaceable(map[key], createdAt)) {
            map[key] = createdAt
            save(map)
        }
    }

    /** Riserva il timestamp prima dell'invio, per tutte le copie dello stesso update. */
    suspend fun nextIssuedRoster(key: String, now: Long): Long = writeMutex.withLock {
        val map = load()
        val issuedKey = "$key:issued"
        val timestamp = nextRosterCreatedAt(now, map[key], map[issuedKey])
        map[issuedKey] = timestamp
        save(map)
        timestamp
    }

    /** True se [key] è già stata adottata (esiste in store). Usato dai test. */
    suspend fun isApplied(key: String): Boolean = load().containsKey(key)

    /** Ultimo createdAt adottato per [key], o null se mai. Usato dai test. */
    suspend fun lastApplied(key: String): Long? = load()[key]

    /** Helper per la chiave di sync di un replaceable di gruppo. */
    fun groupKey(groupId: String, kind: Int): String = groupReplaceableKey(groupId, kind)

    /** Helper per la chiave di sync di un replaceable scoped per owner. */
    fun npubKey(ownerPubkey: String, kind: Int, dTag: String? = null): String =
        com.flectos.domain.groups.npubReplaceableKey(ownerPubkey, kind, dTag)

    companion object {
        private const val PREFS_NAME = "flectos_replaceable_sync"
        private const val KEY = "applied"
    }
}