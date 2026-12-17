package com.flectos.ui.navigation

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Contenuto condiviso verso Flectos da un'altra app (`ACTION_SEND`).
 *
 * Come [IncomingContact], non invia né carica MAI nulla da solo: resta in attesa
 * finché l'utente non ha effettuato l'accesso, sbloccato l'app e scelto in modo
 * esplicito la destinazione (Messaggi salvati, una chat, un gruppo o Flectos Drive).
 */
object IncomingShare {
    sealed class SharedPayload {
        data class Text(val text: String) : SharedPayload()
        data class File(
            val uri: Uri,
            val mimeType: String,
            val displayName: String,
        ) : SharedPayload()
    }

    private val _pendingPick = MutableStateFlow<SharedPayload?>(null)
    val pendingPick: StateFlow<SharedPayload?> = _pendingPick

    private val _pendingForChat = MutableStateFlow<Pair<String, SharedPayload>?>(null)
    val pendingForChat: StateFlow<Pair<String, SharedPayload>?> = _pendingForChat

    private val _pendingForGroup = MutableStateFlow<Pair<String, SharedPayload>?>(null)
    val pendingForGroup: StateFlow<Pair<String, SharedPayload>?> = _pendingForGroup

    private val _pendingForDrive = MutableStateFlow<SharedPayload.File?>(null)
    val pendingForDrive: StateFlow<SharedPayload.File?> = _pendingForDrive

    fun offer(payload: SharedPayload) {
        _pendingPick.value = payload
    }

    fun dismissPick() {
        _pendingPick.value = null
    }

    fun dispatchToChat(pubkey: String, payload: SharedPayload) {
        _pendingPick.value = null
        _pendingForChat.value = pubkey to payload
    }

    fun dispatchToGroup(groupId: String, payload: SharedPayload) {
        _pendingPick.value = null
        _pendingForGroup.value = groupId to payload
    }

    fun dispatchToDrive(payload: SharedPayload.File) {
        _pendingPick.value = null
        _pendingForDrive.value = payload
    }

    fun consumeForChat(pubkey: String): SharedPayload? {
        val cur = _pendingForChat.value ?: return null
        if (cur.first != pubkey) return null
        _pendingForChat.value = null
        return cur.second
    }

    fun consumeForGroup(groupId: String): SharedPayload? {
        val cur = _pendingForGroup.value ?: return null
        if (cur.first != groupId) return null
        _pendingForGroup.value = null
        return cur.second
    }

    fun consumeForDrive(): SharedPayload.File? =
        _pendingForDrive.value.also { _pendingForDrive.value = null }

    fun clearAll() {
        _pendingPick.value = null
        _pendingForChat.value = null
        _pendingForGroup.value = null
        _pendingForDrive.value = null
    }

    /**
     * Sicurezza: accettiamo SOLO `content://`. Rifiutare `file://` impedisce a un'app
     * terza malevola di passare `file:///data/data/com.flectos/...` per farci condividere
     * i nostri stessi file privati.
     */
    internal fun isAllowedUriScheme(scheme: String?): Boolean =
        scheme != null && scheme.equals("content", ignoreCase = true)

    /** Rimuove separatori di percorso e caratteri di controllo dal nome file esterno. */
    internal fun sanitizeFileName(raw: String?, fallback: String = "file"): String {
        val cleaned = raw
            ?.replace('/', '_')
            ?.replace('\\', '_')
            ?.replace('\u0000', '_')
            ?.filter { !it.isISOControl() }
            ?.trim()
            ?.trimStart('.')
            ?.take(180)
        return if (cleaned.isNullOrBlank()) fallback else cleaned
    }
}
