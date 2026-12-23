package com.flectos.data.repository

import android.util.Log
import com.flectos.data.local.RelayRepository
import com.flectos.data.local.SavedContactDao
import com.flectos.data.local.entities.SavedContactEntity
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

private const val TAG = "ContactSync"

/**
 * Sync cross-device della rubrica via NIP-51 kind:30000 (follow set) CIFRATO (opt-in,
 * default OFF). Parità web (nip51Contacts): i pubkey vanno SOLO nel content cifrato
 * NIP-44 self-encrypt; unico tag pubblico ["d","flectos-contacts"] per l'addressability
 * — il grafo sociale non è mai pubblico (niente kind:3). Pull in UNION (non distruttivo).
 */

@Singleton
class ContactSyncRepository @Inject constructor(
    private val wsClient: NostrWebSocketClient,
    private val nip17: Nip17,
    private val keyManager: KeyManager,
    private val savedContactDao: SavedContactDao,
    private val relayRepository: RelayRepository,
    private val gson: Gson,
    private val replaceableSync: ReplaceableSyncStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        wsClient.events
            .filter { it.kind == 30000 }
            .onEach { handleContactList(it) }
            .launchIn(scope)
    }

    private suspend fun handleContactList(event: com.flectos.domain.model.NostrEvent) {
        if (!relayRepository.syncContacts.first()) return
        val myPub = keyManager.getPublicKeyHex() ?: return
        if (event.pubkey != myPub) return
        val dTag = event.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1)
        if (dTag != CONTACTS_D) return
        // Anti-rollback (audit F4, parità web replaceableSyncStore): gate sulla
        // freschezza PRIMA del decrypt NIP-44 (costoso). kind:30000 è addressable
        // → il d-tag va nella chiave per disambiguare (potremmo avere più set).
        val contactKey = replaceableSync.npubKey(myPub, 30000, CONTACTS_D)
        if (!replaceableSync.shouldApply(contactKey, event.createdAt)) {
            Log.d(TAG, "30000 rollback ignorato (created_at=${event.createdAt})")
            return
        }
        if (event.content.isBlank()) return
        if (event.content.contains("?iv=")) return // NIP-04 legacy: ignora
        val plaintext = runCatching { nip17.nip44DecryptSelfAny(event.content) }.getOrNull() ?: return
        val tags = runCatching { gson.fromJson(plaintext, Array<Array<String>>::class.java) }.getOrNull() ?: return
        val now = System.currentTimeMillis() / 1000
        tags.forEach { t ->
            if (t.size >= 2 && t[0] == "p" && Regex("^[0-9a-f]{64}$").matches(t[1])) {
                if (!savedContactDao.isSaved(t[1])) savedContactDao.upsert(SavedContactEntity(t[1], now))
            }
        }
        // mark DOPO apply (kimi_fix.md §2).
        replaceableSync.markApplied(contactKey, event.createdAt)
    }

    fun subscribe() {
        scope.launch {
            if (!relayRepository.syncContacts.first()) return@launch
            val myPub = keyManager.getPublicKeyHex() ?: return@launch
            wsClient.subscribe(
                "contacts-${myPub.take(16)}",
                mapOf("kinds" to listOf(30000), "authors" to listOf(myPub), "#d" to listOf(CONTACTS_D), "limit" to 1)
            )
        }
    }

    fun push() {
        scope.launch {
            if (!relayRepository.syncContacts.first()) return@launch
            keyManager.getPublicKeyHex() ?: return@launch
            val saved = savedContactDao.getAll().first()
            // Mai pubblicare una rubrica VUOTA: il kind:30000 è replaceable, quindi
            // sostituirebbe il backup remoto con il nulla. Dopo un "cancella dati" o
            // un login su un dispositivo nuovo il DB locale è vuoto per qualche
            // istante, e un push in quel momento distruggerebbe l'unica copia.
            // Il prezzo è che svuotare deliberatamente la rubrica non si propaga: si
            // preferisce non propagare una cancellazione che perderla per sbaglio.
            if (saved.isEmpty()) {
                Log.d(TAG, "push saltato: rubrica locale vuota, non sovrascrivo il backup")
                return@launch
            }
            val tags = saved.map { listOf("p", it.pubkey) }
            val content = nip17.nip44EncryptSelfAny(gson.toJson(tags))
            val event = nip17.signEventAny(30000, content, listOf(listOf("d", CONTACTS_D)))
            wsClient.publish(event)
        }
    }

    companion object {
        private const val CONTACTS_D = "flectos-contacts"
    }
}
