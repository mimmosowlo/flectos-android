package com.flectos.data.repository

import android.util.Log
import com.flectos.data.local.BlockedDao
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.entities.BlockedUserEntity
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.Nip17
import com.flectos.data.remote.NostrWebSocketClient
import com.google.gson.Gson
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

private const val TAG = "MuteSync"

/**
 * Sync cross-device della block list via NIP-51 kind:10000 CIFRATO (opt-in, default OFF).
 * Parità web (nip51Mute): i pubkey bloccati vanno SOLO nel content cifrato NIP-44
 * self-encrypt, tag pubblici vuoti — non riveliamo mai chi blocchiamo. Su Android il DB
 * è già SQLCipher; questo aggiunge il sync tra dispositivi con la stessa identità.
 *
 * Il pull applica in UNION (aggiunge i bloccati remoti, non rimuove i locali): scelta
 * best-effort e non distruttiva (Android è tipicamente mono-dispositivo). Scrive/legge
 * solo NIP-44; le mute list NIP-04 legacy vengono ignorate.
 */

@Singleton
class MuteSyncRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val blockedDao: BlockedDao,
    private val relayRepository: RelayRepository,
    private val gson: Gson,
    private val replaceableSync: ReplaceableSyncStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        wsClient.events
            .filter { it.kind == 10000 }
            .onEach { handleMuteList(it) }
            .launchIn(scope)
    }

    private suspend fun handleMuteList(event: com.flectos.domain.model.NostrEvent) {
        if (!relayRepository.syncBlocks.first()) return
        val myPub = keyManager.getPublicKeyHex() ?: return
        if (event.pubkey != myPub) return          // solo la PROPRIA mute list
        // Anti-rollback (audit F4, parità web replaceableSyncStore): prima del
        // decrypt NIP-44 (costoso) e prima dell'apply, gate sulla freschezza.
        // kind:10000 NON è addressable → chiave senza d-tag.
        val muteKey = replaceableSync.npubKey(myPub, 10000)
        if (!replaceableSync.shouldApply(muteKey, event.createdAt)) {
            Log.d(TAG, "10000 rollback ignorato (created_at=${event.createdAt})")
            return
        }
        if (event.content.isBlank()) return
        if (event.content.contains("?iv=")) return // NIP-04 legacy: ignora
        val plaintext = runCatching { nip17.nip44DecryptSelfAny(event.content) }.getOrNull() ?: return
        val tags = runCatching { gson.fromJson(plaintext, Array<Array<String>>::class.java) }.getOrNull() ?: return
        val now = System.currentTimeMillis() / 1000
        tags.forEach { t ->
            if (t.size >= 2 && t[0] == "p" && Regex("^[0-9a-f]{64}$").matches(t[1])) {
                if (!blockedDao.isBlocked(t[1])) blockedDao.upsert(BlockedUserEntity(t[1], now))
            }
        }
        // mark DOPO apply: una scrittura fallita non deve bloccare una ri-consegna
        // (cfr. commento kimi_fix.md §2).
        replaceableSync.markApplied(muteKey, event.createdAt)
    }

    /** Sottoscrive la propria mute list (pull). No-op se sync OFF. */
    fun subscribe() {
        scope.launch {
            if (!relayRepository.syncBlocks.first()) return@launch
            val myPub = keyManager.getPublicKeyHex() ?: return@launch
            wsClient.subscribe(
                "mute-${myPub.take(16)}",
                mapOf("kinds" to listOf(10000), "authors" to listOf(myPub), "limit" to 1)
            )
        }
    }

    /** Ripubblica la block list locale come mute list cifrata. No-op se sync OFF. */
    fun push() {
        scope.launch {
            if (!relayRepository.syncBlocks.first()) return@launch
            keyManager.getPublicKeyHex() ?: return@launch
            val blocked = blockedDao.getAll().first()
            // Mai pubblicare una mute list VUOTA: il kind:10000 è replaceable, quindi
            // sostituirebbe il backup remoto con il nulla. Qui il danno è peggiore
            // che altrove — perdere la lista dei bloccati significa tornare a sentire
            // chi si era scelto di non sentire, su tutti i dispositivi.
            if (blocked.isEmpty()) {
                Log.d(TAG, "push saltato: nessun bloccato in locale, non sovrascrivo il backup")
                return@launch
            }
            val tags = blocked.map { listOf("p", it.pubkey) }
            val content = nip17.nip44EncryptSelfAny(gson.toJson(tags))
            val event = nip17.signEventAny(10000, content, emptyList())
            wsClient.publish(event)
        }
    }
}
