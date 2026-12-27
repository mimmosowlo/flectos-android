package com.flectos.ui.navigation

import android.net.Uri
import com.flectos.util.SafeMime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Contenuto condiviso verso Flectos da un'altra app (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`).
 *
 * Come [IncomingContact], non invia né carica MAI nulla da solo: resta in attesa
 * finché l'utente non ha effettuato l'accesso, sbloccato l'app e scelto in modo
 * esplicito la destinazione (Messaggi salvati, una chat, un gruppo o Flectos Drive).
 */
object IncomingShare {
    const val MAX_SHARED_FILES = 10

    data class SharedFile(
        val uri: Uri,
        val mimeType: String,
        val displayName: String,
    )

    sealed class SharedPayload {
        data class Text(val text: String) : SharedPayload()
        data class Files(
            val items: List<SharedFile>,
            val caption: String? = null,
        ) : SharedPayload()
    }

    private val _pendingPick = MutableStateFlow<SharedPayload?>(null)
    val pendingPick: StateFlow<SharedPayload?> = _pendingPick

    private val _pendingForChat = MutableStateFlow<Pair<String, SharedPayload>?>(null)
    val pendingForChat: StateFlow<Pair<String, SharedPayload>?> = _pendingForChat

    private val _pendingForGroup = MutableStateFlow<Pair<String, SharedPayload>?>(null)
    val pendingForGroup: StateFlow<Pair<String, SharedPayload>?> = _pendingForGroup

    private val _pendingForDrive = MutableStateFlow<List<SharedFile>?>(null)
    val pendingForDrive: StateFlow<List<SharedFile>?> = _pendingForDrive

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

    fun dispatchToDrive(files: List<SharedFile>) {
        if (files.isEmpty()) return
        _pendingPick.value = null
        _pendingForDrive.value = files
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

    fun consumeForDrive(): List<SharedFile>? =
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

    /**
     * Sicurezza aggiuntiva: rifiuta URI `content://` puntati al nostro stesso
     * `FileProvider` (attacco di riflessione per far ricondividere media già decifrati).
     */
    internal fun isAllowedUri(scheme: String?, authority: String?, ownPackageName: String): Boolean {
        if (!isAllowedUriScheme(scheme)) return false
        if (authority.isNullOrBlank()) return false
        if (ownPackageName.isNotBlank()) {
            val cleanAuthority = authority.substringAfterLast('@')
            if (cleanAuthority.equals(ownPackageName, ignoreCase = true) ||
                cleanAuthority.startsWith("$ownPackageName.", ignoreCase = true)
            ) {
                return false
            }
        }
        return true
    }

    /** Delega a [SafeMime.sanitizeFileName] (anti-traversal, BiDi/RTLO, nomi riservati Windows, cap 120). */
    internal fun sanitizeFileName(raw: String?, fallbackMime: String? = null): String =
        SafeMime.sanitizeFileName(raw, fallbackMime)

    /** Unisce oggetto e testo condivisi evitando duplicazioni se l'oggetto è già contenuto nel testo. */
    internal fun composeSharedText(subject: String?, text: String?): String? {
        val s = subject?.trim()?.takeIf { it.isNotEmpty() }
        val t = text?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            s == null && t == null -> null
            s == null -> t
            t == null -> s
            t.contains(s, ignoreCase = true) -> t
            else -> "$s\n$t"
        }
    }

    internal fun <T> capSharedFiles(items: List<T>): List<T> = items.take(MAX_SHARED_FILES)
}
