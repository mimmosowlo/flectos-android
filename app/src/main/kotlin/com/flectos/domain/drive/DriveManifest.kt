package com.flectos.domain.drive

// Il "filesystem" cifrato del Drive: indice dei file, cifrato con la DB-key e
// salvato come blob Blossom (un pointer NIP-78 dice qual è il manifest corrente).
// Formato IDENTICO al web (manifest.ts) per interoperabilità web↔Android.
// Le operazioni sono PURE (ritornano un nuovo manifest).

const val DRIVE_MANIFEST_VERSION = 2

/** Un pezzo del file: blob CIFRATO su Blossom (chunking). */
data class DriveChunk(
    val sha256: String, // hash del blob cifrato
    val size: Long,     // byte del ciphertext (per quota/GC)
)

/** Cartella speciale dove atterrano gli allegati delle chat. */
const val ATTACHMENTS_FOLDER = "/allegati"

/**
 * Descrittore di un allegato chat = SINGOLO blob su Blossom (non chunked), cifrato con
 * mediaCrypto (chiave+nonce dal rumor NIP-17). Il download usa il path mediaCrypto,
 * NON i chunk del Drive. `key`/`nonce` assenti = blob in chiaro (gruppi legacy).
 * Formato interop col web (manifest.ts ChatBlobRef).
 */
data class ChatBlobRef(
    val server: String,       // host Blossom del blob
    val sha256: String,       // hash del ciphertext (== mediaHash). '' se plaintext senza hash
    val key: String? = null,  // AES-GCM key hex (mediaKey); assente = blob in chiaro
    val nonce: String? = null,// AES-GCM nonce hex (mediaNonce)
    val size: Long = 0,       // byte del ciphertext
    val url: String? = null,  // URL completo del blob (autoritativo per il download)
)

data class DriveEntry(
    val id: String,           // uuid stabile (rename/move non lo cambiano)
    val name: String,
    val folder: String = "/", // path cartella
    val size: Long,           // byte del file ORIGINALE (plaintext)
    val mime: String,
    val createdAt: Long,
    val key: String,          // chiave AES-GCM per-file (base64), per la condivisione
    val chunks: List<DriveChunk>,
    // --- allegati chat (solo per le entry provenienti dalle chat) ---
    val origin: String? = null,   // "chat" = allegato chat (scade). Assente = file Drive permanente
    val chat: ChatBlobRef? = null,// presente ⟺ entry a blob singolo (download via mediaCrypto)
    val msgId: String? = null,    // id del messaggio sorgente (dedup + tombstone)
)

/** Riferimento a una condivisione pubblica attiva (per gestirla/revocarla). */
data class ShareRef(
    val sha: String,
    val entryId: String,
    val name: String,
    val server: String,
    val createdAt: Long,
)

/** Descriptor cifrato di una condivisione (formato interop col web, v2). */
data class ShareDescriptor(
    val v: Int = 2,
    val name: String,
    val mime: String,
    val size: Long,
    val chunks: List<DriveChunk>,
    val fileKey: String, // chiave AES del file (base64), per decifrare i chunk
)

data class DriveManifest(
    val v: Int = DRIVE_MANIFEST_VERSION,
    val updatedAt: Long = System.currentTimeMillis() / 1000,
    val files: List<DriveEntry> = emptyList(),
    val shares: List<ShareRef> = emptyList(),
    // msgId degli allegati chat già indicizzati: dedup + tombstone anti-resurrezione.
    // Nullable: Gson istanzia senza costruttore → un manifest vecchio senza questo
    // campo lo lascerebbe non inizializzato; il null è gestito ovunque con ?: emptyList().
    val attachmentSeen: List<String>? = null,
)

fun emptyManifest(): DriveManifest = DriveManifest()

private fun nowSec(): Long = System.currentTimeMillis() / 1000

// Normalizza un path cartella: "/", niente slash finale, con slash iniziale.
fun normFolder(folder: String): String {
    val f = ("/$folder").replace(Regex("/+"), "/").trimEnd('/')
    return if (f.isEmpty()) "/" else f
}

/** Aggiunge (o sostituisce per id) una entry. PURA. */
fun DriveManifest.addEntry(entry: DriveEntry): DriveManifest =
    copy(
        updatedAt = nowSec(),
        files = files.filter { it.id != entry.id } + entry.copy(folder = normFolder(entry.folder)),
    )

/** Rimuove una entry per id. PURA. */
fun DriveManifest.removeEntry(id: String): DriveManifest =
    copy(updatedAt = nowSec(), files = files.filter { it.id != id })

/** Registra una condivisione (sostituisce per sha). PURA. */
fun DriveManifest.addShare(ref: ShareRef): DriveManifest =
    copy(updatedAt = nowSec(), shares = shares.filter { it.sha != ref.sha } + ref)

/** Rimuove una condivisione per sha del descriptor. PURA. */
fun DriveManifest.removeShare(sha: String): DriveManifest =
    copy(updatedAt = nowSec(), shares = shares.filter { it.sha != sha })

/** Rinomina una entry. PURA. */
fun DriveManifest.renameEntry(id: String, name: String): DriveManifest =
    copy(updatedAt = nowSec(), files = files.map { if (it.id == id) it.copy(name = name) else it })

// Spostare un allegato chat FUORI da /allegati lo rende permanente (la scadenza
// dipende dal folder): togliamo `origin` così non scade più.
private fun DriveEntry.movedTo(nf: String): DriveEntry =
    if (origin == "chat" && nf != ATTACHMENTS_FOLDER) copy(folder = nf, origin = null) else copy(folder = nf)

/** Sposta una entry in un'altra cartella. PURA. */
fun DriveManifest.moveEntry(id: String, folder: String): DriveManifest {
    val nf = normFolder(folder)
    return copy(updatedAt = nowSec(), files = files.map { if (it.id == id) it.movedTo(nf) else it })
}

/** Rimuove più entry per id. PURA. */
fun DriveManifest.removeEntries(ids: Set<String>): DriveManifest =
    copy(updatedAt = nowSec(), files = files.filterNot { it.id in ids })

/** Sposta più entry in una cartella. PURA. */
fun DriveManifest.moveEntries(ids: Set<String>, folder: String): DriveManifest {
    val nf = normFolder(folder)
    return copy(updatedAt = nowSec(), files = files.map { if (it.id in ids) it.movedTo(nf) else it })
}

// --- allegati chat: indicizzazione e scadenza (parità web manifest.ts) ---------

/**
 * Aggiunge in blocco le entry di allegati chat e registra i msgId in attachmentSeen
 * (dedup + tombstone). Salta i msgId già visti. PURA. Ritorna lo stesso manifest se
 * non c'è nulla di nuovo (così il chiamante evita di salvare).
 */
fun DriveManifest.addAttachmentEntries(entries: List<DriveEntry>): DriveManifest {
    val seen = (attachmentSeen ?: emptyList()).toMutableSet()
    val fresh = entries.filter { it.msgId == null || it.msgId !in seen }
    if (fresh.isEmpty()) return this
    fresh.forEach { it.msgId?.let { id -> seen.add(id) } }
    val freshIds = fresh.map { it.id }.toSet()
    return copy(
        updatedAt = nowSec(),
        files = files.filterNot { it.id in freshIds } + fresh.map { it.copy(folder = normFolder(it.folder)) },
        attachmentSeen = seen.toList(),
    )
}

/**
 * Scaduto? Funzione PURA di createdAt (data messaggio) + limite globale. Solo gli
 * allegati chat ancora in /allegati scadono; spostarli fuori li rende permanenti.
 * retentionDays <= 0 = "Mai".
 */
fun isAttachmentExpired(e: DriveEntry, retentionDays: Int, nowSec: Long): Boolean {
    if (e.origin != "chat" || e.folder != ATTACHMENTS_FOLDER) return false
    if (retentionDays <= 0) return false
    return e.createdAt + retentionDays.toLong() * 86400 < nowSec
}

/** Allegati chat scaduti da purgare. PURA. */
fun DriveManifest.expiredAttachments(retentionDays: Int, nowSec: Long): List<DriveEntry> =
    files.filter { isAttachmentExpired(it, retentionDays, nowSec) }

/** File nella cartella indicata (solo diretti), ordinati per nome. PURA. */
fun DriveManifest.filesIn(folder: String): List<DriveEntry> {
    val dir = normFolder(folder)
    return files.filter { it.folder == dir }.sortedBy { it.name.lowercase() }
}

/** Nomi delle sottocartelle immediate della cartella indicata, ordinati. PURA. */
fun DriveManifest.subfolders(folder: String): List<String> {
    val dir = normFolder(folder)
    val prefix = if (dir == "/") "/" else "$dir/"
    val subs = sortedSetOf<String>()
    for (f in files) {
        if (f.folder != dir && f.folder.startsWith(prefix)) {
            subs.add(f.folder.removePrefix(prefix).substringBefore('/'))
        }
    }
    return subs.toList()
}

/** Tutte le cartelle esistenti (con gli antenati), incluso "/". PURA. */
fun DriveManifest.allFolders(): List<String> {
    val set = sortedSetOf("/")
    for (f in files) {
        var cur = ""
        for (part in f.folder.split('/').filter { it.isNotEmpty() }) {
            cur += "/$part"
            set.add(cur)
        }
    }
    return set.toList()
}

/** Case-insensitive search across all folders matching file name or folder path. */
fun DriveManifest.searchFiles(query: String): List<DriveEntry> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return emptyList()
    return files
        .filter { it.name.lowercase().contains(q) || it.folder.lowercase().contains(q) }
        .sortedWith(compareBy({ it.name.lowercase() }, { it.folder.lowercase() }))
}
