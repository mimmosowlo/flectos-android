package com.flectos.data.repository

import android.content.Context
import android.util.Log
import com.flectos.data.local.SecurePreferences
import com.flectos.domain.crypto.KeystoreSecretCrypto
import com.flectos.domain.profile.IdentityFieldChange
import com.flectos.domain.profile.PendingIdentityChange
import com.flectos.domain.profile.ProfileChangePolicy
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "IdentityChanges"
private const val PREFS_NAME = "flectos_identity_changes"
private const val KEY = "pending"
private const val MAX_CONTACTS_PER_OWNER = 200

/**
 * Encrypted per-identity store of unacknowledged contact profile/identity
 * changes (mirrors Web `identityChangeStore.ts`). All pubkeys live strictly
 * inside the AES-256-GCM encrypted JSON payload under a single constant key.
 */
@Singleton
class IdentityChangeRepository @Inject constructor(
    @ApplicationContext context: Context,
    keystoreCrypto: KeystoreSecretCrypto,
) {
    private val prefs = SecurePreferences(context, PREFS_NAME, keystoreCrypto)
    private val gson: Gson = GsonBuilder().create()
    private val storeType = object : TypeToken<MutableMap<String, MutableMap<String, PendingIdentityChange>>>() {}.type
    private val lock = Any()

    private val state = MutableStateFlow<Map<String, Map<String, PendingIdentityChange>>>(loadFromPrefs())

    private fun loadFromPrefs(): Map<String, Map<String, PendingIdentityChange>> =
        runCatching {
            val raw = prefs.getString(KEY) ?: return emptyMap()
            val parsed: MutableMap<String, MutableMap<String, PendingIdentityChange>> =
                gson.fromJson(raw, storeType) ?: return emptyMap()
            parsed.mapValues { (_, entries) -> entries.toMap() }
        }.getOrElse {
            Log.w(TAG, "Failed to load pending identity changes: ${it.message}")
            emptyMap()
        }

    @android.annotation.SuppressLint("ApplySharedPref")
    private fun persist(snapshot: Map<String, Map<String, PendingIdentityChange>>) {
        runCatching { prefs.edit().putString(KEY, gson.toJson(snapshot)).commit() }
            .onFailure { Log.w(TAG, "Failed to persist pending identity changes: ${it.message}") }
    }

    fun observePending(ownerPubkey: String, contactPubkey: String): Flow<PendingIdentityChange?> {
        val owner = ownerPubkey.lowercase()
        val contact = contactPubkey.lowercase()
        return state
            .map { all -> all[owner]?.get(contact) }
            .distinctUntilChanged()
    }

    fun record(
        ownerPubkey: String,
        contactPubkey: String,
        incoming: List<IdentityFieldChange>,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (incoming.isEmpty()) return
        val owner = ownerPubkey.lowercase()
        val contact = contactPubkey.lowercase()
        synchronized(lock) {
            val currentOwner = state.value[owner]?.toMutableMap() ?: mutableMapOf()
            val existing = currentOwner[contact]
            val merged = ProfileChangePolicy.merge(existing, incoming, nowMs)
            if (merged == existing) return
            if (merged == null) {
                currentOwner.remove(contact)
            } else {
                currentOwner[contact] = merged
                if (currentOwner.size > MAX_CONTACTS_PER_OWNER) {
                    val toRemove = currentOwner.entries
                        .sortedBy { it.value.detectedAt }
                        .take(currentOwner.size - MAX_CONTACTS_PER_OWNER)
                        .map { it.key }
                    toRemove.forEach { currentOwner.remove(it) }
                }
            }
            val next = state.value.toMutableMap()
            if (currentOwner.isEmpty()) next.remove(owner) else next[owner] = currentOwner
            state.value = next
            persist(next)
        }
    }

    fun acknowledge(ownerPubkey: String, contactPubkey: String) {
        val owner = ownerPubkey.lowercase()
        val contact = contactPubkey.lowercase()
        synchronized(lock) {
            val currentOwner = state.value[owner] ?: return
            if (contact !in currentOwner) return
            val updatedOwner = currentOwner.toMutableMap().apply { remove(contact) }
            val next = state.value.toMutableMap()
            if (updatedOwner.isEmpty()) next.remove(owner) else next[owner] = updatedOwner
            state.value = next
            persist(next)
        }
    }

    fun clearOwner(ownerPubkey: String) {
        val owner = ownerPubkey.lowercase()
        synchronized(lock) {
            if (owner !in state.value) return
            val next = state.value.toMutableMap().apply { remove(owner) }
            state.value = next
            persist(next)
        }
    }
}
