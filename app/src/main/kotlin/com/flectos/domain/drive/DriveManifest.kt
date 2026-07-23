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

data class DriveEntry(
    val id: String,           // uuid stabile (rename/move non lo cambiano)
    val name: String,
    val folder: String = "/", // path cartella
    val size: Long,           // byte del file ORIGINALE (plaintext)
    val mime: String,
    val createdAt: Long,
    val key: String,          // chiave AES-GCM per-file (base64), per la condivisione
    val chunks: List<DriveChunk>,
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

/** Sposta una entry in un'altra cartella. PURA. */
fun DriveManifest.moveEntry(id: String, folder: String): DriveManifest {
    val nf = normFolder(folder)
    return copy(updatedAt = nowSec(), files = files.map { if (it.id == id) it.copy(folder = nf) else it })
}

/** Rimuove più entry per id. PURA. */
fun DriveManifest.removeEntries(ids: Set<String>): DriveManifest =
    copy(updatedAt = nowSec(), files = files.filterNot { it.id in ids })

/** Sposta più entry in una cartella. PURA. */
fun DriveManifest.moveEntries(ids: Set<String>, folder: String): DriveManifest {
    val nf = normFolder(folder)
    return copy(updatedAt = nowSec(), files = files.map { if (it.id in ids) it.copy(folder = nf) else it })
}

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
