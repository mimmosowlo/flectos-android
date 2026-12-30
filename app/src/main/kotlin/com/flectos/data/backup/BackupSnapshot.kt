package com.flectos.data.backup

/**
 * Snapshot del DB per il backup cifrato su Blossom.
 *
 * ═══ FORMATO CANONICO v2 (interop web↔Android) ═══
 * Definito in coppia con `lib/backup/canonical.ts` del web: regola IDENTICA e
 * formato IDENTICO sulle due piattaforme — qualunque modifica va specchiata.
 *
 *   {
 *     "format": "flectos/backup",
 *     "formatVersion": 2,
 *     "pubkey": "<hex64 lowercase>",
 *     "createdAt": <epoch sec>,
 *     "platform": "android",
 *     "dbVersion": 15,                  // schema Room, solo diagnostica
 *     "tables": { <nome canonico>: [ <riga oggetto> ] }
 *   }
 *
 * - Nomi tabella CANONICI snake_case (CANONICAL_TABLES), righe = oggetti JSON
 *   con campi camelCase concordati (le entity Room hanno già quei nomi).
 * - Righe PLAINTEXT: la cifratura è solo lo strato esterno AES-GCM con la
 *   CHIAVE CANONICA del Drive (escrow-first, identica al web).
 *
 * ═══ v1 LEGACY (solo restore) ═══
 * Envelope {formatVersion:1, snapshot:{pubkey, dbVersion, createdAt, tables:
 * Map<String,List<stringaJSON>>}} con nomi Room snake_case. I backup v1 già su
 * Blossom restano ripristinabili SOLO dalla piattaforma che li ha creati
 * (BackupRepository.restoreLegacyAndroid). Nelle build release minificate i
 * campi di questa data class venivano rinominati da R8 (mancava la keep rule):
 * è il bug storico "Snapshot senza 'tables'" — vedi proguard-rules.pro.
 */
data class BackupSnapshot(
    val pubkey: String,
    val dbVersion: Int,
    val createdAt: Long,
    /**
     * v1 legacy: nome tabella → lista di righe serializzate come stringa JSON.
     * Il formato canonico v2 NON usa questa classe per serializzare (costruisce
     * JsonObject espliciti): niente riflessione sui campi, niente rischio R8.
     */
    val tables: Map<String, List<String>>
) {
    companion object {
        /** Marker per riconoscere i blob di backup nella UI "gestisci storage". */
        const val BLOB_MIME = "application/vnd.flectos.backup"

        /** Versione LEGACY (envelope {formatVersion, snapshot}). */
        const val LEGACY_FORMAT_VERSION = 1

        /** Marker + versione del formato canonico condiviso col web. */
        const val CANONICAL_FORMAT = "flectos/backup"
        const val CANONICAL_FORMAT_VERSION = 2

        /**
         * Nomi canonici delle tabelle. Parità web: CANONICAL_TABLES in
         * lib/backup/canonical.ts. snake_case = nomi Room (neutrali).
         */
        val CANONICAL_TABLES = listOf(
            "messages", "contacts", "profiles", "groups", "group_members",
            "group_keys", "blocked_users", "deleted_messages",
            "ephemeral_timers", "saved_contacts", "hidden_messages", "calls",
            "pinned_messages",
        )

        /** Limite hard sulla taglia: ~32 MB. Il DB locale è tipicamente <5 MB. */
        const val MAX_BYTES = 32L * 1024L * 1024L
    }
}
