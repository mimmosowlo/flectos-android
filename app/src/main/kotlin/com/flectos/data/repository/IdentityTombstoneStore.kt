package com.flectos.data.repository

import com.google.gson.Gson
import com.google.gson.JsonParser

/** Unreadable persisted consent decisions must never be replaced by an empty set. */
internal class TombstoneStoreUnreadableException(cause: Throwable? = null) :
    IllegalStateException("Persisted group decisions unavailable", cause)

/**
 * Process cache for one encrypted preference namespace. The revision is the
 * ciphertext already held in SharedPreferences memory, not plaintext or a key.
 * An external write/clear invalidates the cache; process restart revalidates the
 * Keystore. Account changes merely select another entry and never clear data.
 *
 * The historical wire format stays {pubkey: [groupId, ...]}. Callers keep the
 * original preference files/keys, so logout and updates preserve decisions.
 */
internal class IdentityTombstoneStore(
    private val revision: () -> String?,
    private val read: () -> String?,
    private val write: (String) -> Unit,
) {
    private val gson = Gson()
    private var cachedRevision: String? = null
    private var cached: Map<String, Set<String>>? = null

    private fun load(): Map<String, Set<String>> {
        val token = revision()
        cached?.takeIf { cachedRevision == token }?.let { return it }
        val values = if (token == null) emptyMap() else try {
            val raw = read() ?: throw TombstoneStoreUnreadableException()
            val root = JsonParser.parseString(raw)
            require(root.isJsonObject)
            root.asJsonObject.entrySet().associate { (identity, groups) ->
                require(groups.isJsonArray)
                identity to groups.asJsonArray.mapTo(linkedSetOf()) { group ->
                    require(group.isJsonPrimitive && group.asJsonPrimitive.isString)
                    group.asString
                }
            }
        } catch (e: TombstoneStoreUnreadableException) { throw e }
        catch (e: Exception) { throw TombstoneStoreUnreadableException(e) }
        cachedRevision = token
        cached = values
        return values
    }

    /**
     * Preserve the legacy read fallback (false) on unreadable data. This is not
     * proof of consent: writes still fail instead of erasing the old ciphertext.
     */
    @Synchronized
    fun contains(identity: String, groupId: String): Boolean = try {
        groupId in load()[identity].orEmpty()
    } catch (_: TombstoneStoreUnreadableException) { false }

    @Synchronized
    fun add(identity: String, groupId: String) = update(identity, groupId, add = true)

    @Synchronized
    fun remove(identity: String, groupId: String) = update(identity, groupId, add = false)

    private fun update(identity: String, groupId: String, add: Boolean) {
        val values = load()
        val previous = values[identity].orEmpty()
        val next = if (add) previous + groupId else previous - groupId
        if (previous == next) return
        val changed = values + (identity to next)
        // Publish cache only after encryption/write succeeded. Gson serializes
        // Sets as arrays, preserving compatibility with the old list readers.
        write(gson.toJson(changed))
        cachedRevision = revision()
        cached = changed
    }
}
