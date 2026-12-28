package com.flectos.ui.drive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flectos.data.repository.DriveRepository
import com.flectos.data.repository.ManifestLoad
import com.flectos.domain.drive.DriveEntry
import com.flectos.domain.drive.DriveManifest
import com.flectos.domain.drive.DriveUploadException
import com.flectos.domain.drive.allFolders
import com.flectos.domain.drive.filesIn
import com.flectos.domain.drive.normFolder
import com.flectos.domain.drive.searchFiles
import com.flectos.domain.drive.subfolders
import com.flectos.domain.crypto.NpubUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import androidx.annotation.StringRes
import com.flectos.R
import com.flectos.util.ErroreUi
import dagger.hilt.android.qualifiers.ApplicationContext

sealed interface DriveUiState {
    object Loading : DriveUiState
    data class Ready(
        val folder: String,
        val subfolders: List<String>,
        val files: List<DriveEntry>,
        val isSearching: Boolean = false,
    ) : DriveUiState
    /** Il motivo, come descrittore: vedi `ErroreUi`. */
    data class Error(val errore: ErroreUi) : DriveUiState
}

/** File decifrato in cache pronto per l'anteprima in-app. */
data class PreviewData(val file: java.io.File, val category: String, val name: String, val mime: String)

/** File in attesa di upload sequenziale su Drive (condivisione multipla da sistema). */
data class PendingDriveUpload(
    val input: InputStream,
    val size: Long,
    val name: String,
    val mime: String,
    val lastModified: Long = 0L,
)

data class DriveShareContact(
    val pubkey: String,
    val displayName: String,
    val shortNpub: String,
)

@HiltViewModel
class DriveViewModel @Inject constructor(
    private val driveRepository: DriveRepository,
    private val messageRepository: com.flectos.data.repository.MessageRepository,
    private val savedContactRepository: com.flectos.data.repository.SavedContactRepository,
    private val contactRepository: com.flectos.data.repository.ContactRepository,
    private val profileRepository: com.flectos.data.repository.ProfileRepository,
    private val blockRepository: com.flectos.data.repository.BlockRepository,
    private val keyManager: com.flectos.domain.crypto.KeyManager,
    private val nip05Verifier: com.flectos.data.remote.Nip05Verifier,
    private val relayRepository: com.flectos.data.local.RelayRepository,
    // Serve a UNA cosa: comporre il corpo del DM quando si condivide un file.
    // Un'eccezione all'abitudine di non dare un `Context` a un ViewModel, e
    // vale la pena dirlo: l'alternativa era tenere quella frase in italiano
    // dentro una chiamata, che e' il difetto che stiamo togliendo.
    @ApplicationContext private val context: android.content.Context,
) : ViewModel() {

    private val _state = MutableStateFlow<DriveUiState>(DriveUiState.Loading)
    val state: StateFlow<DriveUiState> = _state.asStateFlow()

    /** Messaggio di avanzamento (upload/download/op) o null se inattivo. */
    /**
     * L'etichetta di avanzamento: un template di risorsa e, se serve, il
     * conteggio ("3/10"). Come per gli errori, una frase risolta qui
     * resterebbe nella lingua di quando e' partita l'operazione.
     */
    data class Avanzamento(
        @StringRes val messaggio: Int,
        val argomento: String? = null,
        val args: List<Any> = emptyList(),
    )

    private val _busy = MutableStateFlow<Avanzamento?>(null)
    val busy: StateFlow<Avanzamento?> = _busy.asStateFlow()

    /** Id dei file selezionati (multi-selezione). Vuoto = modalità normale. */
    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()

    /** File aperto in anteprima (decifrato in cache) o null. */
    private val _preview = MutableStateFlow<PreviewData?>(null)
    val preview: StateFlow<PreviewData?> = _preview.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /** Contatti cliccabili per "Invia in chat": rubrica salvata + conversazioni recenti, esclusi bloccati e self (UX-18). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val shareContacts: StateFlow<List<DriveShareContact>> = combine(
        savedContactRepository.contacts(),
        messageRepository.getConversations(),
        contactRepository.getAllNicknames(),
        blockRepository.blockedPubkeys(),
    ) { saved, convs, nicknames, blocked ->
        val myPk = keyManager.getPublicKeyHex()?.lowercase()
        val blockedLower = blocked.map { it.lowercase() }.toSet()
        val ordered = LinkedHashSet<String>()
        saved.forEach { ordered.add(it.pubkey.lowercase()) }
        convs.forEach { ordered.add(it.conversationId.lowercase()) }
        val filtered = ordered.filter { pk ->
            pk.length == 64 &&
                pk.all { it in '0'..'9' || it in 'a'..'f' } &&
                pk != myPk &&
                pk !in blockedLower
        }
        filtered.map { pk -> pk to nicknames[pk] }
    }.flatMapLatest { pairs ->
        val pubkeys = pairs.map { it.first }
        if (pubkeys.isEmpty()) {
            flowOf(emptyList())
        } else {
            profileRepository.getProfiles(pubkeys).map { profiles ->
                val profileMap = profiles.associateBy { it.pubkey.lowercase() }
                pairs.map { (pk, nick) ->
                    DriveShareContact(
                        pubkey = pk,
                        displayName = com.flectos.domain.DisplayNameResolver.resolve(nick, profileMap[pk], pk),
                        shortNpub = NpubUtils.npubShort(pk),
                    )
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
        publishReady()
    }

    private var manifest: DriveManifest? = null
    private var currentFolder = "/"

    init { load() }

    /**
     * Decifra il file in un file di cache e apre l'anteprima in-app (immagine, video,
     * audio, PDF, testo) — parità web. Tipi non supportati: apertura con app esterna.
     */
    fun openPreview(entry: DriveEntry, cacheDir: java.io.File) {
        viewModelScope.launch {
            _busy.value = Avanzamento(R.string.drive_busy_opening)
            runCatching {
                val dir = java.io.File(cacheDir, "drive_preview").apply { mkdirs() }
                val safe = entry.name.filter { it.isLetterOrDigit() || it == '.' || it == '_' || it == '-' }
                    .takeLast(64).ifEmpty { "file" }
                val f = java.io.File(dir, "${System.nanoTime()}_$safe")
                java.io.FileOutputStream(f).use { out -> driveRepository.downloadFile(entry, out) { _, _ -> } }
                PreviewData(f, categoryOf(entry.mime, entry.name), entry.name, entry.mime.ifBlank { "application/octet-stream" })
            }.onSuccess { next ->
                val prev = _preview.value?.file
                _busy.value = null
                _preview.value = next
                if (prev != null && prev != next.file) runCatching { prev.delete() }
            }
                .onFailure {
                    _busy.value = null
                    _state.value = DriveUiState.Error(ErroreUi(R.string.drive_preview_failed, it.message))
                }
        }
    }

    fun closePreview() {
        val file = _preview.value?.file
        _preview.value = null
        if (file != null) runCatching { file.delete() }
    }

    override fun onCleared() {
        super.onCleared()
        _preview.value?.file?.let { runCatching { it.delete() } }
        runCatching { java.io.File(context.cacheDir, "drive_preview").deleteRecursively() }
    }

    private fun categoryOf(mime: String, name: String): String {
        val m = mime.lowercase()
        val ext = name.substringAfterLast('.', "").lowercase()
        return when {
            (m.startsWith("image/") && m != "image/svg+xml") || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic") -> "image"
            m.startsWith("video/") || ext in setOf("mp4", "webm", "mkv", "mov", "3gp") -> "video"
            m.startsWith("audio/") || ext in setOf("mp3", "m4a", "aac", "ogg", "wav", "opus", "flac") -> "audio"
            m == "application/pdf" || ext == "pdf" -> "pdf"
            m.startsWith("text/") || ext in setOf("txt", "md", "json", "csv", "log", "xml", "kt", "java", "js", "ts", "html", "css", "yml", "yaml") -> "text"
            else -> "other"
        }
    }

    fun toggleSelect(id: String) { _selection.update { if (id in it) it - id else it + id } }
    fun clearSelection() { _selection.value = emptySet() }

    fun bulkDelete() {
        val ids = _selection.value.takeIf { it.isNotEmpty() } ?: return
        clearSelection()
        mutate(Avanzamento(R.string.drive_busy_deleting)) { driveRepository.deleteFiles(ids, it) }
    }

    fun bulkMove(folder: String) {
        val ids = _selection.value.takeIf { it.isNotEmpty() } ?: return
        clearSelection()
        mutate(Avanzamento(R.string.drive_busy_moving)) { driveRepository.moveFiles(ids, folder, it) }
    }

    fun load() {
        clearSelection()
        _state.value = DriveUiState.Loading
        viewModelScope.launch {
            when (val r = driveRepository.loadManifest()) {
                is ManifestLoad.Ok -> {
                    // Allegati chat → /allegati: indicizza i nuovi e applica la retention.
                    // Salva solo se qualcosa è cambiato (evita rewrite inutili del manifest).
                    val retention = runCatching { relayRepository.attachmentRetentionDays.first() }.getOrDefault(360)
                    val indexed = runCatching { driveRepository.indexChatAttachments(r.manifest) }.getOrDefault(r.manifest)
                    val purged = driveRepository.purgeExpiredAttachments(indexed, retention)
                    if (indexed !== r.manifest || purged !== indexed) {
                        runCatching { driveRepository.saveManifest(purged) }
                    }
                    manifest = purged; currentFolder = "/"; publishReady()
                }
                // Drive mai esistito: equivalente a Ok con manifest vuoto,
                // parte direttamente in Ready. È il path al primo utilizzo.
                is ManifestLoad.Absent -> {
                    manifest = com.flectos.domain.drive.emptyManifest()
                    currentFolder = "/"; publishReady()
                }
                // Anti-clobber (L4): se il puntatore è presente ma il relay non
                // l'ha ancora decifrato (o la propagazione è in corso), non
                // partiamo da vuoto — rischiamo di sovrascrivere il puntatore
                // reale al primo salvataggio. Errore esplicito, l'utente riprova.
                ManifestLoad.Unreadable -> _state.value =
                    DriveUiState.Error(ErroreUi(R.string.drive_error_pointer))
                ManifestLoad.Offline -> _state.value =
                    DriveUiState.Error(ErroreUi(R.string.drive_error_offline))
                is ManifestLoad.Error -> _state.value = DriveUiState.Error(ErroreUi(r.messageRes))
            }
        }
    }

    private fun publishReady() {
        val m = manifest ?: return
        val query = _searchQuery.value
        _state.value = if (query.isNotBlank()) {
            DriveUiState.Ready(currentFolder, emptyList(), m.searchFiles(query), isSearching = true)
        } else {
            DriveUiState.Ready(currentFolder, m.subfolders(currentFolder), m.filesIn(currentFolder), isSearching = false)
        }
    }

    // --- Navigazione cartelle -------------------------------------------------

    fun enterFolder(name: String) { clearSelection(); currentFolder = normFolder("$currentFolder/$name"); publishReady() }

    fun goUp() {
        if (currentFolder == "/") return
        clearSelection()
        currentFolder = currentFolder.substringBeforeLast('/').ifEmpty { "/" }
        publishReady()
    }

    /** Entra in una nuova cartella (vuota finché non ci carichi qualcosa). */
    fun newFolder(name: String) {
        val clean = name.trim().replace('/', '-')
        if (clean.isEmpty()) return
        currentFolder = normFolder("$currentFolder/$clean")
        publishReady()
    }

    /** Cartelle esistenti (destinazioni per "sposta"). */
    fun folders(): List<String> = manifest?.allFolders() ?: listOf("/")

    // --- Operazioni sui file --------------------------------------------------

    fun upload(input: InputStream, size: Long, name: String, mime: String, lastModified: Long = 0L) {
        uploadBatch(listOf(PendingDriveUpload(input, size, name, mime, lastModified)))
    }

    fun uploadBatch(items: List<PendingDriveUpload>) {
        if (items.isEmpty()) return
        val initial = manifest ?: return
        val folder = currentFolder
        val totalFiles = items.size
        viewModelScope.launch {
            var cur = initial
            var consumed = 0
            try {
                for ((index, item) in items.withIndex()) {
                    consumed = index + 1
                    _busy.value = if (totalFiles > 1) {
                        Avanzamento(
                            messaggio = R.string.drive_busy_upload_batch,
                            args = listOf(index + 1, totalFiles, "0/1"),
                        )
                    } else {
                        Avanzamento(R.string.drive_busy_upload_short)
                    }
                    val next = driveRepository.uploadFile(
                        item.input,
                        item.size,
                        item.name,
                        item.mime,
                        folder,
                        cur,
                        item.lastModified,
                    ) { done, total, attesaSec ->
                        _busy.value = if (attesaSec != null) {
                            Avanzamento(R.string.drive_busy_upload_waiting, attesaSec.toString())
                        } else if (totalFiles > 1) {
                            Avanzamento(
                                messaggio = R.string.drive_busy_upload_batch,
                                args = listOf(index + 1, totalFiles, "$done/$total"),
                            )
                        } else {
                            Avanzamento(R.string.drive_busy_upload, "$done/$total")
                        }
                    }
                    cur = next
                    manifest = next
                    publishReady()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val riprendibile = (e as? DriveUploadException)?.riprendibile == true
                _state.value = DriveUiState.Error(
                    ErroreUi(
                        if (riprendibile) R.string.drive_upload_failed_resumable else R.string.drive_upload_failed,
                        e.message,
                    )
                )
            } finally {
                for (i in consumed until items.size) {
                    runCatching { items[i].input.close() }
                }
                _busy.value = null
            }
        }
    }

    fun download(entry: DriveEntry, out: OutputStream, onDone: (ok: Boolean) -> Unit) {
        viewModelScope.launch {
            _busy.value = Avanzamento(R.string.drive_busy_download_short)
            val ok = runCatching {
                out.use { s -> driveRepository.downloadFile(entry, s) { done, total -> _busy.value = Avanzamento(R.string.drive_busy_download, "$done/$total") } }
            }.isSuccess
            _busy.value = null
            onDone(ok)
        }
    }

    fun delete(entry: DriveEntry) = mutate(Avanzamento(R.string.drive_busy_deleting), { driveRepository.deleteFile(entry.id, it) })

    fun move(entry: DriveEntry, target: String) = mutate(Avanzamento(R.string.drive_busy_moving), { driveRepository.moveFile(entry.id, target, it) })

    fun rename(entry: DriveEntry, newName: String) = mutate(Avanzamento(R.string.drive_busy_renaming), { driveRepository.renameFile(entry.id, newName.trim(), it) })

    /** Crea un link di condivisione pubblico e lo restituisce via callback. */
    fun createShare(entry: DriveEntry, onUrl: (String) -> Unit) {
        val cur = manifest ?: return
        viewModelScope.launch {
            _busy.value = Avanzamento(R.string.drive_busy_creating_link)
            runCatching { driveRepository.createShare(entry, cur) }
                .onSuccess { (url, m) -> manifest = m; publishReady(); onUrl(url) }
                .onFailure {
                    _state.value = DriveUiState.Error(ErroreUi(R.string.drive_share_failed, it.message))
                }
            _busy.value = null
        }
    }

    /**
     * Condivide un file con un contatto (npub o NIP-05) via DM NIP-17: crea il link di
     * share e lo invia cifrato E2E nel messaggio. La chiave viaggia nel DM, non in un URL
     * pubblico. Parità web (shareSend.ts).
     */
    fun shareToContact(entry: DriveEntry, recipient: String, onResult: (ok: Boolean, error: ErroreUi?) -> Unit) {
        val cur = manifest ?: return
        viewModelScope.launch {
            _busy.value = Avanzamento(R.string.drive_sending)
            try {
                val res = runCatching {
                    val pubkey = resolveRecipient(recipient)
                        ?: run {
                            onResult(false, ErroreUi(R.string.drive_invalid_recipient))
                            return@launch
                        }
                    val (url, m) = driveRepository.createShare(entry, cur)
                    manifest = m; publishReady()
                    val corpo = context.getString(R.string.drive_shared_file_message)
                    messageRepository.sendMessage("$corpo ${entry.name}\n$url", pubkey)
                }
                res.onSuccess { onResult(true, null) }
                    .onFailure { onResult(false, ErroreUi(R.string.drive_send_failed, it.message)) }
            } finally {
                _busy.value = null
            }
        }
    }

    /** npub1…/hex/NIP-05 (nome@dominio) → pubkey hex lowercase, o null. */
    private suspend fun resolveRecipient(input: String): String? {
        val v = input.trim()
        if (v.isEmpty()) return null
        val lower = v.lowercase()
        val hex64 = Regex("^[0-9a-fA-F]{64}$")
        return when {
            lower.startsWith("npub1") -> runCatching {
                com.flectos.domain.crypto.Bech32.decode(lower).takeIf { it.length == 64 }?.lowercase()
            }.getOrNull()
            v.matches(hex64) -> lower
            v.contains('@') -> nip05Verifier.lookup(v)
            else -> null
        }
    }

    private fun mutate(busyMsg: Avanzamento, op: suspend (DriveManifest) -> DriveManifest) {
        val cur = manifest ?: return
        viewModelScope.launch {
            _busy.value = busyMsg
            runCatching { op(cur) }
                .onSuccess { m -> manifest = m; publishReady() }
                .onFailure {
                    _state.value = DriveUiState.Error(ErroreUi(R.string.drive_operation_failed, it.message))
                }
            _busy.value = null
        }
    }
}
