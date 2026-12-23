package com.flectos.data.repository

import android.util.Log
import com.flectos.data.local.ContactDao
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.entities.ContactEntity
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.data.remote.NostrWebSocketClient
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "NicknameSync"

/**
 * Sync cross-device dei soprannomi (petname per-contatto) via NIP-78 kind:30078
 * CIFRATO verso sé (opt-in, default OFF). Parità web (nip51Nicknames): i nomi vanno
 * SOLO nel content cifrato NIP-44 self-encrypt come mappa JSON { pubkeyHex: nome };
 * l'unico tag pubblico è ["d","flectos/nicknames"] per l'addressability — rivela solo
 * che HAI dei soprannomi, non chi o come li chiami. Formato interoperabile col web.
 *
 * Merge non distruttivo: adotta i nomi remoti (remote-wins sui conflitti) mantenendo i
 * soprannomi presenti solo in locale. Le cancellazioni non si propagano (conservativo).
 */

@Singleton
class NicknameSyncRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val contactDao: ContactDao,
    private val relayRepository: RelayRepository,
    private val gson: Gson,
    private val replaceableSync: ReplaceableSyncStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        wsClient.events
            .filter { it.kind == NICKNAMES_KIND }
            .onEach { handleNicknameList(it) }
            .launchIn(scope)
    }

    private suspend fun handleNicknameList(event: com.flectos.domain.model.NostrEvent) {
        if (!relayRepository.syncNicknames.first()) return
        val myPub = keyManager.getPublicKeyHex() ?: return
        if (event.pubkey != myPub) return
        val dTag = event.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1)
        if (dTag != NICKNAMES_D) return
        // Anti-rollback (audit F4, parità web replaceableSyncStore): gate sulla
        // freschezza PRIMA del decrypt. kind:30078 è addressable → d-tag in chiave.
        val nickKey = replaceableSync.npubKey(myPub, NICKNAMES_KIND, NICKNAMES_D)
        if (!replaceableSync.shouldApply(nickKey, event.createdAt)) {
            Log.d(TAG, "30078 rollback ignorato (created_at=${event.createdAt})")
            return
        }
        if (event.content.isBlank()) return
        if (event.content.contains("?iv=")) return // NIP-04 legacy: ignora
        val plaintext = runCatching { nip17.nip44DecryptSelfAny(event.content) }.getOrNull() ?: return
        val map: Map<String, String> = runCatching {
            gson.fromJson<Map<String, String>>(plaintext, object : TypeToken<Map<String, String>>() {}.type)
        }.getOrNull() ?: return
        map.forEach { (pubkey, name) ->
            if (HEX64.matches(pubkey) && name.isNotBlank()) {
                contactDao.upsert(ContactEntity(pubkey.lowercase(), name.trim()))
            }
        }
        // mark DOPO apply (kimi_fix.md §2).
        replaceableSync.markApplied(nickKey, event.createdAt)
    }

    fun subscribe() {
        scope.launch {
            if (!relayRepository.syncNicknames.first()) return@launch
            val myPub = keyManager.getPublicKeyHex() ?: return@launch
            wsClient.subscribe(
                "nicknames-${myPub.take(16)}",
                mapOf("kinds" to listOf(NICKNAMES_KIND), "authors" to listOf(myPub), "#d" to listOf(NICKNAMES_D), "limit" to 1)
            )
        }
    }

    /** Republish autoritativo della mappa nickname locale. No-op se sync OFF. */
    fun push() {
        scope.launch {
            if (!relayRepository.syncNicknames.first()) return@launch
            keyManager.getPublicKeyHex() ?: return@launch
            val map = contactDao.getAllContacts().first()
                .filter { it.nickname.isNotBlank() }
                .associate { it.pubkey to it.nickname }
            // Mai pubblicare una mappa VUOTA: il kind:30078 è addressable, quindi
            // rimpiazzerebbe il backup remoto con il nulla. Dopo un "cancella dati" o
            // su un dispositivo nuovo i soprannomi locali sono zero per qualche
            // istante, e un push in quel momento distruggerebbe l'unica copia.
            if (map.isEmpty()) {
                Log.d(TAG, "push saltato: nessun soprannome locale, non sovrascrivo il backup")
                return@launch
            }
            val content = nip17.nip44EncryptSelfAny(gson.toJson(map))
            val event = nip17.signEventAny(NICKNAMES_KIND, content, listOf(listOf("d", NICKNAMES_D)))
            wsClient.publish(event)
        }
    }

    companion object {
        private const val NICKNAMES_KIND = 30078
        private const val NICKNAMES_D = "flectos/nicknames"
        private val HEX64 = Regex("^[0-9a-f]{64}$", RegexOption.IGNORE_CASE)
    }
}
